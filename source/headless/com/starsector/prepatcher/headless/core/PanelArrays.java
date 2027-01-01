package com.starsector.prepatcher.headless.core;

import static com.starsector.prepatcher.headless.core.PanelOp.*;
import static java.lang.foreign.ValueLayout.*;

import java.lang.foreign.MemorySegment;
import java.nio.*;
import org.lwjgl.opengl.GL11;

/** Read LWJGL 2 client arrays at draw time. Copy the actual components, excluding stride padding. */
public final class PanelArrays {
  private static final int CLIENT_VERTEX_ARRAY_BIT = 2, VERTEX = 1, COLOR = 2, TEX = 4;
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

    double color(long i, int component) {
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

  private static Pointer pointer(int kind, int size, int type, int stride, Buffer data) {
    if (data == null) {
      DrawPass.unsupported("GL11 VBO pointer");
      return null;
    }
    int bytes = switch (type) {
      case SHORT -> 2;
      case INT, FLOAT -> 4;
      case DOUBLE -> 8;
      case BYTE, UBYTE -> kind == COLOR ? 1 : 0;
      case USHORT -> kind == COLOR ? 2 : 0;
      case UINT -> kind == COLOR ? 4 : 0;
      default -> 0;
    };
    if (size < (kind == VERTEX ? 2 : kind == COLOR ? 3 : 1) || size > 4 || stride < 0 || bytes == 0) {
      DrawPass.unsupported("GL11 client pointer");
      return null;
    }
    // LWJGL takes the current address, keeps the backing storage live, and counts the stride in bytes.
    return new Pointer(MemorySegment.ofBuffer(data), size, type, stride == 0 ? size * bytes : stride, bytes);
  }

  private record Saved(int mask, int enabled, Pointer vertex, Pointer color, Pointer tex, Saved previous) {}
  private Saved saved;
  private int enabled;
  private Pointer vertex, color, tex;

  void reset() {
    saved = null;
    enabled = 0;
    vertex = color = tex = null;
  }

  public void glPushClientAttrib(int mask) {
    saved = new Saved(mask, enabled, vertex, color, tex, saved);
  }

  public void glPopClientAttrib() {
    if (saved == null) {
      DrawPass.unsupported("glPopClientAttrib underflow");
      return;
    }
    if ((saved.mask & CLIENT_VERTEX_ARRAY_BIT) != 0) {
      enabled = saved.enabled;
      vertex = saved.vertex;
      color = saved.color;
      tex = saved.tex;
    }
    saved = saved.previous;
  }

  private static int flag(int state) {
    return switch (state) {
      case 0x8074 -> VERTEX;
      case 0x8076 -> COLOR;
      case 0x8078 -> TEX;
      default -> {
        DrawPass.unsupported("GL11 client state " + state);
        yield 0;
      }
    };
  }

  public void glEnableClientState(int state) { enabled |= flag(state); }
  public void glDisableClientState(int state) { enabled &= ~flag(state); }

  public void glVertexPointer(int n, int s, FloatBuffer b) { vertex = pointer(VERTEX, n, FLOAT, s, b); }
  public void glVertexPointer(int n, int s, DoubleBuffer b) { vertex = pointer(VERTEX, n, DOUBLE, s, b); }
  public void glVertexPointer(int n, int s, IntBuffer b) { vertex = pointer(VERTEX, n, INT, s, b); }
  public void glVertexPointer(int n, int s, ShortBuffer b) { vertex = pointer(VERTEX, n, SHORT, s, b); }
  public void glVertexPointer(int n, int t, int s, ByteBuffer b) { vertex = pointer(VERTEX, n, t, s, b); }
  public void glVertexPointer(int n, int t, int s, long offset) { vertex = pointer(VERTEX, n, t, s, null); }

  public void glColorPointer(int n, int s, FloatBuffer b) { color = pointer(COLOR, n, FLOAT, s, b); }
  public void glColorPointer(int n, int s, DoubleBuffer b) { color = pointer(COLOR, n, DOUBLE, s, b); }
  public void glColorPointer(int n, boolean unsigned, int s, ByteBuffer b) {
    color = pointer(COLOR, n, unsigned ? UBYTE : BYTE, s, b);
  }
  public void glColorPointer(int n, int t, int s, ByteBuffer b) { color = pointer(COLOR, n, t, s, b); }
  public void glColorPointer(int n, int t, int s, long offset) { color = pointer(COLOR, n, t, s, null); }

  public void glTexCoordPointer(int n, int s, FloatBuffer b) { tex = pointer(TEX, n, FLOAT, s, b); }
  public void glTexCoordPointer(int n, int s, DoubleBuffer b) { tex = pointer(TEX, n, DOUBLE, s, b); }
  public void glTexCoordPointer(int n, int s, IntBuffer b) { tex = pointer(TEX, n, INT, s, b); }
  public void glTexCoordPointer(int n, int s, ShortBuffer b) { tex = pointer(TEX, n, SHORT, s, b); }
  public void glTexCoordPointer(int n, int t, int s, ByteBuffer b) { tex = pointer(TEX, n, t, s, b); }
  public void glTexCoordPointer(int n, int t, int s, long offset) { tex = pointer(TEX, n, t, s, null); }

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

  private boolean bound(int kind) { return (enabled & kind) != 0; }

  private boolean available(long last) {
    return (!bound(VERTEX) || vertex != null && vertex.contains(last))
        && (!bound(COLOR) || color != null && color.contains(last))
        && (!bound(TEX) || tex != null && tex.contains(last));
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
    var out = ((PanelCommands) pass).commands;
    var colors = bound(COLOR) ? color : null;
    var coords = bound(TEX) ? tex : null;
    if (9 + size(vertex, n) + size(colors, n) + size(coords, n)
        + size(indices, count) > out.remaining()) {
      DrawPass.unsupported("GL11 client array range");
      return;
    }
    out.put((byte) drawArrays.ordinal()).putInt(mode).putInt(count);
    vertex.write(out, first, n);
    write(out, colors, first, n);
    write(out, coords, first, n);
    write(out, indices, 0, count);
  }

  // glArrayElement may be called inside glBegin/glEnd, where rebinding arrays is illegal.
  public void glArrayElement(int i) {
    if (DrawPass.current().blocked() || enabled == 0) return;
    if (i < 0 || !available(i)) {
      DrawPass.unsupported("glArrayElement index");
      return;
    }
    if (bound(COLOR)) GL11.glColor4d(color.color(i, 0), color.color(i, 1), color.color(i, 2), color.color(i, 3));
    if (bound(TEX)) GL11.glTexCoord4d(tex.get(i, 0), tex.get(i, 1), tex.get(i, 2), tex.get(i, 3));
    if (bound(VERTEX)) GL11.glVertex4d(vertex.get(i, 0), vertex.get(i, 1), vertex.get(i, 2), vertex.get(i, 3));
  }
}
