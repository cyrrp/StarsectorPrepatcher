package com.starsector.prepatcher.headless.core;

import static com.starsector.prepatcher.headless.core.PanelOp.*;
import static java.lang.foreign.ValueLayout.*;

import java.lang.foreign.MemorySegment;
import java.nio.*;
import java.util.Arrays;
import org.lwjgl.opengl.GL11;

/** Read LWJGL 2 client arrays at draw time. Copy the actual components, excluding stride padding. */
public final class PanelArrays {
  // Wire order, followed by the optional element indices.
  private static final int VERTEX = 0, COLOR = 1, TEX = 2, NORMAL = 3, EDGE = 4;
  private static final int BYTE = 0x1400, UBYTE = 0x1401, SHORT = 0x1402, USHORT = 0x1403,
      INT = 0x1404, UINT = 0x1405, FLOAT = 0x1406, DOUBLE = 0x140a;

  private record Pointer(MemorySegment data, int size, int type, int stride, int bytes) {
    boolean contains(long last) { return last * stride + size * bytes <= data.byteSize(); }

    double get(long i, int component) {
      if (component >= size) return component == 3 ? 1 : 0;
      long offset = i * stride + component * bytes;
      return switch (type) {
        case BYTE -> data.get(JAVA_BYTE, offset);
        case UBYTE -> Byte.toUnsignedInt(data.get(JAVA_BYTE, offset));
        case SHORT -> data.get(JAVA_SHORT_UNALIGNED, offset);
        case USHORT -> Short.toUnsignedInt(data.get(JAVA_SHORT_UNALIGNED, offset));
        case INT -> data.get(JAVA_INT_UNALIGNED, offset);
        case UINT -> Integer.toUnsignedLong(data.get(JAVA_INT_UNALIGNED, offset));
        case FLOAT -> data.get(JAVA_FLOAT_UNALIGNED, offset);
        default -> data.get(JAVA_DOUBLE_UNALIGNED, offset);
      };
    }

    long packedSize(long count) { return 12 + count * size * bytes; }

    void write(ByteBuffer out, long first, long count) {
      int element = size * bytes, n = Math.toIntExact(count * element);
      out.putInt(type).putInt(size).putInt(n);
      var dest = MemorySegment.ofBuffer(out);
      if (stride == element) MemorySegment.copy(data, first * stride, dest, 0, n);
      else for (long j = 0; j < count; j++)
        MemorySegment.copy(data, (first + j) * stride, dest, j * element, element);
      out.position(out.position() + n);
    }

    double normalized(long i, int component) {
      if (component == size) return 1;
      double value = get(i, component);
      if (type == FLOAT || type == DOUBLE) return value;
      boolean signed = (type & 1) == 0;
      // The compatibility path for a single element maps signed integer endpoints symmetrically.
      if (signed) return (2 * value + 1) / ((1L << (bytes * 8)) - 1);
      int bits = bytes * 8;
      return Math.max(-1, value / ((1L << bits) - 1));
    }
  }

  private void pointer(int kind, int size, int type, int stride, Buffer data) {
    pointers[kind] = null;
    if (data == null) {
      DrawPass.unsupported("GL11 VBO pointer");
      return;
    }
    int bytes = switch (type) {
      case SHORT -> 2;
      case INT, FLOAT -> 4;
      case DOUBLE -> 8;
      case BYTE -> kind == COLOR || kind == NORMAL ? 1 : 0;
      case UBYTE -> kind == COLOR || kind == EDGE ? 1 : 0;
      case USHORT -> kind == COLOR ? 2 : 0;
      case UINT -> kind == COLOR ? 4 : 0;
      default -> 0;
    };
    if (size < (kind == VERTEX ? 2 : kind == COLOR ? 3 : 1) || size > 4 || stride < 0 || bytes == 0) {
      DrawPass.unsupported("GL11 client pointer");
      return;
    }
    // LWJGL takes the current address, keeps the backing storage live, and counts the stride in bytes.
    pointers[kind] = new Pointer(MemorySegment.ofBuffer(data), size, type, stride == 0 ? size * bytes : stride, bytes);
  }

  // Pixel store and array pointers share one GL11 client stack. The display has
  // its own stack for isolating frames and never receives a plugin's push or pop.
  private static final int FIRST = GL11.GL_UNPACK_SWAP_BYTES;
  private static final int[] DEFAULTS = new int[GL11.GL_PACK_ALIGNMENT - FIRST + 1];
  static {
    DEFAULTS[GL11.GL_UNPACK_ALIGNMENT - FIRST] = DEFAULTS[GL11.GL_PACK_ALIGNMENT - FIRST] = 4;
  }
  private final int[] store = DEFAULTS.clone();

  int pixelStore(int name) { return store[name - FIRST]; }

  public void glPixelStorei(int name, int value) {
    if (name >= FIRST && name <= GL11.GL_PACK_ALIGNMENT) store[name - FIRST] = value;
  }

  public void glPixelStoref(int name, float value) { glPixelStorei(name, Math.round(value)); }

  private record Saved(int enabled, Pointer[] pointers, int[] pixels, Saved previous) {}
  private Saved saved;
  private int depth;

  int depth() { return depth; }
  private int enabled;
  private Pointer[] pointers = new Pointer[EDGE + 1];

  void reset() {
    saved = null;
    depth = enabled = 0;
    System.arraycopy(DEFAULTS, 0, store, 0, store.length);
    Arrays.fill(pointers, null);
  }

  public void glPushClientAttrib(int mask) {
    saved = new Saved(enabled, (mask & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0 ? pointers.clone() : null,
        (mask & GL11.GL_CLIENT_PIXEL_STORE_BIT) != 0 ? store.clone() : null, saved);
    depth++;
  }

  public void glPopClientAttrib() {
    if (saved == null) {
      DrawPass.unsupported("glPopClientAttrib underflow");
      return;
    }
    if (saved.pointers != null) {
      enabled = saved.enabled;
      pointers = saved.pointers;
    }
    if (saved.pixels != null) restorePixels(saved.pixels);
    saved = saved.previous;
    depth--;
  }

  // Client attributes are not part of GL_ALL_ATTRIB_BITS. Record only the changes.
  void resetPixels() { restorePixels(DEFAULTS); }

  private void restorePixels(int[] target) {
    for (int i = 0; i < store.length; i++)
      if (target[i] != store[i]) GL11.glPixelStorei(FIRST + i, target[i]);
  }

  private static int flag(int state) {
    return switch (state) {
      case GL11.GL_VERTEX_ARRAY -> 1 << VERTEX;
      case GL11.GL_COLOR_ARRAY -> 1 << COLOR;
      case GL11.GL_TEXTURE_COORD_ARRAY -> 1 << TEX;
      case GL11.GL_NORMAL_ARRAY -> 1 << NORMAL;
      case GL11.GL_EDGE_FLAG_ARRAY -> 1 << EDGE;
      default -> {
        DrawPass.unsupported("GL11 client state " + state);
        yield 0;
      }
    };
  }

  public void glEnableClientState(int state) { enabled |= flag(state); }
  public void glDisableClientState(int state) { enabled &= ~flag(state); }

  public void glVertexPointer(int n, int s, FloatBuffer b) { pointer(VERTEX, n, FLOAT, s, b); }
  public void glVertexPointer(int n, int s, DoubleBuffer b) { pointer(VERTEX, n, DOUBLE, s, b); }
  public void glVertexPointer(int n, int s, IntBuffer b) { pointer(VERTEX, n, INT, s, b); }
  public void glVertexPointer(int n, int s, ShortBuffer b) { pointer(VERTEX, n, SHORT, s, b); }
  public void glVertexPointer(int n, int t, int s, ByteBuffer b) { pointer(VERTEX, n, t, s, b); }
  public void glVertexPointer(int n, int t, int s, long offset) { pointer(VERTEX, n, t, s, null); }

  public void glColorPointer(int n, int s, FloatBuffer b) { pointer(COLOR, n, FLOAT, s, b); }
  public void glColorPointer(int n, int s, DoubleBuffer b) { pointer(COLOR, n, DOUBLE, s, b); }
  public void glColorPointer(int n, boolean unsigned, int s, ByteBuffer b) {
    pointer(COLOR, n, unsigned ? UBYTE : BYTE, s, b);
  }
  public void glColorPointer(int n, int t, int s, ByteBuffer b) { pointer(COLOR, n, t, s, b); }
  public void glColorPointer(int n, int t, int s, long offset) { pointer(COLOR, n, t, s, null); }

  public void glTexCoordPointer(int n, int s, FloatBuffer b) { pointer(TEX, n, FLOAT, s, b); }
  public void glTexCoordPointer(int n, int s, DoubleBuffer b) { pointer(TEX, n, DOUBLE, s, b); }
  public void glTexCoordPointer(int n, int s, IntBuffer b) { pointer(TEX, n, INT, s, b); }
  public void glTexCoordPointer(int n, int s, ShortBuffer b) { pointer(TEX, n, SHORT, s, b); }
  public void glTexCoordPointer(int n, int t, int s, ByteBuffer b) { pointer(TEX, n, t, s, b); }
  public void glTexCoordPointer(int n, int t, int s, long offset) { pointer(TEX, n, t, s, null); }

  public void glNormalPointer(int s, ByteBuffer b) { pointer(NORMAL, 3, BYTE, s, b); }
  public void glNormalPointer(int s, FloatBuffer b) { pointer(NORMAL, 3, FLOAT, s, b); }
  public void glNormalPointer(int s, DoubleBuffer b) { pointer(NORMAL, 3, DOUBLE, s, b); }
  public void glNormalPointer(int s, IntBuffer b) { pointer(NORMAL, 3, INT, s, b); }
  public void glNormalPointer(int t, int s, ByteBuffer b) { pointer(NORMAL, 3, t, s, b); }
  public void glNormalPointer(int t, int s, long offset) { pointer(NORMAL, 3, t, s, null); }
  public void glEdgeFlagPointer(int s, ByteBuffer b) { pointer(EDGE, 1, UBYTE, s, b); }
  public void glEdgeFlagPointer(int s, long offset) { pointer(EDGE, 1, UBYTE, s, null); }

  public void glInterleavedArrays(int f, int s, ByteBuffer b) { interleaved(f, s, b); }
  public void glInterleavedArrays(int f, int s, FloatBuffer b) { interleaved(f, s, b); }
  public void glInterleavedArrays(int f, int s, DoubleBuffer b) { interleaved(f, s, b); }
  public void glInterleavedArrays(int f, int s, IntBuffer b) { interleaved(f, s, b); }
  public void glInterleavedArrays(int f, int s, ShortBuffer b) { interleaved(f, s, b); }
  public void glInterleavedArrays(int f, int s, long offset) { interleaved(f, s, null); }

  // GL11 specifies the layout in the order texture, colour, normal, position.
  // A packed colour takes one float's space in the interleaved record.
  private record Layout(int tex, int colorWords, boolean normal, int vertex) {}

  private void interleaved(int format, int stride, Buffer b) {
    var layout = switch (format) {
      case GL11.GL_V2F -> new Layout(0, 0, false, 2);
      case GL11.GL_V3F -> new Layout(0, 0, false, 3);
      case GL11.GL_C4UB_V2F -> new Layout(0, 1, false, 2);
      case GL11.GL_C4UB_V3F -> new Layout(0, 1, false, 3);
      case GL11.GL_C3F_V3F -> new Layout(0, 3, false, 3);
      case GL11.GL_N3F_V3F -> new Layout(0, 0, true, 3);
      case GL11.GL_C4F_N3F_V3F -> new Layout(0, 4, true, 3);
      case GL11.GL_T2F_V3F -> new Layout(2, 0, false, 3);
      case GL11.GL_T4F_V4F -> new Layout(4, 0, false, 4);
      case GL11.GL_T2F_C4UB_V3F -> new Layout(2, 1, false, 3);
      case GL11.GL_T2F_C3F_V3F -> new Layout(2, 3, false, 3);
      case GL11.GL_T2F_N3F_V3F -> new Layout(2, 0, true, 3);
      case GL11.GL_T2F_C4F_N3F_V3F -> new Layout(2, 4, true, 3);
      case GL11.GL_T4F_C4F_N3F_V4F -> new Layout(4, 4, true, 4);
      default -> null;
    };
    if (layout == null || stride < 0 || b == null) {
      DrawPass.unsupported("GL11 interleaved array format or buffer");
      enabled = 0;
      return;
    }
    var data = MemorySegment.ofBuffer(b);
    int color = 4 * layout.tex, normal = color + 4 * layout.colorWords;
    int vertex = normal + (layout.normal ? 12 : 0);
    if (stride == 0) stride = vertex + 4 * layout.vertex;
    enabled = 0;
    if (layout.tex > 0) component(TEX, data, 0, layout.tex, stride, FLOAT);
    if (layout.colorWords == 1) component(COLOR, data, color, 4, stride, UBYTE);
    else if (layout.colorWords > 0) component(COLOR, data, color, layout.colorWords, stride, FLOAT);
    if (layout.normal) component(NORMAL, data, normal, 3, stride, FLOAT);
    component(VERTEX, data, vertex, layout.vertex, stride, FLOAT);
  }

  private void component(int kind, MemorySegment data, int offset, int size, int stride, int type) {
    enabled |= 1 << kind;
    pointers[kind] = offset > data.byteSize() ? null
        : new Pointer(data.asSlice(offset), size, type, stride, type == UBYTE ? 1 : 4);
  }

  public void glDrawArrays(int mode, int first, int count) { draw(mode, first, count, null); }
  public void glDrawElements(int mode, ByteBuffer b) { indexed(mode, b.remaining(), UBYTE, b); }
  public void glDrawElements(int mode, ShortBuffer b) { indexed(mode, b.remaining(), USHORT, b); }
  public void glDrawElements(int mode, IntBuffer b) { indexed(mode, b.remaining(), UINT, b); }
  public void glDrawElements(int mode, int count, int type, ByteBuffer b) { indexed(mode, count, type, b); }

  private void indexed(int mode, int count, int type, Buffer data) {
    int width = switch (type) {
      case UBYTE -> 1;
      case USHORT -> 2;
      case UINT -> 4;
      default -> 0;
    };
    var indices = new Pointer(MemorySegment.ofBuffer(data), 1, type, width, width);
    if (width == 0 || !indices.contains((long) count - 1)) DrawPass.unsupported("GL11 client indices");
    else draw(mode, 0, count, indices);
  }

  private boolean bound(int kind) { return (enabled & (1 << kind)) != 0; }

  private boolean available(long last) {
    for (int i = 0; i < pointers.length; i++)
      if (bound(i) && (pointers[i] == null || !pointers[i].contains(last))) return false;
    return true;
  }

  private static long size(Pointer data, long count) { return data == null ? 4 : data.packedSize(count); }

  private static void write(ByteBuffer out, Pointer data, long first, long count) {
    if (data == null) out.putInt(0);
    else data.write(out, first, count);
  }

  // Keep the draw call as well as its native component types. In particular drivers
  // may split an indexed GL_QUADS primitive differently from immediate mode.
  private void draw(int mode, int first, int count, Pointer indices) {
    var pass = DrawPass.current();
    if (pass.blocked() || count == 0 || !bound(VERTEX)) return;
    if (first < 0 || count < 0 || mode < 0 || mode > 9) {
      DrawPass.unsupported("GL11 client array draw");
      return;
    }
    long n = count;
    if (indices != null) {
      n = 0;
      for (int j = 0; j < count; j++) n = Math.max(n, (long) indices.get(j, 0) + 1);
    }
    if (!available(first + n - 1)) {
      DrawPass.unsupported("GL11 client array range");
      return;
    }
    if (pass instanceof WorldGeometry) {
      GL11.glBegin(mode);
      for (int i = 0; i < count; ++i) glArrayElement(indices == null ? first + i : (int) indices.get(i, 0));
      GL11.glEnd();
      return;
    }
    boolean programmable = pass.state.programs.binding() != 0;
    long bytes = (programmable ? 13 : 9) + size(indices, count);
    for (int i = 0; i < pointers.length; i++) bytes += size(bound(i) ? pointers[i] : null, n);
    var out = ((PanelCommands) pass).reserve(Math.toIntExact(bytes));
    out.put((byte) drawArrays.ordinal()).putInt(mode).putInt(count);
    if (programmable) out.putInt(first); // gl_VertexID precedes the compacted client arrays
    for (int i = 0; i < pointers.length; i++) write(out, bound(i) ? pointers[i] : null, first, n);
    write(out, indices, 0, count);
  }

  // glArrayElement may be called inside glBegin/glEnd, where rebinding arrays is illegal.
  public void glArrayElement(int i) {
    if (DrawPass.current().blocked() || enabled == 0) return;
    if (i < 0 || !available(i)) {
      DrawPass.unsupported("glArrayElement index");
      return;
    }
    var color = pointers[COLOR];
    var tex = pointers[TEX];
    var normal = pointers[NORMAL];
    var vertex = pointers[VERTEX];
    if (bound(EDGE)) GL11.glEdgeFlag(pointers[EDGE].get(i, 0) != 0);
    if (bound(NORMAL)) GL11.glNormal3d(normal.normalized(i, 0), normal.normalized(i, 1), normal.normalized(i, 2));
    if (bound(COLOR)) GL11.glColor4d(color.normalized(i, 0), color.normalized(i, 1), color.normalized(i, 2),
        color.normalized(i, 3));
    if (bound(TEX)) GL11.glTexCoord4d(tex.get(i, 0), tex.get(i, 1), tex.get(i, 2), tex.get(i, 3));
    if (bound(VERTEX)) GL11.glVertex4d(vertex.get(i, 0), vertex.get(i, 1), vertex.get(i, 2), vertex.get(i, 3));
  }
}
