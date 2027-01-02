package com.starsector.prepatcher.headless.core;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL20.GL_BLEND_EQUATION_ALPHA;
import static org.lwjgl.opengl.GL20.GL_CURRENT_PROGRAM;
import static org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.GL30.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30.GL_R32F;
import static org.lwjgl.opengl.GL30.GL_RGBA32F;
import static org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER_BINDING;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import org.lwjgl.util.vector.Matrix4f;
import org.lwjgl.util.vector.Vector3f;

/** Shared matrix and attribute stacks for GL queries, panel playback and projected world vertices. */
public final class PanelState {
  // glPushAttrib can save all enables or just the ones in a particular group.
  private static final int[] CAPS = {GL_SCISSOR_TEST, GL_BLEND, GL_ALPHA_TEST, GL_DEPTH_TEST,
      GL_STENCIL_TEST, GL_CULL_FACE, GL_LINE_STIPPLE, GL_LINE_SMOOTH, GL_POINT_SMOOTH, GL_POLYGON_SMOOTH};
  private static final int[] GROUPS = {GL_SCISSOR_BIT, GL_COLOR_BUFFER_BIT, GL_COLOR_BUFFER_BIT, GL_DEPTH_BUFFER_BIT,
      GL_STENCIL_BUFFER_BIT, GL_POLYGON_BIT, GL_LINE_BIT, GL_LINE_BIT, GL_POINT_BIT, GL_POLYGON_BIT};

  private static int enableBit(int cap) {
    for (int i = 0; i < CAPS.length; i++) if (CAPS[i] == cap) return 1 << i;
    return 0;
  }

  static final class Attributes {
    final int[] scissor = new int[4], viewport = new int[4];
    final int[] bindings = new int[GL_TEXTURE31 - GL_TEXTURE0 + 1];
    final int[] bindings1D = new int[bindings.length];
    HashMap<Integer, PanelImage> samplers;
    int enables;
    int src, dst, srcAlpha, dstAlpha, equation, alphaEquation, channels, argb;
    float width, point, u, v, r, q;
    int mask, mode=GL_MODELVIEW, active=GL_TEXTURE0, missing, texturing, texturing1D;

    void restoreSamplers() {
      if (samplers == null) return;
      samplers.forEach(PanelImage::restoreSampler);
      samplers.clear();
    }

    void copy(Attributes from, int mask) {
      this.mask = mask;
      if ((mask & GL_COLOR_BUFFER_BIT) != 0) {
        src = from.src;
        dst = from.dst;
        srcAlpha = from.srcAlpha;
        dstAlpha = from.dstAlpha;
        equation = from.equation;
        alphaEquation = from.alphaEquation;
        channels = from.channels;
      }
      if ((mask & GL_CURRENT_BIT) != 0) {
        argb = from.argb;
        u = from.u;
        v = from.v;
        r = from.r;
        q = from.q;
      }
      if ((mask & GL_LINE_BIT) != 0) width = from.width;
      if ((mask & GL_POINT_BIT) != 0) point = from.point;
      if ((mask & GL_ENABLE_BIT) != 0) enables = from.enables;
      else {
        int bits = 0;
        for (int i = 0; i < GROUPS.length; i++) if ((mask & GROUPS[i]) != 0) bits |= 1 << i;
        enables = (enables & ~bits) | (from.enables & bits);
      }
      if ((mask & GL_SCISSOR_BIT) != 0) System.arraycopy(from.scissor, 0, scissor, 0, 4);
      if ((mask & GL_VIEWPORT_BIT) != 0) System.arraycopy(from.viewport, 0, viewport, 0, 4);
      if ((mask & GL_TRANSFORM_BIT) != 0) mode = from.mode;
      if ((mask & (GL_TEXTURE_BIT | GL_ENABLE_BIT)) != 0) {
        texturing = from.texturing;
        texturing1D = from.texturing1D;
      }
      if ((mask & GL_TEXTURE_BIT) != 0) {
        missing = from.missing;
        active = from.active;
        System.arraycopy(from.bindings, 0, bindings, 0, bindings.length);
        System.arraycopy(from.bindings1D, 0, bindings1D, 0, bindings1D.length);
      }
    }
  }

  private static final class MatrixStack {
    final Matrix4f value = new Matrix4f();
    final ArrayList<Matrix4f> saved = new ArrayList<>();
    int depth;

    void reset() {
      depth = 0;
      value.setIdentity();
    }

    void push() {
      if (depth == saved.size()) saved.add(new Matrix4f());
      saved.get(depth++).load(value);
    }

    void pop() {
      if (depth > 0) value.load(saved.get(--depth));
    }
  }

  private final Attributes state = new Attributes();

  Matrix4f model() { return model.value; }
  Attributes attributes() { return state; }
  Matrix4f coordinates() { return textures[0] == null ? null : textures[0].value; }

  private final MatrixStack model = new MatrixStack(), projection = new MatrixStack();
  private final MatrixStack[] textures = new MatrixStack[GL_TEXTURE31 - GL_TEXTURE0 + 1];
  private final Matrix4f operand = new Matrix4f();
  private final FloatBuffer elements = FloatBuffer.allocate(16);
  private final Vector3f vector = new Vector3f();
  private final ArrayList<Attributes> attributes = new ArrayList<>();
  private int attribDepth;

  public final PanelPrograms programs = new PanelPrograms();
  public final PanelTargets targets = new PanelTargets();

  // Creation and uniform setup can happen on a resource thread before frame zero.
  private static final ThreadLocal<PanelState> idle = ThreadLocal.withInitial(PanelState::new);
  public static PanelState context() {
    var pass = DrawPass.current();
    return pass == null ? idle.get() : pass.state;
  }

  boolean privateSource() { return targets.read != 0; }
  boolean offscreen() { return targets.blocked(); }
  boolean blocked() {
    return offscreen() || programs.blocked() || programs.binding() == 0 && (state.texturing & state.missing) != 0;
  }

  public String glGetString(int key) {
    return switch (key) {
      case GL_VENDOR -> "Headless";
      case GL_RENDERER -> "Vulkan";
      case GL_VERSION -> "3.3";
      case org.lwjgl.opengl.GL20.GL_SHADING_LANGUAGE_VERSION -> "3.30";
      default -> "";
    };
  }

  private int unit() { return 1 << (state.active - GL_TEXTURE0); }

  void missingTexture(boolean missing) {
    if (missing) state.missing |= unit();
    else state.missing &= ~unit();
  }

  void reset(int width, int height) {
    programs.reset();
    targets.reset();
    state.texturing = 1;
    state.texturing1D = 0;
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glBlendEquation(GL_FUNC_ADD);
    state.channels = 15;
    state.argb = -1;
    state.u = state.v = state.r = 0;
    state.q = state.width = state.point = 1;
    state.missing = 0;
    attribDepth = 0;
    model.reset();
    projection.reset();
    for (var matrix : textures) if (matrix != null) matrix.reset();
    state.enables = enableBit(GL_BLEND);
    state.active = GL_TEXTURE0;
    state.mode = GL_PROJECTION;
    glOrtho(0, width, 0, height, -4000, 4000);
    state.mode = GL_MODELVIEW;
    Arrays.fill(state.bindings, 0);
    Arrays.fill(state.bindings1D, 0);
    glViewport(0, 0, width, height);
    glScissor(0, 0, width, height);
    glLoadIdentity();
    glTranslatef(.01f, .01f, 0);
  }

  public void glColorMask(boolean r, boolean g, boolean b, boolean alpha) {
    state.channels = (r ? 1 : 0) | (g ? 2 : 0) | (b ? 4 : 0) | (alpha ? 8 : 0);
  }

  public void glBlendFunc(int src, int dst) { glBlendFuncSeparate(src, dst, src, dst); }

  public void glBlendFuncSeparate(int src, int dst, int srcAlpha, int dstAlpha) {
    state.src = src;
    state.dst = dst;
    state.srcAlpha = srcAlpha;
    state.dstAlpha = dstAlpha;
  }

  public void glBlendEquation(int mode) { glBlendEquationSeparate(mode, mode); }

  public void glBlendEquationSeparate(int rgb, int alpha) {
    state.equation = rgb;
    state.alphaEquation = alpha;
  }

  public boolean glIsEnabled(int cap) {
    if (cap == GL_TEXTURE_1D) return (state.texturing1D & unit()) != 0;
    if (cap == GL_TEXTURE_2D) return (state.texturing & unit()) != 0;
    int bit = enableBit(cap);
    if (bit != 0) return (state.enables & bit) != 0;
    DrawPass.unsupported("glIsEnabled(" + cap + ")");
    return false;
  }

  public boolean glGetBoolean(int name) {
    if (name == GL_TEXTURE_1D || name == GL_TEXTURE_2D || enableBit(name) != 0) return glIsEnabled(name);
    return glGetInteger(name) != 0;
  }

  public void glGetBoolean(int name, ByteBuffer out) {
    if (name == GL_COLOR_WRITEMASK) {
      for (int i = 0; i < 4; i++) out.put(out.position() + i, (byte) (state.channels >> i & 1));
    } else out.put(out.position(), (byte) (glGetBoolean(name) ? 1 : 0));
  }

  public int glGetInteger(int name) {
    if (DrawPass.current() == null) {
      switch (name) {
        case GL_ACTIVE_TEXTURE: return GL_TEXTURE0 + CpuTextureStore.selected();
        case GL_CLIENT_ATTRIB_STACK_DEPTH: return 0;
        case GL_UNPACK_ALIGNMENT, GL_PACK_ALIGNMENT: return 4;
        case GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS, GL_UNPACK_SKIP_PIXELS,
             GL_UNPACK_SWAP_BYTES, GL_UNPACK_LSB_FIRST, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS,
             GL_PACK_SKIP_PIXELS, GL_PACK_SWAP_BYTES, GL_PACK_LSB_FIRST: return 0;
      }
    }
    return switch (name) {
      case GL_MATRIX_MODE -> state.mode;
      case GL_COLOR_WRITEMASK -> state.channels & 1;
      case GL_BLEND_SRC, GL_BLEND_SRC_RGB -> state.src;
      case GL_BLEND_DST, GL_BLEND_DST_RGB -> state.dst;
      case GL_BLEND_SRC_ALPHA -> state.srcAlpha;
      case GL_BLEND_DST_ALPHA -> state.dstAlpha;
      case GL_BLEND_EQUATION -> state.equation;
      case GL_BLEND_EQUATION_ALPHA -> state.alphaEquation;
      case GL_ATTRIB_STACK_DEPTH -> attribDepth;
      case GL_MAX_ATTRIB_STACK_DEPTH -> PanelCommands.attributeLimit() == 0 ? 16 : PanelCommands.attributeLimit();
      case GL_CLIENT_ATTRIB_STACK_DEPTH -> DrawPass.current().arrays.depth();
      case GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS, GL_UNPACK_SKIP_PIXELS, GL_UNPACK_ALIGNMENT,
           GL_UNPACK_SWAP_BYTES, GL_UNPACK_LSB_FIRST, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS,
           GL_PACK_SKIP_PIXELS, GL_PACK_ALIGNMENT, GL_PACK_SWAP_BYTES, GL_PACK_LSB_FIRST ->
          DrawPass.current().arrays.pixelStore(name);
      case GL_MODELVIEW_STACK_DEPTH -> model.depth + 1;
      case GL_PROJECTION_STACK_DEPTH -> projection.depth + 1;
      case GL_TEXTURE_STACK_DEPTH -> textureMatrix().depth + 1;
      case GL_ACTIVE_TEXTURE -> state.active;
      case GL_MAX_TEXTURE_UNITS -> PanelCommands.textureUnits();
      case GL_TEXTURE_BINDING_1D -> bound(GL_TEXTURE_1D);
      case GL_TEXTURE_BINDING_2D -> bound();
      case GL_MAX_TEXTURE_SIZE -> 16384;
      case org.lwjgl.opengl.GL30.GL_RENDERBUFFER_BINDING -> targets.renderbuffer;
      case GL_CURRENT_PROGRAM -> programs.binding();
      case org.lwjgl.opengl.GL20.GL_MAX_TEXTURE_IMAGE_UNITS,
          org.lwjgl.opengl.GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS -> PanelCommands.SHADER_UNITS;
      case GL_DRAW_FRAMEBUFFER_BINDING -> targets.draw;
      case GL_READ_FRAMEBUFFER_BINDING -> targets.read;
      default -> {
        DrawPass.unsupported("glGetInteger(" + name + ")");
        yield 0;
      }
    };
  }

  public void glGetInteger(int name, IntBuffer out) {
    if (name == GL_SCISSOR_BOX) out.put(out.position(), state.scissor);
    else if (name == GL_VIEWPORT) out.put(out.position(), state.viewport);
    else if (name == GL_COLOR_WRITEMASK) {
      for (int i = 0; i < 4; i++) out.put(out.position() + i, state.channels >> i & 1);
    }
    else out.put(out.position(), glGetInteger(name));
  }

  private Matrix4f matrix(int name) {
    return switch (name) {
      case GL_MODELVIEW_MATRIX -> model.value;
      case GL_PROJECTION_MATRIX -> projection.value;
      case GL_TEXTURE_MATRIX -> textureMatrix().value;
      default -> null;
    };
  }

  public void glGetFloat(int name, FloatBuffer out) {
    var m = matrix(name);
    if (m != null) m.store(out.duplicate());
    else DrawPass.unsupported("glGetFloat(" + name + ", FloatBuffer)");
  }

  public void glGetDouble(int name, DoubleBuffer out) {
    var m = matrix(name);
    if (m == null) {
      DrawPass.unsupported("glGetDouble(" + name + ", DoubleBuffer)");
      return;
    }
    m.store(elements.clear());
    for (int i = 0; i < 16; i++) out.put(out.position() + i, elements.get(i));
  }

  public void glEnable(int cap) {
    if (cap == GL_TEXTURE_1D) state.texturing1D |= unit();
    else if (cap == GL_TEXTURE_2D) state.texturing |= unit();
    else state.enables |= enableBit(cap);
  }

  public void glDisable(int cap) {
    if (cap == GL_TEXTURE_1D) state.texturing1D &= ~unit();
    else if (cap == GL_TEXTURE_2D) state.texturing &= ~unit();
    else state.enables &= ~enableBit(cap);
  }

  public void glScissor(int x, int y, int width, int height) {
    box(state.scissor, x, y, width, height);
  }

  public void glViewport(int x, int y, int width, int height) {
    box(state.viewport, x, y, width, height);
  }

  private static void box(int[] box, int x, int y, int width, int height) {
    if (width < 0 || height < 0) return;
    box[0] = x;
    box[1] = y;
    box[2] = width;
    box[3] = height;
  }

  public void glActiveTexture(int unit) {
    int count = DrawPass.current() instanceof PanelCommands ? PanelCommands.SHADER_UNITS : state.bindings.length;
    if (unit >= GL_TEXTURE0 && unit < GL_TEXTURE0 + count) {
      state.active = unit;
      if (DrawPass.current() == null) CpuTextureStore.select(unit - GL_TEXTURE0);
    }
    else DrawPass.unsupported("glActiveTexture(" + unit + ")");
  }

  public int glGenTextures() { return PanelImage.allocate(); }

  public void glGenTextures(IntBuffer names) {
    for (int i = names.position(); i < names.limit(); ++i) names.put(i, glGenTextures());
  }

  public void glDeleteTextures(int id) {
    if (PanelImage.get(id) == null || ShipMaterials.resource(id) != null) return;
    PanelImage.forget(id);
    CpuTextureStore.delete(id);
    unbind(id, GL_TEXTURE_1D, state.bindings1D);
    unbind(id, GL_TEXTURE_2D, state.bindings);
  }

  private void unbind(int id, int target, int[] bindings) {
    for (int i = 0; i < bindings.length; ++i) {
      if (bindings[i] != id) continue;
      bindings[i] = 0;
      if (target == GL_TEXTURE_2D) state.missing &= ~(1 << i);
      if (DrawPass.current() instanceof PanelCommands panel) {
        var out = panel.reserve(5 + 9 + 5);
        if (state.active != GL_TEXTURE0 + i) out.put((byte) PanelOp.glActiveTexture.ordinal()).putInt(GL_TEXTURE0 + i);
        out.put((byte) PanelOp.glBindTexture.ordinal()).putInt(target).putInt(0);
        if (state.active != GL_TEXTURE0 + i) out.put((byte) PanelOp.glActiveTexture.ordinal()).putInt(state.active);
      }
    }
  }

  public void glDeleteTextures(IntBuffer names) {
    for (int i = names.position(); i < names.limit(); ++i) glDeleteTextures(names.get(i));
  }

  int bound() {
    return DrawPass.current() == null ? CpuTextureStore.bound() : state.bindings[state.active - GL_TEXTURE0];
  }

  private int bound(int target) {
    if (target == GL_TEXTURE_1D) return state.bindings1D[state.active - GL_TEXTURE0];
    return target == GL_TEXTURE_2D ? bound() : 0;
  }

  public boolean glIsTexture(int id) { return CpuTextureStore.exists(id) || PanelImage.get(id) != null; }

  // Resource-side image filters run before the first frame. They read CPU-side
  // level zero with the same dimensions, row order and padding as the player.
  public int glGetTexLevelParameteri(int target, int level, int name) {
    if (level != 0) return 0;
    int id = bound(target);
    var image = PanelImage.get(id);
    if (target == GL_TEXTURE_1D && name == GL_TEXTURE_INTERNAL_FORMAT)
      return image == null ? 0 : image.rowFormat();
    var storage = CpuTextureStore.image(id);
    var file = ShipMaterials.resource(id);
    if (storage == null && file != null) storage = file.storage();
    if (name == GL_TEXTURE_WIDTH) return image != null && image.width() != 0
        ? image.width() : storage == null ? 0 : storage.width();
    if (name == GL_TEXTURE_HEIGHT) return image != null && image.height() != 0
        ? image.height() : storage == null ? 0 : storage.height();
    return 0;
  }

  private static boolean matches(int storage, int channels, int type) {
    return switch (storage) {
      case GL_R32F -> channels == GL_RED && type == GL_FLOAT;
      case GL_RGBA32F -> channels == GL_RGBA && type == GL_FLOAT;
      case GL_RGBA8 -> channels == GL_RGBA && type == GL_UNSIGNED_BYTE;
      default -> false;
    };
  }

  public void glGetTexImage(int target, int level, int format, int type, Buffer dest) {
    int id = bound(target);
    var image = PanelImage.get(id);
    if (level == 0 && dest != null && (target == GL_TEXTURE_2D && matches(GL_RGBA8, format, type)
        || target == GL_TEXTURE_1D && image != null && matches(image.rowFormat(), format, type))) {
      var out = bytes(dest);
      var file = ShipMaterials.resource(id);
      try {
        ByteBuffer data = file != null ? PanelFiles.pixels(file).rgba() : image == null ? null : image.rgba();
        if (data != null && data.remaining() <= out.remaining()) {
          out.duplicate().put(data.duplicate());
          return;
        }
      } catch (java.io.IOException error) {
        DrawPass.unsupported("glGetTexImage: " + error.getMessage());
        return;
      }
    }
    DrawPass.unsupported("glGetTexImage without matching CPU-side pixels");
  }

  public void glTexParameteri(int target, int name, int value) {
    PanelImage.parameter(bound(target), name, value);
  }

  public void glTexParameterf(int target, int name, float value) {
    PanelImage.parameter(bound(target), name,
        new PanelImage.Parameter(PanelOp.glTexParameterf, Float.floatToRawIntBits(value), 0, 0, 0));
  }

  public void glTexParameter(int target, int name, IntBuffer values) {
    int i = values.position();
    PanelImage.parameter(bound(target), name,
        new PanelImage.Parameter(PanelOp.glTexParameteriv, values.get(i), values.get(i + 1),
            values.get(i + 2), values.get(i + 3)));
  }

  public void glTexParameter(int target, int name, FloatBuffer values) {
    int i = values.position();
    PanelImage.parameter(bound(target), name,
        new PanelImage.Parameter(PanelOp.glTexParameterfv, Float.floatToRawIntBits(values.get(i)),
            Float.floatToRawIntBits(values.get(i + 1)), Float.floatToRawIntBits(values.get(i + 2)),
            Float.floatToRawIntBits(values.get(i + 3))));
  }

  private static ByteBuffer bytes(Buffer data) {
    if (data instanceof ByteBuffer bytes) return bytes;
    return data == null ? null : java.lang.foreign.MemorySegment.ofBuffer(data).asByteBuffer();
  }

  public void glTexImage1D(int target, int level, int format, int width, int border,
      int channels, int type, Buffer data) {
    if (format == GL_RGBA) format = GL_RGBA8;
    if (border == 0 && target == GL_TEXTURE_1D && level == 0 && matches(format, channels, type)
        && row(format, width, 0, width, data)) return;
    DrawPass.unsupported("glTexImage1D without supported row data");
  }

  public void glTexSubImage1D(int target, int level, int offset, int count, int channels, int type, Buffer data) {
    if (count == 0) return;
    var prior = PanelImage.get(bound(GL_TEXTURE_1D));
    if (target == GL_TEXTURE_1D && level == 0 && data != null && prior != null
        && matches(prior.rowFormat(), channels, type)
        && row(prior.rowFormat(), prior.width(), offset, count, data)) return;
    DrawPass.unsupported("glTexSubImage1D without matching storage or pixels");
  }

  private boolean row(int format, int width, int offset, int count, Buffer data) {
    var pass = DrawPass.current();
    int id = bound(GL_TEXTURE_1D);
    if (id <= 0 || ShipMaterials.resource(id) != null) return false;
    var image = PanelImage.row(id, format, width, offset, count, bytes(data), pass == null ? null : pass.arrays);
    if (image == null) return false;
    if (pass instanceof PanelCommands panel)
      image.write(panel.reserve(1 + image.size()).put((byte) PanelOp.upload1D.ordinal()));
    return true;
  }

  public void glTexImage2D(int target, int level, int format, int width, int height, int border,
      int channels, int type, Buffer data) {
    var pixels = bytes(data);
    var pass = DrawPass.current();
    int id = bound();
    if (target == GL_TEXTURE_2D && level == 0 && border == 0
        && PanelImage.get(id) != null && ShipMaterials.resource(id) == null) {
      PanelImage image = null;
      if (pixels == null && (channels == GL_RGB || channels == GL_RGBA))
        image = PanelImage.storage(id, width, height);
      else if ((format == GL_RGBA || format == GL_RGBA8) && channels == GL_RGBA && type == GL_UNSIGNED_BYTE)
        image = PanelImage.upload(id, width, height, pixels, pass == null ? null : pass.arrays);
      if (image != null) {
        if (pass == null) CpuTextureStore.define(format, width, height, false);
        if (pass instanceof PanelCommands panel) {
          missingTexture(false);
          image.write(panel.reserve(1 + image.size()).put((byte) PanelOp.upload.ordinal()));
          if (targets.draw != 0) targets.select();
        }
        return;
      }
    }
    DrawPass.unsupported("glTexImage2D without complete RGBA pixels");
  }

  public void glBindTexture(int target, int texture) {
    if (target == GL_TEXTURE_1D) state.bindings1D[state.active - GL_TEXTURE0] = texture;
    else if (DrawPass.current() == null) {
      if (target == GL_TEXTURE_2D && (texture == 0 || glIsTexture(texture))) CpuTextureStore.bind(texture);
      else DrawPass.unsupported("outside draw pass GL11.glBindTexture(II)V");
    } else if (target == GL_TEXTURE_2D) state.bindings[state.active - GL_TEXTURE0] = texture;
  }

  // Like OpenGL, ignore a failed push. The next pop consumes the last successful save.
  // GL_TEXTURE_BIT saves the parameters of the objects bound at push time.
  // Remember them lazily so unmodified textures cost nothing on a normal draw.
  void saveSampler(int id, PanelImage image) {
    for (int i = 0; i < attribDepth; ++i) {
      var saved = attributes.get(i);
      if ((saved.mask & GL_TEXTURE_BIT) == 0) continue;
      for (int unit = 0; unit < saved.bindings.length; ++unit) {
        if (saved.bindings[unit] != id && saved.bindings1D[unit] != id) continue;
        if (saved.samplers == null) saved.samplers = new HashMap<>();
        saved.samplers.putIfAbsent(id, image);
        break;
      }
    }
  }

  void closeAttributes() {
    while (attribDepth != 0) attributes.get(--attribDepth).restoreSamplers();
  }

  public void glPushAttrib(int mask) {
    int limit = PanelCommands.attributeLimit();
    if (limit != 0 && attribDepth >= limit && DrawPass.current() instanceof PanelCommands) return;
    if (attribDepth == attributes.size()) attributes.add(new Attributes());
    attributes.get(attribDepth++).copy(state, mask);
  }

  public boolean emptyAttributes() { return attribDepth == 0; }

  public void glPopAttrib() {
    if (attribDepth == 0) return;
    var saved = attributes.get(--attribDepth);
    int previous = state.active;
    state.copy(saved, saved.mask);
    saved.restoreSamplers();
    // Select the restored unit before the recorded pop. Mesa can otherwise
    // restore GL_ACTIVE_TEXTURE while still pushing the previous unit's matrix.
    if (state.mode == GL_TEXTURE && state.active != previous && DrawPass.current() instanceof PanelCommands panel)
      panel.reserve(5).put((byte) PanelOp.glActiveTexture.ordinal()).putInt(state.active);
  }

  private MatrixStack textureMatrix() {
    int index = state.active - GL_TEXTURE0;
    if (textures[index] == null) textures[index] = new MatrixStack();
    return textures[index];
  }

  private MatrixStack stack() {
    return switch (state.mode) {
      case GL_TEXTURE -> textureMatrix();
      case GL_PROJECTION -> projection;
      default -> model;
    };
  }

  // GL_ALL_ATTRIB_BITS leaves matrix stacks untouched. The owner
  // already tracks each depth, including RC10 projections and texture units.
  void closeMatrices(PanelCommands panel) {
    closeMatrix(panel, GL_MODELVIEW, model);
    closeMatrix(panel, GL_PROJECTION, projection);
    for (int i = 0; i < textures.length; i++) {
      if (textures[i] == null || textures[i].depth == 0) continue;
      panel.reserve(5).put((byte) PanelOp.glActiveTexture.ordinal()).putInt(GL_TEXTURE0 + i);
      closeMatrix(panel, GL_TEXTURE, textures[i]);
    }
  }

  private static void closeMatrix(PanelCommands panel, int mode, MatrixStack stack) {
    if (stack.depth == 0) return;
    var out = panel.reserve(5 + stack.depth).put((byte) PanelOp.glMatrixMode.ordinal()).putInt(mode);
    for (int i = 0; i < stack.depth; i++) out.put((byte) PanelOp.glPopMatrix.ordinal());
  }

  public boolean emptyMatrixStack() { return stack().depth == 0; }

  public void glMatrixMode(int mode) { state.mode = mode; }
  public void glPushMatrix() { stack().push(); }
  public void glPopMatrix() { stack().pop(); }
  public void glLoadIdentity() { stack().value.setIdentity(); }
  public void glLoadMatrix(FloatBuffer data) { stack().value.load(data.duplicate()); }
  public void glLoadMatrix(DoubleBuffer data) { stack().value.load(convert(data)); }
  public void glMultMatrix(FloatBuffer data) { operand.load(data.duplicate()); multiply(); }
  public void glMultMatrix(DoubleBuffer data) { operand.load(convert(data)); multiply(); }

  private FloatBuffer convert(DoubleBuffer data) {
    elements.clear();
    for (int i = 0; i < 16; i++) elements.put((float) data.get(data.position() + i));
    return elements.flip();
  }

  private void multiply() {
    var value = stack().value;
    Matrix4f.mul(value, operand, value);
  }

  public void glTranslatef(float x, float y, float z) {
    vector.set(x, y, z);
    stack().value.translate(vector);
  }

  public void glScalef(float x, float y, float z) {
    vector.set(x, y, z);
    stack().value.scale(vector);
  }

  public void glRotatef(float angle, float x, float y, float z) {
    if (x == 0 && y == 0 && z == 0) return;
    vector.set(x, y, z);
    vector.normalise();
    stack().value.rotate((float) Math.toRadians(angle), vector);
  }

  public void glTranslated(double x, double y, double z) { glTranslatef((float) x, (float) y, (float) z); }
  public void glScaled(double x, double y, double z) { glScalef((float) x, (float) y, (float) z); }
  public void glRotated(double a, double x, double y, double z) { glRotatef((float) a, (float) x, (float) y, (float) z); }

  public void glOrtho(double left, double right, double bottom, double top, double near, double far) {
    if (left == right || bottom == top || near == far) return;
    glTranslated(-(right + left) / (right - left), -(top + bottom) / (top - bottom), -(far + near) / (far - near));
    glScaled(2 / (right - left), 2 / (top - bottom), -2 / (far - near));
  }

  public void glFrustum(double left, double right, double bottom, double top, double near, double far) {
    if (left == right || bottom == top || near == far || near <= 0 || far <= 0) return;
    operand.setZero();
    operand.m00 = (float) (2 * near / (right - left));
    operand.m11 = (float) (2 * near / (top - bottom));
    operand.m20 = (float) ((right + left) / (right - left));
    operand.m21 = (float) ((top + bottom) / (top - bottom));
    operand.m22 = (float) (-(far + near) / (far - near));
    operand.m23 = -1;
    operand.m32 = (float) (-2 * far * near / (far - near));
    multiply();
  }
}
