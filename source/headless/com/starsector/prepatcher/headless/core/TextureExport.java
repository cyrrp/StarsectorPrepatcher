package com.starsector.prepatcher.headless.core;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Explicit client-side snapshot. CPU loader metadata remains pixel-free. */
public final class TextureExport {
  private TextureExport() {}

  /**
   * TXR1, then little-endian uint32 logical name, storage width and height, then
   * tightly packed RGBA8 rows from the top left. The client owns the returned
   * read-only buffer. Source colors are straight, converted through getRGB.
   * Smaller decoded images occupy the top left with transparent padding. The
   * caller specifies each sprite's region independently of its world dimensions.
   */
  public static ByteBuffer rgba8(int logicalId, BufferedImage decoded) {
    return rgba8(logicalId, decoded, CpuTextureStore.image(logicalId));
  }

  /** Export with the recorded metadata even if the loader has since unloaded the texture. */
  public static ByteBuffer rgba8(int logicalId, BufferedImage decoded, CpuTextureStore.Image storage) {
    return rgba8(logicalId, decoded, storage, null);
  }

  static ByteBuffer rgba8(int logicalId, BufferedImage decoded, CpuTextureStore.Image storage, byte[] abgr) {
    if (logicalId <= 0 || storage == null || storage.compressed())
      throw new IllegalArgumentException("Expected uncompressed CPU texture " + logicalId);
    int width = storage.width(), height = storage.height();
    if (decoded.getWidth() > width || decoded.getHeight() > height)
      throw new IllegalArgumentException("Decoded pixels exceed CPU texture storage");
    int bytes = Math.addExact(16, Math.multiplyExact(Math.multiplyExact(width, height), 4));
    ByteBuffer data = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
    data.putInt(0x31525854).putInt(logicalId).putInt(width).putInt(height);
    if (abgr != null && abgr.length == bytes - 16) {
      // Opposite byte orders reverse each ABGR word to RGBA in a single bulk copy.
      data.asIntBuffer().put(ByteBuffer.wrap(abgr).asIntBuffer());
      return data.rewind().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
    }
    int[] row = new int[decoded.getWidth()];
    for (int y = 0; y < decoded.getHeight(); y++) {
      decoded.getRGB(0, y, row.length, 1, row, 0, row.length);
      data.position(16 + y * width * 4);
      for (int argb : row)
        data.put((byte) (argb >>> 16)).put((byte) (argb >>> 8)).put((byte) argb).put((byte) (argb >>> 24));
    }
    return data.rewind().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
  }
}
