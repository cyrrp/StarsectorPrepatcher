package com.starsector.prepatcher.headless.core;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BiConsumer;
import javax.imageio.ImageIO;
import javax.imageio.spi.IIORegistry;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.spi.ImageInputStreamSpi;

/**
 * Trusted local RC10 texture results, scoped to one DirectImages startup.
 * Select before defining TextureLoader. Record verified worker inputs and successfully decoded synchronous PNG/JPEG files.
 * Keys describe actual bytes, independent of path or mod order. Rebuild on decoder changes.
 */
public final class TextureCatalog implements AutoCloseable {
  private record Entry(int width, int height, int format, int white, int average, int bright, int median) {
    Color color(int bit, int value) {
      return (white & bit) == 0 ? new Color(value, true) : Color.white;
    }
  }

  private static volatile TextureCatalog current;
  private final Thread owner = Thread.currentThread();
  private final Map<ByteBuffer, Entry> entries = new HashMap<>();
  private final MessageDigest sha;
  private final byte[] profile;
  private final boolean reuse;
  private boolean started;
  private byte[] buffer;
  private int hits;
  private BiConsumer<BufferedImage, String> observer;

  public static TextureCatalog record() throws IOException {
    return new TextureCatalog(null);
  }

  public static TextureCatalog reuse(Path source) throws IOException {
    return new TextureCatalog(Objects.requireNonNull(source));
  }

  private TextureCatalog(Path source) throws IOException {
    try {
      sha = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    // Version includes both RC10's finalization and the worker's statistics algorithm.
    try (var header = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), sha))) {
      header.writeUTF("RC10 RGB 2");
      header.writeUTF(Runtime.version().toString());
      header.writeUTF(System.getProperty("java.vendor"));
      header.writeUTF(System.getProperty("os.arch"));
    }
    profile = sha.digest();
    reuse = source != null;
    if (reuse) {
      try (var in =
          new DataInputStream(new DigestInputStream(new BufferedInputStream(Files.newInputStream(source)), sha))) {
        if (!Arrays.equals(profile, in.readNBytes(32))) throw new IOException("Different texture catalog profile");
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
          var key = ByteBuffer.wrap(in.readNBytes(32));
          entries.put(key, new Entry(in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(),
              in.readInt()));
        }
        if (entries.size() != count || !Arrays.equals(sha.digest(), in.readNBytes(32)) || in.read() != -1)
          throw new IOException("Invalid texture catalog");
        sha.reset();
      }
    }
    CpuTextureLoader.selectCatalog();
    current = this;
  }

  /** Publish only after a successful load. Never replace another run's file. */
  public void save(Path target) throws IOException {
    if (current != this || Thread.currentThread() != owner || started || reuse || entries.isEmpty())
      throw new IllegalStateException("No completed texture recording");
    try (var out = new DataOutputStream(new DigestOutputStream(
        new BufferedOutputStream(Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)), sha))) {
      out.write(profile);
      out.writeInt(entries.size());
      for (var pair : entries.entrySet()) {
        out.write(pair.getKey().array());
        var e = pair.getValue();
        out.writeInt(e.width);
        out.writeInt(e.height);
        out.writeInt(e.format);
        out.writeInt(e.white);
        out.writeInt(e.average);
        out.writeInt(e.bright);
        out.writeInt(e.median);
      }
      out.write(sha.digest());
    } finally {
      sha.reset();
    }
  }

  public int size() {
    return entries.size();
  }
  public int hits() {
    return hits;
  }

  /** Read-only observer for actual decodes. A hit never supplies an image. */
  public void onDecode(BiConsumer<BufferedImage, String> observer) {
    this.observer = observer;
  }

  public void close() {
    if (owner != Thread.currentThread()) throw new IllegalStateException("Wrong texture catalog owner");
    if (current == this) current = null;
    entries.clear();
    buffer = null;
  }

  private static TextureCatalog local() {
    var c = current;
    return c != null && c.owner == Thread.currentThread() ? c : null;
  }

  static boolean selected() {
    return current != null;
  }

  static java.util.function.BooleanSupplier recordingCheck() {
    var c = local();
    return c != null && !c.reuse ? TextureCatalog::standard : null;
  }

  static boolean singleRead() {
    var c = local();
    return c != null && c.reuse;
  }

  static void batch(boolean start) {
    var c = local();
    if (c == null) return;
    if (start && c.started) throw new IllegalStateException("Nested catalog load");
    c.started = start;
    c.buffer = start ? new byte[ImageDecodeQueue.MAX_FILE + 1] : null;
  }

  // Check on use. The game's WebP provider can arrive late and cannot read PNG/JPEG.
  private static boolean standard() {
    boolean png = false, jpeg = false, input = false;
    var registry = IIORegistry.getDefaultInstance();
    var streams = registry.getServiceProviders(ImageInputStreamSpi.class, false);
    while (streams.hasNext()) {
      var stream = streams.next();
      if (stream.getClass().getModule() != ImageInputStreamSpi.class.getModule()) return false;
      input |= stream.getInputClass() == InputStream.class;
    }
    if (!input) return false;
    var providers = registry.getServiceProviders(ImageReaderSpi.class, false);
    while (providers.hasNext()) {
      var type = providers.next().getClass();
      if (type.getModule() == ImageReaderSpi.class.getModule()) {
        png |= type.getName().equals("com.sun.imageio.plugins.png.PNGImageReaderSpi");
        jpeg |= type.getName().equals("com.sun.imageio.plugins.jpeg.JPEGImageReaderSpi");
      } else if (!type.getName().equals("com.luciad.imageio.webp.WebPImageReaderSpi")
          || type.getClassLoader() != TextureCatalog.class.getClassLoader())
        return false;
    }
    return png && jpeg;
  }

  public static Request request() {
    var c = local();
    return c != null && c.started && c.buffer != null ? c.new Request() : null;
  }

  /** A local of TextureLoader's file method. Never attach a result to a path or a texture ID. */
  public final class Request extends ImageDecodeQueue.Recording {
    private ByteBuffer key;
    private Entry match;

    private Request() {}

    BufferedImage read(InputStream in, String name, ImageDecodeQueue queue) throws IOException {
      if (!reuse && queue != null) return queue.read(in, name, standard() ? this : null);
      return synchronous(in);
    }

    @Override
    void verified(byte[] data) {
      if (standard()) key = ByteBuffer.wrap(sha.digest(data));
    }

    @Override
    BufferedImage synchronous(InputStream in) throws IOException {
      // The stream provider is chosen after the VFS open and any queue refill.
      if (!standard()) return ImageIO.read(in);
      // Reentrant calls while reading use the ordinary synchronous path.
      var bytes = buffer;
      buffer = null;
      try {
        int n = in.readNBytes(bytes, 0, bytes.length);
        boolean eligible = n < bytes.length && standard();
        if (eligible && reuse) {
          sha.update(bytes, 0, n);
          match = entries.get(ByteBuffer.wrap(sha.digest()));
          if (match != null) {
            hits++;
            return null;
          }
        }
        var prefix = new ByteArrayInputStream(bytes, 0, n);
        var image = ImageIO.read(n < bytes.length ? prefix : new SequenceInputStream(prefix, in));
        // No speculation. Record the original ImageIO result only after a full read.
        if (eligible && !reuse && n >= 8 && image != null && RasterStatistics.packed(image) != null) {
          var header = ByteBuffer.wrap(bytes);
          if (header.getChar(0) == 0xffd8 || header.getLong(0) == 0x89504e470d0a1a0aL) {
            sha.update(bytes, 0, n);
            key = ByteBuffer.wrap(sha.digest());
          }
        }
        return image;
      } finally {
        if (started && current == TextureCatalog.this) buffer = bytes;
      }
    }

    void decoded(BufferedImage image, String name) {
      if (observer != null) observer.accept(image, name);
    }

    public boolean hit() {
      return match != null;
    }
    public int width() {
      return match.width;
    }
    public int height() {
      return match.height;
    }
    public int format() {
      return match.format;
    }
    public Color average() {
      return match.color(1, match.average);
    }
    public Color bright() {
      return match.color(2, match.bright);
    }
    public Color median() {
      return match.color(4, match.median);
    }

    public void complete(int w, int h, int format, Color a, Color b, Color c) {
      if (key == null) return;
      int white = (a == Color.white ? 1 : 0) | (b == Color.white ? 2 : 0) | (c == Color.white ? 4 : 0);
      entries.put(key, new Entry(w, h, format, white, a.getRGB(), b.getRGB(), c.getRGB()));
    }
  }

  public static int padded(int n) {
    return Math.max(2, Integer.highestOneBit(n - 1) << 1);
  }
}
