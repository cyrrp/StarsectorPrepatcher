package com.starsector.prepatcher.headless.core;

import static org.lwjgl.opengl.GL11.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

/** File-backed UI images, kept separate from the top-down world atlas. */
public final class PanelFiles {
  @FunctionalInterface
  public interface Transfer {
    void send(int id, int width, int height, int pitch, int rows, int min, int mag, int wrapS, int wrapT,
        ByteBuffer rgba) throws IOException;
  }

  @FunctionalInterface
  public interface Frame {
    void publish(Transfer target) throws IOException;
  }

  record Pixels(int width, int height, ByteBuffer rgba) {}
  private static final PanelOp[] OPS = PanelOp.values();
  // Only the sender uses this map. File textures and the counter font survive scene changes.
  private final HashMap<Integer, ShipMaterials.Source> sent = new HashMap<>();

  /** Capture the sources from the exact panel being queued. A later pass may already use other IDs. */
  public Frame capture(ByteBuffer commands) {
    var files = new ArrayList<ShipMaterials.Source>();
    var table = commands.slice().order(ByteOrder.LITTLE_ENDIAN);
    table.position(table.getInt());
    while (table.hasRemaining()) {
      int id = table.getInt(), file = table.getInt();
      if (file < 0) {
        file = ~file;
        for (int n = table.getInt(); n > 0; --n) {
          var op = OPS[Byte.toUnsignedInt(table.get())];
          table.position(table.position() + (op.elements == 4 ? 20 : 8));
        }
      }
      if (file == 0) {
        int w = table.getInt(), h = table.getInt();
        if (w > 0) table.position(table.position() + 4 * w * Math.abs(h));
      } else {
        files.add(Objects.requireNonNull(ShipMaterials.resource(id)));
      }
    }
    return target -> publish(files, target);
  }

  private void publish(List<ShipMaterials.Source> files, Transfer target) throws IOException {
    for (var source : files) {
      int id = source.id();
      if (sent.get(id) == source) continue;
      var image = pixels(source);
      int min = source.mipmaps() ? GL_LINEAR_MIPMAP_LINEAR : GL_LINEAR;
      target.send(id, image.width(), image.height(), source.storage().width(), source.storage().height(),
          min, GL_LINEAR, GL_REPEAT, GL_REPEAT, image.rgba().duplicate());
      sent.put(id, source);
    }
  }

  static Pixels pixels(ShipMaterials.Source source) throws IOException {
    return source.pixels() != null ? source.pixels() : pixels(ShipMaterials.decode(source), source.storage());
  }

  // RC10's TextureLoader copies raw raster bands from the bottom. It leaves transparent
  // texels black. GL_RGB uploads, including their unused padding, read back with alpha one.
  static Pixels pixels(BufferedImage image, CpuTextureStore.Image storage) {
    int width = storage.width(), height = storage.height();
    var raster = image.getRaster();
    int bands = raster.getNumBands(), w = image.getWidth(), h = image.getHeight();
    if (w > width || h > height || width > 16384 || height > 16384)
      throw new IllegalArgumentException("Invalid panel texture dimensions");
    boolean alpha = image.getColorModel().hasAlpha();
    byte[] data = new byte[width * height * 4];
    if (!alpha) for (int i = 3; i < data.length; i += 4) data[i] = (byte) 255;
    int[] row = new int[w * bands];
    for (int y = 0; y < h; ++y) {
      raster.getPixels(0, h - 1 - y, w, 1, row);
      for (int x = 0, i = 0, p = y * width * 4; x < w; ++x, i += bands, p += 4) {
        if (alpha) {
          if (bands < 4 || row[i + 3] == 0) continue;
          data[p + 3] = (byte) row[i + 3];
        }
        data[p] = (byte) row[i];
        if (bands > 1) data[p + 1] = (byte) row[i + 1];
        if (bands > 2) data[p + 2] = (byte) row[i + 2];
      }
    }
    return new Pixels(w, h, ByteBuffer.wrap(data).asReadOnlyBuffer());
  }
}
