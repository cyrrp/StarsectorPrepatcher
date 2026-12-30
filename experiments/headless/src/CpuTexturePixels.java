import com.starsector.prepatcher.headless.core.RasterStatistics;
import com.starsector.prepatcher.headless.core.RasterStatistics.Prepared;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;

/** RC10 statistics over decoded Raster channels. Never convert to sRGB or un-premultiply. */
public final class CpuTexturePixels {
  private CpuTexturePixels() {}

  private static final String MODE = System.getProperty("pixelScan", "rows");
  private static final boolean VERIFY = MODE.equals("verify");
  static final boolean PREPARE = MODE.equals("workers") || VERIFY;
  private static final LongAdder scans = new LongAdder(), pixels = new LongAdder(), checked = new LongAdder();
  private static final LongAdder reused = new LongAdder();
  private static volatile AssertionError failure;

  /** A single invocation of TextureLoader's unfiltered file path can claim the result. */
  private static final Prepared READING = new Prepared(null, null, null, null, null);
  private static final ThreadLocal<Prepared> pending = new ThreadLocal<>();

  public static void startFile() {
    pending.set(READING);
  }

  public static void discard() {
    pending.remove();
  }

  static void offer(Prepared computed) {
    if (computed != null && pending.get() == READING) pending.set(computed);
  }

  /**
   * Return RGB sums and the sample count, or null to keep the loader's
   * per-pixel path for custom images, indexed palettes and unusual depths.
   */
  public static float[] rows(BufferedImage image, float[] hr, float[] hg, float[] hb) {
    Prepared prepared = PREPARE ? pending.get() : null;
    if (prepared != null) discard();
    if (MODE.equals("rows")) return RasterStatistics.rows(image, hr, hg, hb);
    boolean available = prepared != null && prepared != READING && prepared.image() == image;
    var layout = available ? null : RasterStatistics.packed(image);
    if (!available && layout == null) return RasterStatistics.rows(image, hr, hg, hb);
    var refR = VERIFY ? hr.clone() : null;
    var refG = VERIFY ? hg.clone() : null;
    var refB = VERIFY ? hb.clone() : null;
    float[] sums;
    if (available) {
      // The RC10 method allocates all three empty arrays immediately before this site.
      System.arraycopy(prepared.red(), 0, hr, 0, 256);
      System.arraycopy(prepared.green(), 0, hg, 0, 256);
      System.arraycopy(prepared.blue(), 0, hb, 0, 256);
      sums = prepared.sums();
      reused.increment();
    } else {
      sums = layout.scan(hr, hg, hb);
    }
    scans.increment();
    pixels.add((long) image.getWidth() * image.getHeight());
    if (VERIFY) {
      var reference = RasterStatistics.rows(image, refR, refG, refB);
      if (!Arrays.equals(reference, sums) || !Arrays.equals(hr, refR) || !Arrays.equals(hg, refG)
          || !Arrays.equals(hb, refB)) {
        failure = new AssertionError("RGB statistics differ for " + image.getWidth() + "x" + image.getHeight());
        throw failure;
      }
      checked.increment();
    }
    return sums;
  }

  static void report() {
    if (failure != null) throw failure;
    if (MODE.equals("rows")) return;
    if (VERIFY && checked.sum() != scans.sum()) throw new AssertionError("Incomplete RGB verification");
    System.out.printf("[Probe] pixel scan mode=%s images=%d pixels=%d verified=%d reused=%d%n", MODE, scans.sum(),
        pixels.sum(), checked.sum(), reused.sum());
  }
}
