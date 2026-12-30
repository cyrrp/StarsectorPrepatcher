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

  public static void startFile() {
    RasterStatistics.Claim.startFile();
  }

  public static void discard() {
    RasterStatistics.Claim.discard();
  }

  static void offer(Prepared computed) {
    RasterStatistics.Claim.offer(computed);
  }

  /**
   * Return RGB sums and the sample count, or null to keep the loader's
   * per-pixel path for custom images, indexed palettes and unusual depths.
   */
  public static float[] rows(BufferedImage image, float[] hr, float[] hg, float[] hb) {
    Prepared prepared = PREPARE ? RasterStatistics.Claim.take(image) : null;
    if (MODE.equals("rows")) return RasterStatistics.rows(image, hr, hg, hb);
    boolean available = prepared != null;
    var layout = available ? null : RasterStatistics.packed(image);
    if (!available && layout == null) return RasterStatistics.rows(image, hr, hg, hb);
    var refR = VERIFY ? hr.clone() : null;
    var refG = VERIFY ? hg.clone() : null;
    var refB = VERIFY ? hb.clone() : null;
    float[] sums;
    if (available) {
      sums = prepared.copyTo(hr, hg, hb);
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
