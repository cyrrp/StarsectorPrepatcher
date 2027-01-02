import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

import com.fs.graphics.util.GLListManager;
import com.starsector.prepatcher.headless.core.GameResources;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.*;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

/** One isolated LWJGL 2 display thread. No window swap or gameplay tick in draw(). */
public final class DisplayUI implements AutoCloseable {
  static final int EVENTS = 60;
  static int payload(ByteBuffer frame) { return EVENTS + frame.getInt(36) * 20; }

  private int width, height;
  private final Framebuffer surface;
  private Framebuffer pixels;
  private final java.awt.Frame hidden;
  private final PanelRenderer panel;
  private final Coverage coverage;
  private Counter counter;

  int attributeLimit() { return panel.attributeLimit; }

  public DisplayUI(int width, int height) throws Exception {
    GameResources.initialWindow(width, height);
    var resources = GameResources.configure(Files.readAllLines(Path.of("../order.txt")), (mods, jars) -> {});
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
      screen(width, height);
      resources.load(true);
      GLListManager.suspend = true;
      panel = new PanelRenderer();
      Display.setVSyncEnabled(false);
      glDisable(GL_DITHER);
      coverage = new Coverage();
      surface = new Framebuffer(true, coverage);
      surface.resize(width, height);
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
    screen(width, height);
    surface.resize(width, height);
    if (pixels != null) pixels.resize(width, height);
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
        // The coverage pass reads the same pixel from both full-size targets.
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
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

  /** Use RC10's FPS font, shadow and anchors. Rates are measured by the visible Vulkan window. */
  private static final class Counter {
    private final com.fs.graphics.util.oOOO meter = new com.fs.graphics.util.oOOO();
    private int shown = -1;
    private float textWidth;

    Counter() {
      meter.o00000(com.fs.starfarer.api.Global.getSettings().getSettingsJSON().optString("defaultFont"));
      var label = meter.o00000();
      label.Object(true);
      label.o00000(java.awt.Color.BLACK);
      label.Ò00000(new java.awt.Color(255, 255, 255, 180));
    }

    void draw(ByteBuffer frame, int width, int height) {
      var label = meter.o00000();
      int rates = frame.getInt(4);
      if (shown != rates) {
        shown = rates;
        String text = "TPS: " + (rates & 65535) + "   FPS: " + (rates >>> 16);
        label.Object(text);
        textWidth = label.Õ00000(text);
      }
      int flags = frame.getInt(32);
      boolean flight = (flags & 512) != 0, sector = (flags & 256) != 0;
      glPushAttrib(GL_ALL_ATTRIB_BITS);
      glActiveTexture(GL_TEXTURE0);
      glMatrixMode(GL_TEXTURE);
      glLoadIdentity();
      glMatrixMode(GL_PROJECTION);
      glLoadIdentity();
      glOrtho(0, width, 0, height, -4000, 4000);
      glMatrixMode(GL_MODELVIEW);
      glLoadIdentity();
      glEnable(GL_TEXTURE_2D);
      glEnable(GL_BLEND);
      glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
      label.ö00000(flight ? (width - textWidth) / 2 : sector ? width - textWidth - 2 : 5,
          flight ? 20 : sector ? height - 12 : height);
      label.Õ00000();
      glPopAttrib();
    }
  }

  ByteBuffer events(ByteBuffer frame, int width, int height) throws ReflectiveOperationException {
    Display.processMessages();
    return panel.events(frame, width, height);
  }

  /** FLC1 in, top-left premultiplied RGBA8 out. Both buffer positions are preserved. */
  public ByteBuffer draw(ByteBuffer packet, ByteBuffer rgba) throws Exception {
    return draw(packet, rgba, 0);
  }

  ByteBuffer draw(ByteBuffer packet, ByteBuffer rgba, int shared) throws Exception {
    packet = packet.slice().order(ByteOrder.LITTLE_ENDIAN);
    Display.processMessages();
    glBindFramebuffer(GL_FRAMEBUFFER, surface.id);
    if (packet.getInt(40) != width || packet.getInt(44) != height)
      throw new IllegalArgumentException("Unexpected FLC1 dimensions");
    if (shared == 0 && (!rgba.isDirect() || rgba.isReadOnly() || rgba.remaining() < (long) width * height * 4))
      throw new IllegalArgumentException("Invalid RGBA output");
    glViewport(0, 0, width, height);
    glDisable(GL_SCISSOR_TEST);
    glColorMask(true, true, true, true);
    glDepthMask(true);
    glStencilMask(-1);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT | GL_STENCIL_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    coverage.begin();
    GL14.glBlendEquation(GL14.GL_FUNC_ADD);
    ByteBuffer reply = panel.draw(packet, width, height);
    if ((packet.getInt(32) & 1024) != 0) {
      if (counter == null) counter = new Counter();
      counter.draw(packet, width, height);
    }
    glDrawBuffer(GL_COLOR_ATTACHMENT0);
    glDisable(GL_SCISSOR_TEST);
    if (shared == 0 && pixels == null) {
      pixels = new Framebuffer(false, null);
      pixels.resize(width, height);
    }
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, shared != 0 ? shared : pixels.id);
    glColorMask(true, true, true, true);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT);
    coverage.resolve(width, height);
    if (shared != 0) return reply;
    glBindFramebuffer(GL_READ_FRAMEBUFFER, pixels.id);
    glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    return reply;
  }

  @Override public void close() {
    try { Display.destroy(); }
    finally { hidden.dispose(); }
  }
}
