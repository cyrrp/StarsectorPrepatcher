import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL21.GL_PIXEL_PACK_BUFFER;
import static org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL33.*;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import javax.imageio.ImageIO;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.util.vector.Vector2f;

/** One desktop GL compatibility context. Only GPU resources survive a snapshot. */
@SuppressWarnings("try")
final class RippleField implements AutoCloseable {
  private static final int FRAMES = 60;
  private int width, height;
  private final Method normalization;
  private final int[] sprites = new int[FRAMES];
  private int program, target, field;
  private final int scale, norm, flip, arc, attenuation;

  RippleField(Path graphicsLibDir) throws IOException {
    var dir = graphicsLibDir.resolve("data/shaders/distortion");
    try (var ignored = new State()) {
      var lib = Class.forName("org.dark.shaders.util.ShaderLib");
      normalization = lib.getMethod("getTextureDataNormalization", float.class, float.class);
      program = (int)lib.getMethod("loadShader", String.class, String.class).invoke(null,
          Files.readString(dir.resolve("2dtangent.vert")), Files.readString(dir.resolve("2dtangent.frag")));
      if (program == 0) throw new IOException("Could not link GraphicsLib tangent shader");
      var ids = BufferUtils.createIntBuffer(2);
      glGetAttachedShaders(program, null, ids);
      while (ids.hasRemaining()) glDeleteShader(ids.get());
      glUseProgram(program);
      glUniform1i(loc("tex"), 0);
      glUniform1f(loc("facing"), 0);
      scale = loc("scale"); norm = loc("norm"); flip = loc("flip");
      arc = loc("arc"); attenuation = loc("attwidth");

      glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
      glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
      glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
      glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
      glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
      var frames = graphicsLibDir.resolve("graphics/shaders/distortions/smallripple");
      var pixels = BufferUtils.createByteBuffer(256*256*4).order(ByteOrder.BIG_ENDIAN);
      int[] row = new int[256];
      for (int i = 0; i < FRAMES; i++) {
        var path = frames.resolve(String.format(Locale.ROOT, "%04d.PNG", i+1));
        var image = ImageIO.read(path.toFile());
        if (image == null || image.getWidth() != 256 || image.getHeight() != 256)
          throw new IOException("Invalid GraphicsLib ripple " + path);
        pixels.clear();
        for (int y = 255; y >= 0; y--) {
          image.getRGB(0, y, 256, 1, row, 0, 256);
          for (int c : row) pixels.putInt(Integer.rotateLeft(c, 8)); // ARGB to RGBA
        }
        sprites[i] = texture(256, 256, pixels.flip());
      }
      target = glGenFramebuffers();
    } catch (ReflectiveOperationException failure) {
      close();
      throw new IOException("Cannot load GraphicsLib shader API", failure);
    } catch (IOException | RuntimeException | Error failure) {
      close();
      throw failure;
    }
  }

  void resize(int w, int h) {
    if (w == width && h == height) return;
    try (var ignored = new State()) {
      glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
      glBindFramebuffer(GL_FRAMEBUFFER, target);
      if (field != 0) glDeleteTextures(field);
      field = texture(w, h, null);
      glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, field, 0);
      if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
        throw new IllegalStateException("Incomplete tangent framebuffer");
      width = w;
      height = h;
    }
  }

  private int loc(String name) {
    int i = glGetUniformLocation(program, name);
    if (i < 0) throw new IllegalStateException("Missing GraphicsLib uniform " + name);
    return i;
  }

  private static int texture(int w, int h, ByteBuffer pixels) {
    int id = glGenTextures();
    glBindTexture(GL_TEXTURE_2D, id);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
    return id;
  }

  private record Ring(float x, float y, float size, float power, int frame, float from, float to,
                      float width, int flipped) {}

  /** Bottom-up RGBA8 and scale in viewport heights. Zero leaves out untouched. Preserves positions. */
  float draw(float elapsed, float cx, float cy, float span, ByteBuffer entries, ByteBuffer out) {
    if (!Float.isFinite(elapsed) || !Float.isFinite(cx) || !Float.isFinite(cy)
        || !Float.isFinite(span) || span <= 0 || entries.remaining() % 64 != 0 || entries.remaining() > 40*64)
      throw new IllegalArgumentException("Invalid ripple snapshot");
    if (!out.isDirect() || out.isReadOnly() || out.remaining() != width*height*4)
      throw new IllegalArgumentException("Unexpected RGBA field dimensions");
    if (!entries.hasRemaining()) return 0;
    var b = entries.slice().order(ByteOrder.LITTLE_ENDIAN);
    var rings = new ArrayList<Ring>(b.remaining()/64);
    float half = span * .5f * width / height;
    float max = 0;
    while (b.hasRemaining()) {
      for (int i = 0; i < 60; i += 4)
        if (!Float.isFinite(b.getFloat(b.position()+i))) throw new IllegalArgumentException("Nonfinite ripple");
      float age = elapsed-b.getFloat(), x = b.getFloat(), y = b.getFloat();
      x += b.getFloat()*age;
      y += b.getFloat()*age;
      float size = Math.min(b.getFloat()+b.getFloat()*age, b.getFloat());
      float power = b.getFloat()+b.getFloat()*age, frame = b.getFloat()+b.getFloat()*age;
      float from = b.getFloat(), to = b.getFloat(), width = b.getFloat();
      int flipped = b.getInt();
      if ((flipped & ~1) != 0) throw new IllegalArgumentException("Invalid ripple flip");
      if (age < 0 || frame < 0 || frame >= FRAMES || power <= 0 || size <= 0
          || Math.abs(x-cx) > half+size || Math.abs(y-cy) > span*.5f+size) continue;
      max = Math.max(max, power);
      rings.add(new Ring(x, y, size, power, (int)frame, from, to, width, flipped));
    }
    if (rings.isEmpty()) return 0;
    rings.sort((a, r) -> Float.compare(r.power*r.size, a.power*a.size));
    try (var ignored = new State()) {
      var range = (Vector2f)normalization.invoke(null, 0f, max/span);
      glBindFramebuffer(GL_FRAMEBUFFER, target);
      glViewport(0, 0, width, height);
      glDisable(GL_DITHER); glDisable(GL_SCISSOR_TEST); glDisable(GL_FRAMEBUFFER_SRGB);
      glDisable(GL_BLEND); glDisable(GL_DEPTH_TEST); glDisable(GL_CULL_FACE); glDisable(GL_STENCIL_TEST);
      glColorMask(true, true, true, true);
      glClearColor(0, 0, 0, 0);
      glClear(GL_COLOR_BUFFER_BIT);
      glUseProgram(program);
      glUniform2f(norm, range.x, range.y);
      // Stronger rings overwrite weaker rings only where the shader emits coverage.
      glEnable(GL_ALPHA_TEST);
      glAlphaFunc(GL_GREATER, 0);
      glOrtho(cx-half, cx+half, cy-span*.5f, cy+span*.5f, -1, 1);
      for (Ring r : rings.reversed()) {
        glUniform1f(scale, r.power/span);
        glUniform1f(flip, r.flipped == 0 ? 1f : -1f);
        glUniform2f(arc, (float)Math.toRadians(r.from), (float)Math.toRadians(r.to));
        glUniform1f(attenuation, (float)Math.toRadians(r.width));
        glBindTexture(GL_TEXTURE_2D, sprites[r.frame]);
        glBegin(GL_QUADS);
        glTexCoord2f(0, 0); glVertex2f(r.x-r.size, r.y-r.size);
        glTexCoord2f(1, 0); glVertex2f(r.x+r.size, r.y-r.size);
        glTexCoord2f(1, 1); glVertex2f(r.x+r.size, r.y+r.size);
        glTexCoord2f(0, 1); glVertex2f(r.x-r.size, r.y+r.size);
        glEnd();
      }
      glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
      glPixelStorei(GL_PACK_ALIGNMENT, 1);
      glPixelStorei(GL_PACK_ROW_LENGTH, 0);
      glPixelStorei(GL_PACK_SKIP_ROWS, 0);
      glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
      glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, out);
      return range.x;
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("GraphicsLib normalization failed", failure);
    }
  }

  private static final class State implements AutoCloseable {
    final int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
    final int program = glGetInteger(GL_CURRENT_PROGRAM);
    final int sampler = GLContext.getCapabilities().OpenGL33 || GLContext.getCapabilities().GL_ARB_sampler_objects
        ? glGetInteger(GL_SAMPLER_BINDING, 0) : 0;

    State() {
      glPushAttrib(GL_ALL_ATTRIB_BITS);
      glPushClientAttrib(GL_CLIENT_PIXEL_STORE_BIT);
      glActiveTexture(GL_TEXTURE0);
      if (sampler != 0) glBindSampler(0, 0);
      glMatrixMode(GL_MODELVIEW); glPushMatrix(); glLoadIdentity();
      glMatrixMode(GL_PROJECTION); glPushMatrix(); glLoadIdentity();
    }

    @Override public void close() {
      glMatrixMode(GL_PROJECTION); glPopMatrix();
      glMatrixMode(GL_MODELVIEW); glPopMatrix();
      glUseProgram(program);
      glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
      glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
      glPopClientAttrib();
      glPopAttrib();
      if (sampler != 0) glBindSampler(0, sampler);
    }
  }

  @Override public void close() {
    glDeleteFramebuffers(target);
    glDeleteTextures(field);
    for (int i = 0; i < sprites.length; i++) {
      glDeleteTextures(sprites[i]);
      sprites[i] = 0;
    }
    if (program != 0) glDeleteProgram(program);
    program = target = field = 0;
  }
}
