package com.starsector.prepatcher.agent;

import java.awt.image.BufferedImage;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import javax.imageio.ImageIO;

/** Derived normal maps. The renderer keeps only a reader for this run, never the startup queues. */
public final class Bc7Encoder {
  private static final String FR = "com.genir.renderer.overrides.loading.textures.NormalMaps";
  private static final int HEADER = 148;
  private static Path root;
  private static volatile Path folder;
  private static boolean warned;
  private static volatile boolean preparing;

  private Bc7Encoder() {}

  public static void configure(Path modRoot) {
    root = modRoot;
    folder = null;
    preparing = false;
  }

  public static boolean enabled() {
    return root != null;
  }

  private static synchronized void warn(Throwable error) {
    if (warned) return;
    warned = true;
    PrepatcherLog.warn("GraphicsLib BC7: using PNG where compression is unavailable: " + error);
  }

  private static MessageDigest sha() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException missing) {
      throw new AssertionError(missing);
    }
  }

  private static String key(byte[] digest) {
    return HexFormat.of().formatHex(digest);
  }

  private static int blocks(int w, int h) {
    return ((w + 3) / 4) * ((h + 3) / 4) * 16;
  }

  private static int size(int w, int h) {
    int length = HEADER;
    for (;; w = Math.max(1, w / 2), h = Math.max(1, h / 2)) {
      length += blocks(w, h);
      if (w == 1 && h == 1) return length;
    }
  }

  private static byte[] header(int w, int h) {
    var b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
    int levels = 32 - Integer.numberOfLeadingZeros(Math.max(w, h));
    b.putInt(0x20534444).putInt(124).putInt(0xa1007).putInt(h).putInt(w).putInt(blocks(w, h)).putInt(0).putInt(levels);
    b.position(76).putInt(32).putInt(4).putInt(0x30315844); // DX10
    b.putInt(108, levels > 1 ? 0x401008 : 0x1000);
    b.position(128).putInt(98).putInt(3).putInt(0).putInt(1).putInt(0); // BC7_UNORM, Texture2D
    return b.array();
  }

  // Reserved words contain a receipt and the three original ARGB colors from Fast Rendering.
  private static void seal(byte[] head, byte[] pngHash, byte[] dds) {
    var digest = sha();
    digest.update(pngHash);
    digest.update(dds, 64, 12);
    digest.update(dds, HEADER, dds.length - HEADER);
    System.arraycopy(digest.digest(), 0, head, 32, 32);
  }

  private static boolean supported(int w, int h) {
    return w > 0 && h > 0 && w <= 8192 && h <= 8192;
  }

  private static ByteBuffer pngHeader(byte[] bytes) {
    if (bytes.length < 26) return null;
    var b = ByteBuffer.wrap(bytes);
    return b.getLong(0) == 0x89504e470d0a1a0aL && b.getShort(24) == 0x0806
        && supported(b.getInt(16), b.getInt(20)) ? b : null;
  }

  // All callers pass the complete PNG in a zero-based heap buffer.
  public static boolean matches(Path file, ByteBuffer png, byte[] scratch) throws IOException {
    int pos = 0;
    try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      for (int n; (n = in.read(scratch)) > 0; pos += n)
        if (pos > png.limit() - n || !Arrays.equals(scratch, 0, n, png.array(), pos, pos + n)) return false;
    }
    return pos == png.limit();
  }

  static byte[] verified(Path file, byte[] pngHash, int w, int h) throws IOException {
    if (!supported(w, h) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      return null;
    int length = size(w, h);
    if (Files.size(file) != length) return null;
    var dds = new byte[length];
    try (var in = new DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
      in.readFully(dds);
      if (in.read() != -1) return null;
    }
    var expected = header(w, h);
    System.arraycopy(dds, 64, expected, 64, 12);
    seal(expected, pngHash, dds);
    return Arrays.equals(expected, 0, HEADER, dds, 0, HEADER) ? dds : null;
  }

  private static void publish(Path path, byte[] bytes) throws IOException {
    var temp = Files.createTempFile(path.getParent(), "bc7-", ".tmp");
    try {
      Files.write(temp, bytes);
      Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  // FR supplies the selected PNG before decoding. Never encode on a texture request.
  static byte[] read(byte[] png) {
    var dir = folder;
    var bytes = pngHeader(png);
    if (dir == null || bytes == null) return null;
    byte[] hash = sha().digest(png);
    String key = key(hash);
    var file = dir.resolve(key + ".dds");
    try {
      var result = verified(file, hash, bytes.getInt(16), bytes.getInt(20));
      if (result == null) {
        boolean invalid = Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
        if (invalid) warn(new IOException("Invalid normal map " + file.getFileName()));
        if (invalid || !preparing) publish(dir.resolve(key + ".next"), png);
      }
      return result;
    } catch (IOException | RuntimeException error) {
      warn(error);
      return null;
    }
  }

  // A verified direct call after the traversal may never recur on the next startup.
  public static void late(Path png, byte[] hash) {
    var dir = folder;
    if (dir == null || hash == null) return;
    try {
      String key = key(hash);
      if (Files.isRegularFile(dir.resolve(key + ".dds"), LinkOption.NOFOLLOW_LINKS)) return;
      var bytes = Files.readAllBytes(png);
      if (Arrays.equals(hash, sha().digest(bytes))) publish(dir.resolve(key + ".next"), bytes);
    } catch (IOException | RuntimeException error) {
      warn(error);
    }
  }

  public static Batch begin(Class<?> carrier, Path cache) {
    if (root == null) return null;
    try {
      var api = Class.forName(FR, false, carrier.getClassLoader());
      if (api.getClassLoader() != carrier.getClassLoader()) return null;
      return open(api, cache);
    } catch (ClassNotFoundException older) {
      return null;
    } catch (Exception | LinkageError failure) {
      warn(failure);
      return null;
    }
  }

  static Batch open(Class<?> api, Path cache) throws ReflectiveOperationException, IOException {
    var pixels = api.getMethod("pixels", BufferedImage.class, int[].class);
    var mipmaps = api.getMethod("mipmaps", ByteBuffer.class, int.class, int.class);
    var enable = api.getMethod("enable", Function.class, Path.class);
    if (pixels.getReturnType() != ByteBuffer.class || mipmaps.getReturnType() != ByteBuffer.class
        || enable.getReturnType() != boolean.class) throw new NoSuchMethodException(FR);
    if (!(boolean) enable.invoke(null, (Function<byte[], byte[]>) Bc7Encoder::read, cache)) return null;
    Path dir = cache.resolve("bc7");
    Files.createDirectories(dir);
    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return null;
    preparing = true;
    folder = dir;
    var batch = new Batch(pixels, mipmaps, dir);
    batch.resume();
    return batch;
  }

  static native void encode(ByteBuffer rgba, int width, int height, byte[] result, int offset);

  static byte[] compress(ByteBuffer rgba, int w, int h, byte[] pngHash, int[] colors) {
    byte[] dds = Arrays.copyOf(header(w, h), size(w, h));
    ByteBuffer.wrap(dds).order(ByteOrder.LITTLE_ENDIAN).position(64).asIntBuffer().put(colors);
    encode(rgba, w, h, dds, HEADER);
    seal(dds, pngHash, dds);
    return dds;
  }

  /** Only the caller of the GraphicsLib traversal submits GL work or waits for queue space. */
  public static final class Batch implements AutoCloseable {
    private final Path dir;
    private final Method pixels, mipmaps;
    private final Set<String> seen = new HashSet<>();
    private final ArrayDeque<Decode> decoding = new ArrayDeque<>();
    private final ArrayDeque<Future<Long>> writing = new ArrayDeque<>();
    private ExecutorService decoders, encoders;
    private int completed;
    private boolean failed;
    private long reserved;

    private record Decode(Future<Image> task, long cost) {}
    private record Image(Path file, byte[] hash, int w, int h, ByteBuffer base, int[] colors, Path pending) {}

    private Batch(Method pixels, Method mipmaps, Path dir) {
      this.dir = dir;
      this.pixels = pixels;
      this.mipmaps = mipmaps;
    }

    private void resume() {
      try (var pending = Files.newDirectoryStream(dir, "*.next")) {
        for (var png : pending) {
          String name = png.getFileName().toString();
          if (!name.matches("[0-9a-f]{64}\\.next") || !Files.isRegularFile(png, LinkOption.NOFOLLOW_LINKS)) continue;
          try {
            byte[] hash = HexFormat.of().parseHex(name, 0, 64);
            // Even the largest generated RGBA8 map fits in five bytes per pixel.
            if (Files.size(png) > 5L * 8192 * 8192) {
              Files.deleteIfExists(png);
              continue;
            }
            byte[] bytes = Files.readAllBytes(png);
            var head = pngHeader(bytes);
            if (head == null || !Arrays.equals(hash, sha().digest(bytes))) {
              Files.deleteIfExists(png);
              continue;
            }
            int w = head.getInt(16), h = head.getInt(20);
            if (verified(dir.resolve(key(hash) + ".dds"), hash, w, h) != null)
              Files.deleteIfExists(png);
            else submit(png, hash, w, h, true, ByteBuffer.wrap(bytes));
          } catch (IOException error) {
            warn(error);
          }
        }
        // Finish late jobs before GraphicsLib may request their textures during preloading.
        drain();
      } catch (Exception | LinkageError error) {
        fail(error);
      }
    }

    /** True if the map was already seen or on disk and no encoding work was needed. */
    public boolean offer(Path png, byte[] hash, int w, int h, ByteBuffer verified) {
      return submit(png, hash, w, h, false, verified);
    }

    private boolean submit(Path png, byte[] hash, int w, int h, boolean repair, ByteBuffer verified) {
      if (failed || !supported(w, h)) return false;
      String name = key(hash);
      if (!seen.add(name)) return true;
      try {
        Path file = dir.resolve(name + ".dds");
        if (!repair && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return true;
        // Snapshot before advance() can call back into the renderer. A repair owns its array.
        byte[] snapshot = verified == null ? null
            : repair ? verified.array() : Arrays.copyOf(verified.array(), verified.limit());
        if (decoders == null) {
          var library = root.resolve("lib/bc7").resolve(System.mapLibraryName("bc7"));
          System.load(library.toAbsolutePath().toString());
          int cpus = Runtime.getRuntime().availableProcessors();
          decoders = Executors.newFixedThreadPool(cpus > 4 ? 2 : 1);
          encoders = Executors.newFixedThreadPool(Math.max(1, Math.min(10, cpus - 2)));
        }
        long cost = 4096 + 12L * w * h;
        while (reserved > 0 && reserved + cost > 128L * 1024 * 1024) {
          if (writing.isEmpty()) advance();
          else collect();
        }
        reserved += cost;
        decoding.add(new Decode(decoders.submit(() -> {
          byte[] bytes = snapshot == null ? Files.readAllBytes(png) : snapshot;
          boolean valid = snapshot == null ? Arrays.equals(hash, sha().digest(bytes))
              : matches(png, ByteBuffer.wrap(bytes), new byte[Math.min(8192, bytes.length)]);
          if (!valid) throw new IOException("PNG changed " + png);
          BufferedImage image;
          try {
            image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() != w || image.getHeight() != h) throw new IOException("Bad PNG " + png);
          } catch (IOException | RuntimeException bad) {
            if (repair) Files.deleteIfExists(png);
            throw bad;
          }
          int[] colors = new int[3];
          var base = (ByteBuffer) pixels.invoke(null, image, colors);
          if (base == null) throw new IOException("Unsupported pixels " + png);
          return new Image(file, hash, w, h, base, colors, repair ? png : null);
        }), cost));
        if (decoding.size() == 7) advance();
      } catch (Exception | LinkageError error) {
        fail(error);
      }
      return false;
    }

    private void advance() throws Exception {
      var decode = decoding.remove();
      Image image;
      try {
        image = decode.task.get();
      } catch (ExecutionException unavailable) {
        reserved -= decode.cost;
        warn(unavailable.getCause());
        return;
      }
      var rgba = (ByteBuffer) mipmaps.invoke(null, image.base, image.w, image.h);
      if (rgba == null) throw new IOException("Cannot prepare mip chain " + image.file);
      writing.add(encoders.submit(() -> {
        publish(image.file, compress(rgba, image.w, image.h, image.hash, image.colors));
        if (image.pending != null) Files.deleteIfExists(image.pending);
        return decode.cost;
      }));
      if (writing.size() == 64) collect();
    }

    private void collect() throws Exception {
      reserved -= writing.remove().get();
      completed++;
      if (completed == 1 || completed % 5000 == 0) PrepatcherLog.info("GraphicsLib BC7 prepared " + completed);
    }

    private void fail(Throwable error) {
      failed = true;
      if (error instanceof InterruptedException) Thread.currentThread().interrupt();
      warn(error);
    }

    private void drain() throws Exception {
      while (!decoding.isEmpty()) advance();
      while (!writing.isEmpty()) collect();
    }

    public void finish() {
      try {
        if (!failed) drain();
      } catch (Exception | LinkageError error) {
        fail(error);
      } finally {
        close();
      }
      PrepatcherLog.info("GraphicsLib BC7 unique=" + seen.size() + " prepared=" + completed + " complete=" + !failed);
    }

    @Override public void close() {
      preparing = false;
      stop(decoders);
      stop(encoders);
    }

    private static void stop(ExecutorService pool) {
      if (pool == null) return;
      pool.shutdownNow();
      boolean interrupted = false;
      while (!pool.isTerminated()) {
        try {
          pool.awaitTermination(1, TimeUnit.DAYS);
        } catch (InterruptedException retry) {
          interrupted = true;
        }
      }
      if (interrupted) Thread.currentThread().interrupt();
    }
  }
}
