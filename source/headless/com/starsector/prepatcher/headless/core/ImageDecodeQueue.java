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
  private static final int MAX_FILE = 2 << 20;
  private static final int MAX_NAMES = 262144;
  private static final int MAX_CHARS = 16 << 20;
  private final int concurrency;
  private final Preview preview;
  private final Consumer<RasterStatistics.Prepared> offer;
  private final Thread owner = Thread.currentThread();

  private record Decoded(BufferedImage image, RasterStatistics.Prepared statistics) {
  }
  private record Job(Future<Decoded> result, byte[] source, int bytes, int created) {
  }
  private final LinkedHashSet<String> names = new LinkedHashSet<>();
  private final LinkedHashMap<String, Job> jobs = new LinkedHashMap<>();
  private final CopyOnWriteArrayList<Thread> workers = new CopyOnWriteArrayList<>();
  private ExecutorService pool;
  private byte[] scratch;
  private boolean issuing, closed;
  private int chars, peak, reserved, submitted, reads, hits, ready;

  /** Preview runs only on the owner. A non-null receiver enables worker-side RGB scans. */
  public ImageDecodeQueue(int concurrency, Preview preview, Consumer<RasterStatistics.Prepared> offer) {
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

  // Restrict speculation to ordinary 8-bit PNGs. Bound input, decoded raster, scanlines,
  // and ImageIO's in-memory stream. Large and unusual files stay on the original path.
  public static int reservation(byte[] data, boolean prepare) {
    if (data.length < 45 || data.length > MAX_FILE) return 0;
    var png = ByteBuffer.wrap(data);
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
      if (chunk == 0x49454e44) return 131072 + width * height * 8 + data.length * 3 + (prepare ? 4096 : 0);
      if (chunk == 0x49484452) return 0;
      png.position(png.position() + length + 4);
    }
    return 0;
  }

  private static Decoded decode(byte[] data, boolean prepare) throws IOException {
    // ImageIO.read(ImageInputStream) closes the stream when a reader was selected.
    var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(data));
    var image = ImageIO.read(stream);
    if (image == null) stream.close();
    return new Decoded(image, prepare ? RasterStatistics.prepare(image) : null);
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
    for (int i = 0; i < slots && jobs.size() < slots && !names.isEmpty(); i++) {
      String name = names.removeFirst();
      if (!name.endsWith(".png")) continue;
      byte[] data;
      try (var in = preview.open(name)) {
        if (in == null) continue;
        data = in.readNBytes(MAX_FILE + 1);
      } catch (IOException | RuntimeException unavailable) {
        // Optional assets need not exist. The caller still supplies the real stream.
        continue;
      }
      int bytes = reservation(data, prepare);
      if (bytes == 0 || bytes > BUDGET) continue;
      if (bytes > BUDGET - reserved) break;
      jobs.put(name, new Job(pool.submit(() -> decode(data, prepare)), data, bytes, reads));
      submitted++;
      reserved += bytes;
      peak = Math.max(peak, reserved);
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
    checkOwner();
    if (pool == null || issuing) return ImageIO.read(in);
    issuing = true;
    try {
      return issue(in, name);
    } finally {
      issuing = false;
    }
  }

  private BufferedImage issue(InputStream in, String name) throws IOException {
    var job = jobs.get(name);
    if (job == null || job.source == null) {
      names.remove(name);
      fill();
      return ImageIO.read(in);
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
      if (decoded.statistics() != null) offer.accept(decoded.statistics());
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
    names.clear();
    jobs.clear();
  }
}
