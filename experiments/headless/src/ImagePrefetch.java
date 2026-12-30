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
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** A short, single-use lookahead over the RC10 loading thread's texture names. */
public final class ImagePrefetch {
  static final int WORKERS = Integer.getInteger("imageWorkers", 0);
  static final int BUDGET = 64 << 20;
  static final int MAX_FILE = 2 << 20;
  private static final int MAX_NAMES = 262144;
  private static final int MAX_CHARS = 16 << 20;
  private static final ThreadLocal<ImagePrefetch> local = new ThreadLocal<>();

  private record Decoded(BufferedImage image, CpuTexturePixels.Prepared statistics) {
  }
  private record Job(Future<Decoded> result, byte[] source, int bytes, int created) {
  }
  private final LinkedHashSet<String> names = new LinkedHashSet<>();
  private final LinkedHashMap<String, Job> jobs = new LinkedHashMap<>();
  private final CopyOnWriteArrayList<Thread> workers = new CopyOnWriteArrayList<>();
  private ExecutorService pool;
  private byte[] scratch;
  private boolean started, issuing;
  private int chars, peak, reserved, submitted, reads, hits, ready;
  private long flow, colors;

  private static ImagePrefetch batch() {
    var batch = local.get();
    if (batch == null) local.set(batch = new ImagePrefetch());
    return batch;
  }

  public static void queue(String name) {
    if (WORKERS == 0 || name == null) return;
    var batch = batch();
    if (!batch.started && batch.names.size() < MAX_NAMES && name.length() <= MAX_CHARS - batch.chars
        && batch.names.add(name))
      batch.chars += name.length();
  }

  public static void start() {
    if (WORKERS < 0 || WORKERS > 3) throw new IllegalArgumentException("Expected 0..3 image workers");
    var batch = batch();
    if (batch.started) throw new IllegalStateException("Nested image load");
    batch.started = true;
    LoadTiming.mark("imagesBegin");
    if (WORKERS == 0) return;
    var factory = Thread.ofPlatform().daemon().name("image-decode-", 1).inheritInheritableThreadLocals(false).factory();
    batch.pool = Executors.newFixedThreadPool(WORKERS, task -> {
      Thread worker = factory.newThread(task);
      batch.workers.add(worker);
      return worker;
    });
    try {
      batch.issuing = true;
      batch.fill();
    } catch (RuntimeException | Error failure) {
      stop();
      throw failure;
    } finally {
      batch.issuing = false;
    }
  }

  // Restrict speculation to ordinary 8-bit PNGs. Bound input, decoded raster, scanlines,
  // and ImageIO's in-memory stream. Large and unusual files stay on the original path.
  static int reservation(byte[] data) {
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
      if (chunk == 0x49454e44)
        return 131072 + width * height * 8 + data.length * 3 + (CpuTexturePixels.PREPARE ? 4096 : 0);
      if (chunk == 0x49484452) return 0;
      png.position(png.position() + length + 4);
    }
    return 0;
  }

  private static Decoded decode(byte[] data) throws IOException {
    // ImageIO.read(ImageInputStream) closes the stream when a reader was selected.
    var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(data));
    var image = ImageIO.read(stream);
    if (image == null) stream.close();
    return new Decoded(image, CpuTexturePixels.prepare(image));
  }

  // Only the single-root overload leaves RC10's one-shot suffix and mod filters untouched.
  // This predicts bytes, never the provider. The real open still runs in L.String.
  private static InputStream preview(String name) throws IOException {
    var files = com.fs.util.C.Object();
    synchronized (files) {
      for (var root : files.Ô00000()) {
        var in = files.Ô00000(name, root);
        if (in != null) return in;
      }
    }
    return null;
  }

  private void fill() {
    int slots = 4 * WORKERS;
    // RC10 skips cached textures. Retire completed unclaimed entries so they cannot stall lookahead.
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
      // Only the owner touches the VFS. Never hand a file, game object or path to a worker.
      byte[] data;
      try (var in = preview(name)) {
        if (in == null) continue;
        data = in.readNBytes(MAX_FILE + 1);
      } catch (IOException | RuntimeException unavailable) {
        // Optional assets need not exist. A real request still goes through L.String.
        continue;
      }
      int bytes = reservation(data);
      if (bytes == 0 || bytes > BUDGET) continue;
      if (bytes > BUDGET - reserved) break;
      jobs.put(name, new Job(pool.submit(() -> decode(data)), data, bytes, reads));
      submitted++;
      reserved += bytes;
      peak = Math.max(peak, reserved);
    }
  }

  // L.String supplies a BufferedInputStream. Mark only one block at a time. On mismatch
  // replay the already verified prefix followed by the actual stream, without a second open.
  private InputStream changed(InputStream in, byte[] source) throws IOException {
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

  public static BufferedImage read(InputStream in, String name) throws IOException {
    var batch = local.get();
    // A provider can reenter L.String while the first stream is being read. A job may
    // serve one request only, and the byte comparison uses owner-local scratch space.
    if (batch == null || !batch.started || WORKERS == 0 || batch.issuing) return ImageIO.read(in);
    batch.issuing = true;
    try {
      return batch.issue(in, name);
    } finally {
      batch.issuing = false;
    }
  }

  private BufferedImage issue(InputStream in, String name) throws IOException {
    var job = jobs.get(name);
    if (job == null || job.source == null) {
      names.remove(name);
      fill();
      return ImageIO.read(in);
    }
    try (in) {
      var replacement = changed(in, job.source);
      if (replacement != null) return ImageIO.read(replacement);
      boolean done = job.result.isDone();
      var decoded = job.result.get();
      var image = decoded.image();
      if (image != null) {
        CpuTexturePixels.offer(decoded.statistics());
        hits++;
        if (done) ready++;
      }
      return image;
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
  }

  /** Ordered A/B checksums on the consumer, independent of speculative completion order. */
  public static BufferedImage issued(BufferedImage image, String name) {
    var batch = local.get();
    if (batch == null || !batch.started) return image;
    batch.reads++;
    batch.flow = batch.flow * 1000003 + name.hashCode();
    if (image != null) {
      int x = image.getWidth() - 1, y = image.getHeight() - 1;
      batch.flow = batch.flow * 1000003 + ((long) x << 32) + y;
      batch.colors = batch.colors * 1000003 + image.getRGB(0, 0);
      batch.colors = batch.colors * 1000003 + image.getRGB(x, 0);
      batch.colors = batch.colors * 1000003 + image.getRGB(0, y);
      batch.colors = batch.colors * 1000003 + image.getRGB(x, y);
      batch.colors = batch.colors * 1000003 + image.getRGB(x / 2, y / 2);
    }
    return image;
  }

  public static void stop() {
    if (CpuTexturePixels.PREPARE) CpuTexturePixels.discard();
    var batch = local.get();
    if (batch == null) return;
    local.remove();
    if (batch.pool != null) {
      batch.pool.shutdownNow();
      batch.pool.close();
      // ThreadPoolExecutor signals termination inside its last worker. Join the
      // actual threads as well, even if the loading thread was interrupted.
      boolean interrupted = false;
      for (Thread worker : batch.workers) {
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
    if (batch.started) LoadTiming.mark("imagesEnd");
    System.out.printf(
        "[Probe] images workers=%d reads=%d hits=%d ready=%d submitted=%d peakBytes=%d flow=%016x colors=%016x%n",
        WORKERS, batch.reads, batch.hits, batch.ready, batch.submitted, batch.peak, batch.flow, batch.colors);
  }
}
