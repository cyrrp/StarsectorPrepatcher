import com.starsector.prepatcher.headless.core.DirectImages;
import com.starsector.prepatcher.headless.core.ImageDecodeQueue;
import com.starsector.prepatcher.headless.core.TextureCatalog;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

/** Ordered checksums and timing around the same RC10 image queue as the independent host. */
public final class ImagePrefetch {
  static final String TARGET = DirectImages.TARGET;
  static boolean installed;

  static byte[] apply(byte[] input) {
    var bytes = DirectImages.apply(input, ImagePrefetch.class.describeConstable().orElseThrow());
    System.out.println("[Probe] L direct image read with optional CPU prefetch");
    installed = true;
    return bytes;
  }

  static final int WORKERS = Integer.getInteger("imageWorkers", 0);
  private static final ThreadLocal<ImagePrefetch> local = new ThreadLocal<>();
  private boolean started;
  private int reads;
  private long flow, colors;

  static TextureCatalog catalog() throws IOException {
    String mode = System.getProperty("imageCatalog");
    if (mode == null) return null;
    var catalog = "write".equals(mode) ? TextureCatalog.record() : TextureCatalog.reuse(Path.of("../image-catalog.in"));
    catalog.onDecode(ImagePrefetch::sample);
    return catalog;
  }

  private static ImagePrefetch batch() {
    var batch = local.get();
    if (batch == null) local.set(batch = new ImagePrefetch());
    return batch;
  }

  public static void queue(String name) {
    if (WORKERS == 0 || name == null) return;
    batch();
    DirectImages.queue(name, WORKERS, CpuTexturePixels.PREPARE);
  }

  public static void start() {
    var batch = batch();
    if (batch.started) throw new IllegalStateException("Nested image load");
    batch.started = true;
    LoadTiming.mark("imagesBegin");
    try {
      DirectImages.start(WORKERS, CpuTexturePixels.PREPARE);
    } catch (RuntimeException | Error failure) {
      stop();
      throw failure;
    }
  }

  /** Ordered A/B checksums on the consumer, independent of speculative completion order. */
  public static BufferedImage issued(BufferedImage image, String name) {
    var batch = local.get();
    if (batch != null && batch.started) {
      DirectImages.issued(image, name);
      sample(image, name);
    }
    return image;
  }

  private static void sample(BufferedImage image, String name) {
    var batch = local.get();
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
  }

  public static void stop() {
    var stats = DirectImages.finish();
    var batch = local.get();
    if (batch == null) return;
    local.remove();
    if (stats == null) stats = new ImageDecodeQueue.Stats(0, 0, 0, 0);
    if (batch.started) LoadTiming.mark("imagesEnd");
    System.out.printf(
        "[Probe] images workers=%d reads=%d hits=%d ready=%d submitted=%d peakBytes=%d flow=%016x colors=%016x%n",
        "read".equals(System.getProperty("imageCatalog")) ? 0 : WORKERS, batch.reads, stats.hits(), stats.ready(),
        stats.submitted(), stats.peakBytes(), batch.flow, batch.colors);
  }
}
