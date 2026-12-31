import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.fleet.CrewComposition;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.starsector.prepatcher.headless.core.GameResources;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.*;
import java.util.List;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

/** One isolated LWJGL 2 display thread. No window swap or gameplay tick in draw(). */
public final class DisplayUI implements AutoCloseable {
  private static final int WIDTH = 1024, HEIGHT = 640;
  private final int surface, pixels, logicalHeight, storageWidth, storageHeight;
  private final java.awt.Frame hidden;
  private final FlightLayer flight;
  private final MissionUI missions;
  private final Coverage coverage;
  private final CombatHud hud;
  private long sequence;

  public DisplayUI(String[] variants, String mode, Panel.Paste paste) throws Exception {
    boolean direct = mode.equals("--hud");
    if (!List.of("--panel", "--refit", "--hud").contains(mode) || variants.length != (direct ? 2 : 0))
      throw new IllegalArgumentException("Invalid display mode or variant count");
    GameResources resources = mode.equals("--panel") ? null
        : GameResources.configure(Files.readAllLines(Path.of("../order.txt")), (mods, jars) -> {});
    logicalHeight = resources == null ? HEIGHT : 768;
    storageWidth = mode.equals("--refit") ? 1280 : WIDTH;
    storageHeight = mode.equals("--refit") ? 800 : logicalHeight;
    Display.setDisplayMode(new DisplayMode(WIDTH, logicalHeight));
    // A standalone LWJGL 2 WindowsDisplay calls SetForegroundWindow even when moved offscreen.
    // pack() realizes the Canvas for WGL without showing the parent.
    hidden = new java.awt.Frame();
    try {
      hidden.setUndecorated(true);
      hidden.setFocusableWindowState(false);
      hidden.setAutoRequestFocus(false);
      var canvas = new java.awt.Canvas();
      canvas.setPreferredSize(new java.awt.Dimension(WIDTH, logicalHeight));
      hidden.add(canvas);
      hidden.pack();
      Display.setParent(canvas);
      Display.create(new PixelFormat().withStencilBits(8));
      if (resources == null) {
        flight = new FlightLayer();
        missions = null;
        hud = null;
      } else {
        resources.load(true);
        flight = "1".equals(System.getenv("SSP_LEGACY_HUD")) ? new FlightLayer(true) : null;
        CampaignEngine.getInstance();
        GLListManager.suspend = true;
        GameResources.registerShuttle();
        missions = direct ? null : new MissionUI(flight != null, paste);
        hud = direct ? new CombatHud(ship(variants[0]), ship(variants[1]), WIDTH, HEIGHT) : null;
      }
      Display.setVSyncEnabled(false);
      glDisable(GL_DITHER);
      coverage = resources == null ? null : new Coverage();
      surface = framebuffer(storageWidth, storageHeight, true, coverage);
      pixels = framebuffer(storageWidth, storageHeight, false, null);
    } catch (Exception | Error failure) {
      close();
      throw failure;
    }
  }

  private static void renderbuffer(int width, int height, int attachment, int format) {
    int rb = glGenRenderbuffers();
    glBindRenderbuffer(GL_RENDERBUFFER, rb);
    glRenderbufferStorage(GL_RENDERBUFFER, format, width, height);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, attachment, GL_RENDERBUFFER, rb);
  }

  private static int framebuffer(int width, int height, boolean stencil, Coverage coverage) {
    int id = glGenFramebuffers();
    glBindFramebuffer(GL_FRAMEBUFFER, id);
    if (coverage == null) renderbuffer(width, height, GL_COLOR_ATTACHMENT0, GL_RGBA8);
    else coverage.attach(width, height);
    if (stencil) renderbuffer(width, height, GL_DEPTH_STENCIL_ATTACHMENT, GL_DEPTH24_STENCIL8);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
      throw new IllegalStateException("Incomplete UI framebuffer");
    return id;
  }

  // RC10 uses destination alpha for map fog and the masks of HUD icons. Draw once
  // over black and white, both with RC10's alpha. The remaining difference is
  // the fraction of the Vulkan scene visible through the panel.
  private static final class Coverage {
    private final IntBuffer targets = BufferUtils.createIntBuffer(2)
        .put(GL_COLOR_ATTACHMENT0).put(GL_COLOR_ATTACHMENT1).flip();
    private final int[] textures = new int[2];
    private final int program = glCreateProgram();
    private int sampleScale;

    private void shader(int type, String source) {
      int shader = glCreateShader(type);
      glShaderSource(shader, source);
      glCompileShader(shader);
      if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE)
        throw new IllegalStateException(glGetShaderInfoLog(shader, 2048));
      glAttachShader(program, shader);
      glDeleteShader(shader);
    }

    void attach(int width, int height) {
      int bound = glGetInteger(GL_TEXTURE_BINDING_2D);
      for (int i = 0; i < textures.length; ++i) {
        textures[i] = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, textures[i]);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0 + i, GL_TEXTURE_2D, textures[i], 0);
      }
      glBindTexture(GL_TEXTURE_2D, bound);
      shader(GL_VERTEX_SHADER, """
          #version 120
          uniform vec2 sampleScale;
          varying vec2 uv;
          void main() {
            gl_Position = gl_Vertex;
            uv = gl_Vertex.xy * vec2(0.5, -0.5) + 0.5;
            uv *= sampleScale;
          }
          """);
      shader(GL_FRAGMENT_SHADER, """
          #version 120
          varying vec2 uv;
          uniform sampler2D black, white;
          void main() {
            vec3 c = texture2D(black, uv).rgb;
            vec3 d = texture2D(white, uv).rgb - c;
            gl_FragColor = vec4(c, 1.0 - max(max(d.r, d.g), d.b));
          }
          """);
      glLinkProgram(program);
      if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE)
        throw new IllegalStateException(glGetProgramInfoLog(program, 2048));
      int previous = glGetInteger(GL_CURRENT_PROGRAM);
      glUseProgram(program);
      sampleScale = glGetUniformLocation(program, "sampleScale");
      glUniform1i(glGetUniformLocation(program, "black"), 0);
      glUniform1i(glGetUniformLocation(program, "white"), 1);
      glUseProgram(previous);
    }

    void begin() {
      glDrawBuffer(GL_COLOR_ATTACHMENT1);
      glClearColor(1, 1, 1, 0);
      glClear(GL_COLOR_BUFFER_BIT);
      glDrawBuffers(targets);
    }

    void resolve(int left, int size, int height, float sx, float sy) {
      int previous = glGetInteger(GL_CURRENT_PROGRAM);
      glPushAttrib(GL_ENABLE_BIT | GL_TEXTURE_BIT | GL_VIEWPORT_BIT);
      glViewport(left, 0, size, height);
      glDisable(GL_BLEND);
      glDisable(GL_DEPTH_TEST);
      glDisable(GL_ALPHA_TEST);
      glDisable(GL_STENCIL_TEST);
      glDisable(GL_CULL_FACE);
      glUseProgram(program);
      glUniform2f(sampleScale, sx, sy);
      glActiveTexture(GL_TEXTURE1);
      glBindTexture(GL_TEXTURE_2D, textures[1]);
      glActiveTexture(GL_TEXTURE0);
      glBindTexture(GL_TEXTURE_2D, textures[0]);
      glBegin(GL_TRIANGLE_STRIP);
      glVertex2f(-1, -1);
      glVertex2f(1, -1);
      glVertex2f(-1, 1);
      glVertex2f(1, 1);
      glEnd();
      glUseProgram(previous);
      glPopAttrib();
    }
  }

  /** FLC1 in, top-left premultiplied RGBA8 out. Both buffer positions are preserved. */
  public long draw(ByteBuffer packet, ByteBuffer rgba) throws Exception {
    if (done()) throw new IllegalStateException("Display closed");
    packet = packet.slice().order(ByteOrder.LITTLE_ENDIAN);
    Display.processMessages();
    glBindFramebuffer(GL_FRAMEBUFFER, surface);
    int flags = packet.getInt(32);
    boolean sector = missions != null && (flags & 256) != 0;
    int width = sector ? storageWidth : WIDTH;
    int height = sector ? storageHeight : HEIGHT;
    if (!rgba.isDirect() || rgba.isReadOnly() || rgba.remaining() < width * height * 4)
      throw new IllegalArgumentException("Invalid RGBA output");
    boolean full = missions != null && missions.fullScreen(packet);
    boolean chart = missions != null && (flags & (2 | 8)) == 2;
    boolean useCoverage = sector || chart || coverage != null && !full && (flags & 2) == 0;
    int rows = sector ? height : hud != null || missions != null && !full ? HEIGHT : logicalHeight;
    glViewport(0, 0, width, rows);
    glDisable(GL_SCISSOR_TEST);
    glColorMask(true, true, true, true);
    glDepthMask(true);
    glStencilMask(-1);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT | GL_STENCIL_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    if (useCoverage) coverage.begin();
    // Keep the legacy alpha approximation only where RC10 does not need its own mask.
    GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, useCoverage ? GL14.GL_FUNC_ADD : GL14.GL_MAX);
    int size = width * height / rows, left = (width - size) / 2;
    long mask = 0;
    int y = hud != null && (flags & 2) != 0 ? (logicalHeight - HEIGHT) / 2 : 0;
    if (missions != null) {
      mask = missions.draw(packet, left, size, rows);
    } else if (hud != null) {
      // The guide is a Vulkan panel. The tactical map uses the middle 640 rows.
      if (flight == null || (flags & 4) == 0) hud.draw(packet);
      if (flight != null) {
        glViewport(0, y, WIDTH, HEIGHT);
        glDisable(GL_SCISSOR_TEST);
        packet.rewind().limit(40 + packet.getInt(36) * 20);
        mask = flight.draw(++sequence, WIDTH, HEIGHT, packet);
      }
    } else mask = flight.draw(++sequence, WIDTH, HEIGHT, packet);
    if (useCoverage) glDrawBuffer(GL_COLOR_ATTACHMENT0);
    glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, pixels);
    glColorMask(true, true, true, true);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT);
    if (useCoverage) coverage.resolve(left, size, height, (float) width / storageWidth, (float) rows / storageHeight);
    else glBlitFramebuffer(0, y, WIDTH, y + rows, left, HEIGHT, left + size, 0, GL_COLOR_BUFFER_BIT, GL_LINEAR);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, pixels);
    if (!sector && missions != null && flight != null && missions.hasFlightPanel(flags)) {
      // The command map is fitted into a narrower rectangle. Composite optional
      // MagicLib controls in output pixels so visual and input coordinates agree.
      glViewport(0, 0, WIDTH, HEIGHT);
      packet.rewind().limit(40 + packet.getInt(36) * 20);
      mask = missions.panel(mask, flight.draw(++sequence, WIDTH, HEIGHT, packet, true));
    }
    glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    return mask;
  }

  public ByteBuffer reply() { return missions == null ? null : missions.reply(); }
  public boolean done() { return missions != null && missions.done(); }
  @Override public void close() {
    try { Display.destroy(); }
    finally { hidden.dispose(); }
  }

  private static FleetMember ship(String id) {
    var member = new FleetMember(0, id, FleetMemberType.SHIP);
    var crew = new CrewComposition();
    crew.addCrew(member.getMinCrew());
    member.setCrewComposition(crew);
    member.getRepairTracker().setCR(FleetMember.getBaseCRForCrewXPLevel());
    member.setShipName(member.getHullSpec().getHullName());
    member.updateStats();
    return member;
  }
}
