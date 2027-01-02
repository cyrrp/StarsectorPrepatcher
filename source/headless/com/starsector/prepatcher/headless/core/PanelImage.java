package com.starsector.prepatcher.headless.core;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL30.GL_R32F;
import static org.lwjgl.opengl.GL30.GL_RGBA32F;
import static org.lwjgl.opengl.GL33.GL_TEXTURE_SWIZZLE_R;
import static org.lwjgl.opengl.GL33.GL_TEXTURE_SWIZZLE_RGBA;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Snapshot of a texture’s parameters and, for an in-memory image, its pixels. */
record PanelImage(int width, int height, ByteBuffer rgba, Map<Integer, Parameter> parameters, int rowFormat) {
  record Parameter(PanelOp op, int x, int y, int z, int w) {
    void write(ByteBuffer out, int name) {
      out.put((byte) op.ordinal()).putInt(name).putInt(x);
      if (op.elements == 4) out.putInt(y).putInt(z).putInt(w);
    }
  }

  private static final ConcurrentHashMap<Integer, PanelImage> images = new ConcurrentHashMap<>();
  private static final PanelImage EMPTY = new PanelImage(0, 0, null, Map.of(), 0);

  static PanelImage get(int id) { return images.get(id); }
  static void forget(int id) { images.remove(id); }
  static void clear() {
    images.clear();
    PanelPrograms.clear();
    PanelTargets.clear();
  }

  static int allocate() {
    int id = CpuTextureStore.allocate();
    images.put(id, EMPTY);
    return id;
  }

  static void parameter(int id, int name, int value) {
    parameter(id, name, new Parameter(PanelOp.glTexParameteri, value, 0, 0, 0));
  }

  static void parameter(int id, int name, Parameter value) {
    if (id <= 0) return;
    // The vector and component names modify the same four parameters.
    if (name == GL_TEXTURE_SWIZZLE_RGBA && value.op.elements == 4) {
      var scalar = value.op == PanelOp.glTexParameteriv ? PanelOp.glTexParameteri : PanelOp.glTexParameterf;
      int key = GL_TEXTURE_SWIZZLE_R;
      for (int component : new int[]{value.x, value.y, value.z, value.w})
        parameter(id, key++, new Parameter(scalar, component, 0, 0, 0));
      return;
    }
    var image = images.getOrDefault(id, EMPTY);
    if (value.equals(image.parameters.get(name))) return;
    var pass = DrawPass.current();
    if (pass != null) pass.state.saveSampler(id, image);
    var params = new HashMap<>(image.parameters);
    params.put(name, value);
    images.put(id, new PanelImage(image.width, image.height, image.rgba, Map.copyOf(params), image.rowFormat));
  }

  static void restoreSampler(int id, PanelImage saved) {
    images.computeIfPresent(id, (key, image) ->
        new PanelImage(image.width, image.height, image.rgba, saved.parameters, image.rowFormat));
  }

  // Reserve texture storage without sending a window-sized block of zeroes on every draw.
  static PanelImage storage(int id, int w, int h) {
    if (id <= 0 || w <= 0 || h <= 0) return null;
    var image = new PanelImage(w, h, null, images.getOrDefault(id, EMPTY).parameters, 0);
    images.put(id, image);
    return image;
  }

  // LWJGL pointers start at the buffer's current position. Keep the GL row order.
  static PanelImage upload(int id, int w, int h, ByteBuffer pixels, PanelArrays unpack) {
    if (id <= 0 || w <= 0 || h <= 0 || w > 16384 || h > 16384 || pixels == null
        || 4L * w * h > pixels.remaining()) return null;
    int row = w * 4;
    long start = pixels.position(), step = row;
    if (unpack != null) {
      int length = unpack.pixelStore(GL_UNPACK_ROW_LENGTH);
      int align = unpack.pixelStore(GL_UNPACK_ALIGNMENT);
      step = ((length == 0 ? row : 4L * length) + align - 1) & -align;
      start += step * unpack.pixelStore(GL_UNPACK_SKIP_ROWS) + 4L * unpack.pixelStore(GL_UNPACK_SKIP_PIXELS);
      if (start + (h - 1) * step + row > pixels.limit()) return null;
    }
    var bytes = ByteBuffer.allocate(row * h);
    for (int y = 0; y < h; ++y) bytes.put(y * row, pixels, (int) (start + y * step), row);
    var image = new PanelImage(w, h, bytes.asReadOnlyBuffer(), images.getOrDefault(id, EMPTY).parameters, 0);
    images.put(id, image);
    return image;
  }

  // The initial binding may already belong to an earlier draw. Never update its
  // buffer in place. A partial write also survives a dropped frame.
  static PanelImage row(int id, int format, int width, int offset, int count,
      ByteBuffer pixels, PanelArrays unpack) {
    var prior = images.get(id);
    if (prior == null || width <= 0 || width > 16384 || count <= 0 || offset < 0 || offset > width - count)
      return null;
    ByteBuffer data = null;
    if (pixels != null) {
      int stride = format == GL_RGBA32F ? 16 : 4;
      int size = stride * count;
      long start = pixels.position() + (unpack == null ? 0L : (long) stride * unpack.pixelStore(GL_UNPACK_SKIP_PIXELS));
      if (start < 0 || start + size > pixels.limit()) return null;
      var copy = ByteBuffer.allocate(stride * width);
      if (count < width && prior.rgba != null) copy.put(0, prior.rgba, 0, copy.capacity());
      copy.put(offset * stride, pixels, (int) start, size);
      if (unpack != null && format != GL_RGBA8 && unpack.pixelStore(GL_UNPACK_SWAP_BYTES) != 0) {
        for (int i = offset * stride; i < (offset + count) * stride; i += 4)
          copy.putInt(i, Integer.reverseBytes(copy.getInt(i)));
      }
      data = copy.asReadOnlyBuffer();
    }
    var image = new PanelImage(width, 1, data, prior.parameters, format);
    images.put(id, image);
    return image;
  }

  int size() { return 8 + (rgba == null ? 0 : rgba.remaining()); }

  void write(ByteBuffer out) {
    // Signed width distinguishes storage-only, negative height counts float components.
    out.putInt(rgba == null ? -width : width).putInt(switch (rowFormat) {
      case GL_R32F -> -1;
      case GL_RGBA32F -> -4;
      default -> height;
    });
    if (rgba != null) out.put(rgba.duplicate());
  }
}
