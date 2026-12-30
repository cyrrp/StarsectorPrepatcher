import com.starsector.prepatcher.headless.core.ImageDecodeQueue;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import javax.imageio.ImageIO;

/** Keep RC10 stream selection, one-shot filters and diagnostic counters on the loading thread. */
public final class ImagePrefetch {
  static final int WORKERS = Integer.getInteger("imageWorkers", 0);
  private static final ThreadLocal<ImagePrefetch> local = new ThreadLocal<>();
  private final ImageDecodeQueue queue = WORKERS == 0 ? null : new ImageDecodeQueue(WORKERS, ImagePrefetch::preview,
      CpuTexturePixels.PREPARE ? CpuTexturePixels::offer : null);
  private boolean started;
  private int reads;
  private long flow, colors;

  private static ImagePrefetch batch() {
    var batch = local.get();
    if (batch == null) local.set(batch = new ImagePrefetch());
    return batch;
  }

  public static void queue(String name) {
    if (WORKERS == 0 || name == null) return;
    batch().queue.enqueue(name);
  }

  public static void start() {
    var batch = batch();
    if (batch.started) throw new IllegalStateException("Nested image load");
    batch.started = true;
    LoadTiming.mark("imagesBegin");
    if (batch.queue == null) return;
    try {
      batch.queue.start();
    } catch (RuntimeException | Error failure) {
      stop();
      throw failure;
    }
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

  public static BufferedImage read(InputStream in, String name) throws IOException {
    var batch = local.get();
    return batch == null || !batch.started || batch.queue == null ? ImageIO.read(in) : batch.queue.read(in, name);
  }

  /** Ordered A/B checksums on the consumer, independent of speculative completion order. */
  public static BufferedImage issued(BufferedImage image, String name) {
    var batch = local.get();
    if (batch == null || !batch.started) return image;
    batch.reads++;
    if (batch.queue != null) batch.queue.issued();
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
    if (batch.queue != null) batch.queue.close();
    var stats = batch.queue == null ? new ImageDecodeQueue.Stats(0, 0, 0, 0) : batch.queue.stats();
    if (batch.started) LoadTiming.mark("imagesEnd");
    System.out.printf(
        "[Probe] images workers=%d reads=%d hits=%d ready=%d submitted=%d peakBytes=%d flow=%016x colors=%016x%n",
        WORKERS, batch.reads, stats.hits(), stats.ready(), stats.submitted(), stats.peakBytes(), batch.flow,
        batch.colors);
  }
}
