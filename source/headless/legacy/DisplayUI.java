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
  static final int EVENTS = 48;
  static int payload(ByteBuffer frame) { return EVENTS + frame.getInt(36) * 20; }

  private int width, height;
  private final Framebuffer surface, pixels;
  private final java.awt.Frame hidden;
  private final FlightLayer flight;
  private final MissionUI missions;
  private final Coverage coverage;
  private final CombatHud hud;
  private long sequence;

  public DisplayUI(String[] variants, String mode, Panel.Paste paste, int width, int height) throws Exception {
    boolean direct = mode.equals("--hud");
    if (!List.of("--panel", "--refit", "--hud").contains(mode) || variants.length != (direct ? 2 : 0))
      throw new IllegalArgumentException("Invalid display mode or variant count");
    GameResources.initialWindow(width, height);
    GameResources resources = mode.equals("--panel") ? null
        : GameResources.configure(Files.readAllLines(Path.of("../order.txt")), (mods, jars) -> {});
    this.width = width;
    this.height = height;
    Display.setDisplayMode(new DisplayMode(width, height));
    // A standalone LWJGL 2 WindowsDisplay calls SetForegroundWindow even when moved offscreen.
    // pack() realizes the Canvas for WGL without showing the parent.
    hidden = new java.awt.Frame();
    try {
      hidden.setUndecorated(true);
      hidden.setFocusableWindowState(false);
      hidden.setAutoRequestFocus(false);
      var canvas = new java.awt.Canvas();
      canvas.setPreferredSize(new java.awt.Dimension(width, height));
      hidden.add(canvas);
      hidden.pack();
      Display.setParent(canvas);
      Display.create(new PixelFormat().withStencilBits(8));
      if (resources == null) {
        flight = new FlightLayer();
        missions = null;
        hud = null;
      } else {
        screen(width, height);
        resources.load(true);
        flight = "1".equals(System.getenv("SSP_LEGACY_HUD")) ? new FlightLayer(true) : null;
        CampaignEngine.getInstance();
        GLListManager.suspend = true;
        GameResources.registerShuttle();
        missions = direct ? null : new MissionUI(flight != null, paste);
        hud = direct ? new CombatHud(ship(variants[0]), ship(variants[1]), width, height) : null;
      }
      Display.setVSyncEnabled(false);
      glDisable(GL_DITHER);
      coverage = resources == null ? null : new Coverage();
      surface = new Framebuffer(true, coverage);
      pixels = new Framebuffer(false, null);
      surface.resize(width, height);
      pixels.resize(width, height);
    } catch (Exception | Error failure) {
      close();
      throw failure;
    }
  }

  private static void screen(int width, int height) throws ReflectiveOperationException {
    // RC10 projection helpers also read CombatMain's OpenGL viewport dimensions.
    com.fs.graphics.K.Ó00000 = width;
    com.fs.graphics.K.OO0000 = height;
    GameResources.screen(width, height);
  }

  public void resize(int width, int height) throws Exception {
    if (this.width == width && this.height == height) return;
    // Keep the GL context and the live RC10 widgets, including focus and dialog selection.
    var canvas = Display.getParent();
    java.awt.EventQueue.invokeAndWait(() -> {
      canvas.setPreferredSize(new java.awt.Dimension(width, height));
      hidden.pack();
    });
    Display.processMessages();
    if (missions != null || hud != null) screen(width, height);
    if (missions != null) missions.resize(width, height);
    if (hud != null) hud.resize(width, height);
    surface.resize(width, height);
    pixels.resize(width, height);
    this.width = width;
    this.height = height;
  }

  private static final class Framebuffer {
    final int id = glGenFramebuffers();
    private final int color, depth;
    private final Coverage coverage;

    Framebuffer(boolean stencil, Coverage coverage) {
      this.coverage = coverage;
      color = coverage == null ? glGenRenderbuffers() : 0;
      depth = stencil ? glGenRenderbuffers() : 0;
    }

    private static void storage(int buffer, int width, int height, int attachment, int format) {
      glBindRenderbuffer(GL_RENDERBUFFER, buffer);
      glRenderbufferStorage(GL_RENDERBUFFER, format, width, height);
      glFramebufferRenderbuffer(GL_FRAMEBUFFER, attachment, GL_RENDERBUFFER, buffer);
    }

    void resize(int width, int height) {
      glBindFramebuffer(GL_FRAMEBUFFER, id);
      if (coverage == null) storage(color, width, height, GL_COLOR_ATTACHMENT0, GL_RGBA8);
      else coverage.attach(width, height);
      if (depth != 0) storage(depth, width, height, GL_DEPTH_STENCIL_ATTACHMENT, GL_DEPTH24_STENCIL8);
      if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
        throw new IllegalStateException("Incomplete UI framebuffer");
    }
  }

  // RC10 uses destination alpha for map fog and the masks of HUD icons. Draw once
  // over black and white, both with RC10's alpha. The remaining difference is
  // the fraction of the Vulkan scene visible through the panel.
  private static final class Coverage {
    private final IntBuffer targets = BufferUtils.createIntBuffer(2)
        .put(GL_COLOR_ATTACHMENT0).put(GL_COLOR_ATTACHMENT1).flip();
    private final int[] textures = {glGenTextures(), glGenTextures()};
    private final int program = glCreateProgram();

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
        glBindTexture(GL_TEXTURE_2D, textures[i]);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0 + i, GL_TEXTURE_2D, textures[i], 0);
      }
      glBindTexture(GL_TEXTURE_2D, bound);
    }

    Coverage() {
      shader(GL_VERTEX_SHADER, """
          #version 120
          varying vec2 uv;
          void main() {
            gl_Position = gl_Vertex;
            uv = gl_Vertex.xy * vec2(0.5, -0.5) + 0.5;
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

    void resolve(int width, int height) {
      int previous = glGetInteger(GL_CURRENT_PROGRAM);
      glPushAttrib(GL_ENABLE_BIT | GL_TEXTURE_BIT | GL_VIEWPORT_BIT);
      glViewport(0, 0, width, height);
      glDisable(GL_BLEND);
      glDisable(GL_DEPTH_TEST);
      glDisable(GL_ALPHA_TEST);
      glDisable(GL_STENCIL_TEST);
      glDisable(GL_CULL_FACE);
      glUseProgram(program);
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
    glBindFramebuffer(GL_FRAMEBUFFER, surface.id);
    int flags = packet.getInt(32);
    boolean sector = missions != null && (flags & 256) != 0;
    if (packet.getInt(40) != width || packet.getInt(44) != height)
      throw new IllegalArgumentException("Unexpected FLC1 dimensions");
    if (!rgba.isDirect() || rgba.isReadOnly() || rgba.remaining() < (long) width * height * 4)
      throw new IllegalArgumentException("Invalid RGBA output");
    boolean full = missions != null && missions.fullScreen(packet);
    boolean chart = missions != null && (flags & (2 | 8)) == 2;
    boolean useCoverage = sector || chart || coverage != null && !full && (flags & 2) == 0;
    glViewport(0, 0, width, height);
    glDisable(GL_SCISSOR_TEST);
    glColorMask(true, true, true, true);
    glDepthMask(true);
    glStencilMask(-1);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT | GL_STENCIL_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    if (useCoverage) coverage.begin();
    // Keep the legacy alpha approximation only where RC10 does not need its own mask.
    GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, useCoverage ? GL14.GL_FUNC_ADD : GL14.GL_MAX);
    long mask = 0;
    if (missions != null) {
      mask = missions.draw(packet, width, height);
    } else if (hud != null) {
      // The guide is a Vulkan panel.
      if (flight == null || (flags & 4) == 0) hud.draw(packet);
      if (flight != null) {
        glViewport(0, 0, width, height);
        glDisable(GL_SCISSOR_TEST);
        packet.rewind().limit(payload(packet));
        mask = flight.draw(++sequence, width, height, packet);
      }
    } else mask = flight.draw(++sequence, width, height, packet);
    if (useCoverage) glDrawBuffer(GL_COLOR_ATTACHMENT0);
    glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, pixels.id);
    glColorMask(true, true, true, true);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT);
    if (useCoverage) coverage.resolve(width, height);
    else glBlitFramebuffer(0, 0, width, height, 0, height, width, 0, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, pixels.id);
    if (!sector && missions != null && flight != null && missions.hasFlightPanel(flags)) {
      // Composite the optional MagicLib controls above the resolved command map.
      glViewport(0, 0, width, height);
      packet.rewind().limit(payload(packet));
      mask = missions.panel(mask, flight.draw(++sequence, width, height, packet, true));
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
