package com.fs.starfarer.api;

import java.awt.image.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.*;
import javax.imageio.spi.*;
import javax.imageio.stream.*;

/** The first GraphicsLib pass suggests work. Only the original GL pixels can authorize its use. */
final class StarsectorPrepatcherLookahead {
  private static final int WINDOW = 20, MAX_PIXELS = 1_500_000, QUEUED_PIXELS = 4_500_000;
  private final Thread owner = Thread.currentThread();
  private final Map<String, Integer> positions = new HashMap<>();
  private final List<String> paths = new ArrayList<>();
  private final Deque<Job> jobs = new ArrayDeque<>();
  private boolean collecting = true, tried;
  private int next;
  private Codec codec;
  private ThreadPoolExecutor executor;

  record Result(byte[] rgba, BufferedImage image, Bytes png) {}
  private record Job(int index, int pixels, Future<Result> result) {}

  void hint(String path) {
    if (collecting && Thread.currentThread() == owner && path != null
        && positions.putIfAbsent(path, paths.size()) == null) paths.add(path);
  }

  void seal() {
    collecting = false;
  }

  int position(String source) {
    return Thread.currentThread() == owner && !collecting ? positions.getOrDefault(source, -1) : -1;
  }

  boolean needsWriter() {
    return !tried;
  }

  boolean sameWriter(ImageWriter writer, String format) {
    return codec != null && "png".equals(format) && codec.sameWriter(writer);
  }

  // The first successful synchronous encoding tells us which writer GraphicsLib actually chose.
  void open(ImageWriter writer, double[] weights, int position) {
    if (tried || Thread.currentThread() != owner || position < 0) return;
    tried = true;
    try {
      var writerSpi = writer.getOriginatingProvider();
      var desktop = ImageIO.class.getModule();
      if (writerSpi == null || writerSpi.getClass().getModule() != desktop
          || writer.getClass().getModule() != desktop) return;
      var readers = IIORegistry.getDefaultInstance().getServiceProviders(ImageReaderSpi.class, false);
      while (readers.hasNext()) {
        var reader = readers.next();
        if (reader.getClass().getModule() == desktop && Arrays.asList(reader.getFormatNames()).contains("png")) {
          codec = new Codec(reader, writerSpi, writer.getClass(), weights.clone());
          break;
        }
      }
      if (codec == null) return;
      int count = Math.min(6, Runtime.getRuntime().availableProcessors() / 2);
      if (count < 1) return;
      executor = new ThreadPoolExecutor(count, count, 5, TimeUnit.SECONDS, new ArrayBlockingQueue<>(WINDOW), task -> {
        var worker = new Thread(null, task, "SPP-Normals", 0, false);
        worker.setDaemon(true);
        worker.setContextClassLoader(ClassLoader.getPlatformClassLoader());
        return worker;
      });
      executor.allowCoreThreadTimeOut(true);
      advance(position);
    } catch (RuntimeException | LinkageError unavailable) {
      close();
    }
  }

  private void advance(int position) {
    while (!jobs.isEmpty() && jobs.peekFirst().index < position) jobs.removeFirst().result.cancel(false);
    var session = StarsectorPrepatcherDocuments.sources();
    if (session == null || owner.isInterrupted()) return;
    int pixels = 0;
    for (var job : jobs) pixels += job.pixels;
    next = Math.max(next, position + 1);
    // Each closure only retains the JDK codecs, kernel and one path. No catalog, list or game thread.
    var worker = codec;
    while (next < paths.size() && next <= position + WINDOW && jobs.size() < WINDOW) {
      int index = next++;
      String source = paths.get(index);
      try {
        if (!source.regionMatches(true, source.length() - 4, ".png", 0, 4)) continue;
        var input = session.snapshot(session.find(source));
        if (input == null || (long) input.width() * input.height() > MAX_PIXELS) continue;
        int w = input.width(), h = input.height(), n = w * h;
        if (pixels + n > QUEUED_PIXELS) {
          next--;
          break;
        }
        var file = StarsectorPrepatcherNormalCache.previewPath(source);
        if (file == null || file.getFileSystem() != FileSystems.getDefault()) continue;
        jobs.addLast(new Job(index, n, executor.submit(() -> worker.prepare(file, w, h))));
        pixels += n;
      } catch (Exception | LinkageError unavailable) {
        // The real request will load the sprite normally.
      }
    }
  }

  Result take(int position, ByteBuffer gl, int pitch, int rows, int width, int height, double[] kernel) {
    if (executor == null || Thread.currentThread() != owner || owner.isInterrupted()) return null;
    advance(position);
    if (jobs.isEmpty() || jobs.peekFirst().index != position) return null;
    var request = jobs.removeFirst().result;
    try {
      var result = request.get(2, TimeUnit.SECONDS);
      if (result != null && width == pitch && height == rows
          && width == result.image.getWidth() && height == result.image.getHeight()
          && Arrays.equals(kernel, codec.kernel) && gl.equals(ByteBuffer.wrap(result.rgba))) return result;
    } catch (InterruptedException stopped) {
      request.cancel(true);
      owner.interrupt();
    } catch (ExecutionException | TimeoutException | CancellationException unavailable) {
      request.cancel(true);
    }
    return null;
  }

  void close() {
    paths.clear();
    positions.clear();
    jobs.clear();
    if (executor == null) return;
    executor.shutdownNow();
    try {
      executor.awaitTermination(3, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
    executor = null;
  }

  static final class Bytes extends ByteArrayOutputStream {
    private int[] ends = new int[16];
    private int writes;

    Bytes(int width, int height) {
      super(Math.min(524288, Math.max(1024, 2 * width * height + 512)));
    }

    @Override public void write(byte[] raw, int off, int n) {
      if (n > 7_000_000 - count) throw new IllegalArgumentException();
      super.write(raw, off, n);
      if (writes == ends.length) ends = Arrays.copyOf(ends, 2 * writes);
      ends[writes++] = count;
    }

    @Override public void write(int value) { write(new byte[]{(byte) value}, 0, 1); }

    ByteBuffer view() {
      return ByteBuffer.wrap(buf, 0, count);
    }

    void publish(OutputStream stream) throws IOException {
      int start = 0;
      for (int i = 0; i < writes; i++) {
        stream.write(buf, start, ends[i] - start);
        stream.flush();
        start = ends[i];
      }
    }
  }

  private record Codec(ImageReaderSpi readerSpi, ImageWriterSpi writerSpi, Class<?> writerType, double[] kernel) {
    private static final ImageTypeSpecifier RGBA = ImageTypeSpecifier.createInterleaved(
        java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_sRGB),
        new int[]{0, 1, 2, 3}, DataBuffer.TYPE_BYTE, true, false);

    boolean sameWriter(ImageWriter writer) {
      return writer.getClass() == writerType && writer.getOriginatingProvider() == writerSpi;
    }

    private byte[] read(Path path, int width, int height) throws IOException {
      var stat = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (!stat.isRegularFile() || stat.size() > 8_000_000 || width > 4096 || height > 4096) return null;
      byte[] raw;
      try (var src = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
           var stream = new MemoryCacheImageInputStream(new BufferedInputStream(src))) {
        // Some sprites with PNG names are WebP. The engine is free to use its other readers.
        if (!readerSpi.canDecodeInput(stream)) return null;
        var reader = readerSpi.createReaderInstance();
        try {
          reader.setInput(stream, true, true);
          if (reader.getWidth(0) != width || reader.getHeight(0) != height
              || reader.getImageTypes(0).next().getBufferedImageType() != BufferedImage.TYPE_4BYTE_ABGR) return null;
          var param = reader.getDefaultReadParam();
          var image = RGBA.createBufferedImage(width, height);
          param.setDestination(image);
          if (reader.read(0, param) != image) return null;
          raw = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        } finally {
          reader.dispose();
        }
      }
      if (raw.length != 4 * width * height) return null;
      var row = new byte[4 * width];
      for (int i = 3; i < raw.length; i += 4) {
        if (raw[i] == 0) raw[i - 3] = raw[i - 2] = raw[i - 1] = 0;
      }
      for (int top = 0, bottom = raw.length - row.length; top < bottom; top += row.length, bottom -= row.length) {
        System.arraycopy(raw, top, row, 0, row.length);
        System.arraycopy(raw, bottom, raw, top, row.length);
        System.arraycopy(row, 0, raw, bottom, row.length);
      }
      return raw;
    }

    Result prepare(Path file, int w, int h) throws IOException {
      var raw = read(file, w, h);
      if (raw == null || Thread.currentThread().isInterrupted()) return null;
      var image = StarsectorPrepatcherNormalCache.image(w, h, w, h, ByteBuffer.wrap(raw), kernel,
          org.lwjgl.util.vector.Vector3f.class);
      if (image == null || Thread.currentThread().isInterrupted()) return null;
      var writer = writerSpi.createWriterInstance();
      var bytes = new Bytes(w, h);
      try (var stream = new MemoryCacheImageOutputStream(bytes)) {
        if (!sameWriter(writer)) return null;
        writer.setOutput(stream);
        writer.write(image);
      } finally {
        writer.dispose();
      }
      return new Result(raw, image, bytes);
    }
  }
}
