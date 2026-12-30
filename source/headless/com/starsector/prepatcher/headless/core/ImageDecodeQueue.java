package com.starsector.prepatcher.headless.core;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * One owner queues names, starts the batch and supplies the actual streams in request order.
 * Only private byte arrays go to the decoding threads. A matching image is issued at most once.
 */
public final class ImageDecodeQueue implements AutoCloseable {
  @FunctionalInterface
  public interface Preview {
    InputStream open(String name) throws IOException;
  }

  public record Stats(int hits, int ready, int submitted, int peakBytes) {
  }

  public static final int BUDGET = 64 << 20;
  static final int MAX_FILE = 2 << 20;
  private static final int MAX_NAMES = 262144;
  private static final int MAX_CHARS = 16 << 20;
  private final int concurrency;
  private final Preview preview;
  private final BooleanSupplier checkDecoder;
  private final Consumer<RasterStatistics.Prepared> offer;
  private final Thread owner = Thread.currentThread();

  private record Decoded(BufferedImage image, RasterStatistics.Prepared statistics, boolean verified) {
  }
  private record Job(Future<Decoded> result, byte[] source, int bytes, int created) {
  }
  // At most one deferred preview. If even the compressed bytes do not fit, retry the
  // name once there is room. Each retry still opens only the private preview stream.
  private record Pending(String name, byte[] data, int bytes) {
  }
  private Pending pending;
  private final LinkedHashSet<String> names = new LinkedHashSet<>();
  private final LinkedHashMap<String, Job> jobs = new LinkedHashMap<>();
  private final CopyOnWriteArrayList<Thread> workers = new CopyOnWriteArrayList<>();
  private ExecutorService pool;
  private byte[] scratch, previewBytes;
  private boolean issuing, closed;
  private int chars, peak, reserved, submitted, reads, hits, ready;

  /** Preview runs only on the owner. A non-null receiver enables worker-side RGB scans. */
  public ImageDecodeQueue(int concurrency, Preview preview, Consumer<RasterStatistics.Prepared> offer) {
    this(concurrency, preview, offer, null);
  }

  ImageDecodeQueue(int concurrency, Preview preview, Consumer<RasterStatistics.Prepared> offer,
      BooleanSupplier checkDecoder) {
    this.checkDecoder = checkDecoder;
    if (concurrency < 1 || concurrency > 3) throw new IllegalArgumentException("Expected 1..3 image workers");
    this.concurrency = concurrency;
    this.preview = java.util.Objects.requireNonNull(preview);
    this.offer = offer;
  }

  private void checkOwner() {
    if (Thread.currentThread() != owner || closed) throw new IllegalStateException("Inactive image queue");
  }

  public void enqueue(String name) {
    checkOwner();
    if (pool == null && name != null && names.size() < MAX_NAMES && name.length() <= MAX_CHARS - chars
        && names.add(name))
      chars += name.length();
  }

  public void start() {
    checkOwner();
    if (pool != null) throw new IllegalStateException("Nested image load");
    var factory = Thread.ofPlatform().daemon().name("image-decode-", 1).inheritInheritableThreadLocals(false).factory();
    pool = Executors.newFixedThreadPool(concurrency, task -> {
      Thread worker = factory.newThread(task);
      workers.add(worker);
      return worker;
    });
    try {
      issuing = true;
      fill();
    } catch (RuntimeException | Error failure) {
      close();
      throw failure;
    } finally {
      issuing = false;
    }
  }

  // Bound speculation to ordinary 8-bit images. Account for input, decoded raster, scanlines,
  // and ImageIO's in-memory stream. Large and unusual files stay on the original path.
  public static int reservation(byte[] data, boolean prepare) {
    return reservation(data, data.length, prepare);
  }

  private static int reservation(byte[] data, int size, boolean prepare) {
    if (size < 45 || size > MAX_FILE) return 0;
    var png = ByteBuffer.wrap(data, 0, size);
    if (png.getChar(0) == 0xffd8) return jpeg(png, prepare);
    if (png.getLong() != 0x89504e470d0a1a0aL || png.getInt() != 13 || png.getInt() != 0x49484452) return 0;
    int width = png.getInt(), height = png.getInt();
    if (width <= 0 || height <= 0 || width > 4096 || height > 4096 || png.get() != 8) return 0;
    int type = png.get();
    if (type != 2 && type != 6 || png.get() != 0 || png.get() != 0 || png.get() != 0) return 0;
    // ImageIO.read requests ignoreMetadata. For these two non-indexed types the JDK 28
    // PNG reader skips profiles and text (including compressed chunks), retaining tRNS.
    png.position(33);
    while (png.remaining() >= 12) {
      int length = png.getInt(), chunk = png.getInt();
      if (length < 0 || length > png.remaining() - 4) return 0;
      if (chunk == 0x49454e44) return 131072 + width * height * 8 + size * 3 + (prepare ? 4096 : 0);
      if (chunk == 0x49484452) return 0;
      png.position(png.position() + length + 4);
    }
    return 0;
  }

  // Inspect segment lengths through the first scan only. Accept one baseline, 8-bit,
  // three-component interleaved frame. Progressive, ICC (APP2) and unknown markers
  // use the ordinary synchronous path. ImageIO still owns the entire decode.
  private static int jpeg(ByteBuffer file, boolean prepare) {
    int pixels = 0;
    for (int at = 2; at <= file.limit() - 4;) {
      int marker = file.getChar(at), size = file.getChar(at + 2);
      if (size < 2 || size > file.limit() - at - 2) return 0;
      switch (marker) {
        case 0xffc0 -> {
          if (pixels != 0 || size != 17 || file.get(at + 4) != 8 || file.get(at + 9) != 3) return 0;
          int h = file.getChar(at + 5), w = file.getChar(at + 7);
          if (w == 0 || h == 0 || w > 4096 || h > 4096) return 0;
          pixels = w * h;
        }
        case 0xffda -> {
          if (pixels == 0 || size != 12 || file.get(at + 4) != 3) return 0;
          // Two BGR rasters plus row buffers and the encoded input with its stream cache.
          return (512 << 10) + pixels * 6 + file.limit() * 3 + (prepare ? 4096 : 0);
        }
        case 0xffdb, 0xffc4, 0xffdd, 0xffe0, 0xffe1, 0xffec, 0xffed, 0xffee, 0xfffe -> {
        }
        default -> {
          return 0;
        }
      }
      at += 2 + size;
    }
    return 0;
  }

  private Decoded decode(byte[] data, boolean prepare) throws IOException {
    // ImageIO.read(ImageInputStream) closes the stream when a reader was selected.
    var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(data));
    boolean verified = checkDecoder != null && checkDecoder.getAsBoolean();
    var image = ImageIO.read(stream);
    if (image == null) stream.close();
    return new Decoded(image, prepare ? RasterStatistics.prepare(image) : null, verified);
  }

  private void submit(String name, byte[] data, int bytes) {
    boolean prepare = offer != null;
    jobs.put(name, new Job(pool.submit(() -> decode(data, prepare)), data, bytes, reads));
    submitted++;
    reserved += bytes;
    peak = Math.max(peak, reserved);
  }

  private void fill() {
    int slots = 4 * concurrency;
    boolean prepare = offer != null;
    // Cached files may skip the queue. Retire old completed entries to keep looking ahead.
    var it = jobs.values().iterator();
    while (it.hasNext()) {
      var job = it.next();
      if (reads - job.created < slots * 2) break;
      if (job.result.isDone()) {
        reserved -= job.bytes;
        it.remove();
      }
    }
    if (pending != null) {
      if (pending.bytes > BUDGET - reserved) return;
      if (pending.data == null) names.addFirst(pending.name);
      else submit(pending.name, pending.data, pending.bytes);
      pending = null;
    }
    for (int i = 0; i < slots && jobs.size() < slots && !names.isEmpty(); i++) {
      String name = names.removeFirst();
      if (!name.endsWith(".png") && !name.endsWith(".jpg") && !name.endsWith(".jpeg")) continue;
      int size;
      try (var in = preview.open(name)) {
        if (in == null) continue;
        // Only the owner sees this buffer. Read one past the limit, without trusting available().
        if (previewBytes == null) previewBytes = new byte[MAX_FILE + 1];
        size = in.readNBytes(previewBytes, 0, previewBytes.length);
      } catch (IOException | RuntimeException unavailable) {
        // Optional assets need not exist. The caller still supplies the real stream.
        continue;
      }
      int bytes = reservation(previewBytes, size, prepare);
      if (bytes == 0 || bytes > BUDGET) continue;
      if (bytes > BUDGET - reserved) {
        boolean retain = size <= BUDGET - reserved;
        pending = new Pending(name, retain ? Arrays.copyOf(previewBytes, size) : null, bytes);
        if (retain) peak = Math.max(peak, reserved + size);
        break;
      }
      submit(name, Arrays.copyOf(previewBytes, size), bytes);
    }
  }

  // Mark one block at a time. On mismatch replay the verified prefix and the rest
  // of the actual stream. A stream without marks is decoded directly.
  private InputStream changed(InputStream in, byte[] source) throws IOException {
    if (!in.markSupported()) return in;
    if (scratch == null) scratch = new byte[8192];
    int offset = 0;
    while (true) {
      in.mark(scratch.length);
      int n = in.read(scratch);
      if (n < 0 && offset == source.length) return null;
      if (n <= 0 || n > source.length - offset || !Arrays.equals(source, offset, offset + n, scratch, 0, n)) {
        in.reset();
        return new SequenceInputStream(new ByteArrayInputStream(source, 0, offset), in);
      }
      offset += n;
    }
  }

  /**
   * Compare the full input, including EOF. Nested reads decode their own mutable images.
   * The caller still closes its stream. A match can close it early.
   */
  public BufferedImage read(InputStream in, String name) throws IOException {
    return read(in, name, null);
  }

  // For a file request only. An absent preview is decoded synchronously after refill.
  static abstract class Recording {
    abstract void verified(byte[] data);
    abstract BufferedImage synchronous(InputStream in) throws IOException;
  }

  BufferedImage read(InputStream in, String name, Recording recording) throws IOException {
    checkOwner();
    if (pool == null || issuing) return ImageIO.read(in);
    issuing = true;
    try {
      return issue(in, name, recording);
    } finally {
      issuing = false;
    }
  }

  private BufferedImage issue(InputStream in, String name, Recording recording) throws IOException {
    var job = jobs.get(name);
    if (job == null || job.source == null) {
      if (pending != null && pending.name.equals(name)) pending = null;
      names.remove(name);
      fill();
      return recording == null ? ImageIO.read(in) : recording.synchronous(in);
    }
    boolean done;
    Decoded decoded;
    try (in) {
      var replacement = changed(in, job.source);
      if (replacement != null) return ImageIO.read(replacement);
      done = job.result.isDone();
      decoded = job.result.get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("Interrupted decoding " + name);
    } catch (ExecutionException failed) {
      if (failed.getCause() instanceof Error error) throw error;
      if (failed.getCause() instanceof IOException error) throw error;
      if (failed.getCause() instanceof RuntimeException error) throw error;
      throw new IOException("Cannot decode " + name, failed.getCause());
    } finally {
      if (job.result.isDone()) {
        jobs.remove(name);
        reserved -= job.bytes;
        fill();
      } else {
        // A stale task can still be decoding. Keep its reservation but never issue it later.
        jobs.put(name, new Job(job.result, null, job.bytes, job.created));
      }
    }
    // A failed real close or refill must not publish the image to the receiver.
    checkOwner();
    var image = decoded.image();
    if (image != null) {
      if (decoded.statistics() != null) {
        offer.accept(decoded.statistics());
        if (recording != null && decoded.verified()) recording.verified(job.source);
      }
      hits++;
      if (done) ready++;
    }
    return image;
  }

  /** Age unclaimed entries by completed requests, not by attempted reads. */
  public void issued() {
    checkOwner();
    reads++;
  }

  public Stats stats() {
    return new Stats(hits, ready, submitted, peak);
  }

  @Override
  public void close() {
    if (closed) return;
    checkOwner();
    closed = true;
    scratch = previewBytes = null;
    if (pool != null) {
      pool.shutdownNow();
      for (var job : jobs.values()) job.result.cancel(false);
      pool.close();
      // ThreadPoolExecutor signals termination inside its last worker. Join the
      // actual threads as well, even if the loading thread was interrupted.
      boolean interrupted = false;
      for (Thread worker : workers) {
        while (worker.isAlive()) {
          try {
            worker.join();
          } catch (InterruptedException retry) {
            interrupted = true;
          }
        }
      }
      if (interrupted) Thread.currentThread().interrupt();
    }
    pending = null;
    names.clear();
    jobs.clear();
  }
}
