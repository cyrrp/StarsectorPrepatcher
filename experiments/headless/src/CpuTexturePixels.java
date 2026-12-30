import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.PixelInterleavedSampleModel;
import java.awt.image.Raster;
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
  record Prepared(BufferedImage image, float[] sums, float[] red, float[] green, float[] blue) {
  }
  private static final Prepared READING = new Prepared(null, null, null, null, null);
  private static final ThreadLocal<Prepared> pending = new ThreadLocal<>();

  public static void startFile() {
    pending.set(READING);
  }

  public static void discard() {
    pending.remove();
  }

  // Called on the image worker before publication. No mutable game handle or filter
  // runs here. Unsupported layouts use the normal path on the loading thread.
  static Prepared prepare(BufferedImage image) {
    if (!PREPARE || image == null || image.getClass() != BufferedImage.class) return null;
    int channels = switch (image.getType()) {
      case BufferedImage.TYPE_3BYTE_BGR -> 3;
      case BufferedImage.TYPE_4BYTE_ABGR, BufferedImage.TYPE_4BYTE_ABGR_PRE -> 4;
      default -> 0;
    };
    if (channels == 0) return null;
    var raster = image.getRaster();
    if (raster.getClass().getClassLoader() != null || raster.getNumBands() != channels) return null;
    var layout = interleaved(raster, channels);
    if (layout == null) return null;
    float[] hr = new float[256], hg = new float[256], hb = new float[256];
    var sums = layout.packed(hr, hg, hb);
    return new Prepared(image, sums, hr, hg, hb);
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
    if (image.getClass() != BufferedImage.class) return null;
    int channels = switch (image.getType()) {
      case BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_INT_BGR -> 3;
      case BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_INT_ARGB_PRE, BufferedImage.TYPE_4BYTE_ABGR,
          BufferedImage.TYPE_4BYTE_ABGR_PRE ->
        4;
      default -> 0;
    };
    if (channels == 0) return null;
    Raster raster = image.getRaster();
    if (raster.getClass().getClassLoader() != null || raster.getNumBands() != channels) return null;

    if (MODE.equals("rows")) return scan(raster, channels, hr, hg, hb);
    boolean available = prepared != null && prepared.image == image;
    var layout = available ? null : interleaved(raster, channels);
    if (!available && layout == null) return scan(raster, channels, hr, hg, hb);
    var refR = VERIFY ? hr.clone() : null;
    var refG = VERIFY ? hg.clone() : null;
    var refB = VERIFY ? hb.clone() : null;
    float[] sums;
    if (available) {
      // The RC10 method allocates all three empty arrays immediately before this site.
      System.arraycopy(prepared.red, 0, hr, 0, 256);
      System.arraycopy(prepared.green, 0, hg, 0, 256);
      System.arraycopy(prepared.blue, 0, hb, 0, 256);
      sums = prepared.sums;
      reused.increment();
    } else {
      sums = layout.packed(hr, hg, hb);
    }
    scans.increment();
    pixels.add((long) image.getWidth() * image.getHeight());
    if (VERIFY) {
      var reference = scan(raster, channels, refR, refG, refB);
      if (!Arrays.equals(reference, sums) || !Arrays.equals(hr, refR) || !Arrays.equals(hg, refG)
          || !Arrays.equals(hb, refB)) {
        failure = new AssertionError("RGB statistics differ for " + image.getWidth() + "x" + image.getHeight());
        throw failure;
      }
      checked.increment();
    }
    return sums;
  }

  private static Layout interleaved(Raster raster, int channels) {
    if (raster.getSampleModel().getClass() == PixelInterleavedSampleModel.class
        && raster.getDataBuffer() instanceof DataBufferByte data && data.getNumBanks() == 1) {
      var layout = (PixelInterleavedSampleModel) raster.getSampleModel();
      int width = raster.getWidth(), height = raster.getHeight(), stride = layout.getScanlineStride();
      long first =
          -(long) raster.getSampleModelTranslateY() * stride - (long) raster.getSampleModelTranslateX() * channels;
      long end = first + (long) (height - 1) * stride + (long) width * channels;
      if (layout.getPixelStride() == channels && stride >= (long) width * channels && first >= 0
          && end <= data.getSize() && end <= Integer.MAX_VALUE - channels
          && reversedBands(layout.getBandOffsets(), channels)) {
        return new Layout(data, (int) first, stride, width, height, channels);
      }
    }
    return null;
  }

  private static boolean reversedBands(int[] bands, int channels) {
    if (bands.length != channels) return false;
    for (int i = 0; i < channels; i++) if (bands[i] != channels - i - 1) return false;
    return true;
  }

  // getElem includes the bank offset. No backing array escapes and no row copy is needed.
  private record Layout(DataBufferByte data, int first, int stride, int width, int height, int channels) {
    float[] packed(float[] hr, float[] hg, float[] hb) {
      float r = 0, g = 0, b = 0, n = 0;
      for (int y = height - 1; y >= 0; y--) {
        int row = first + y * stride;
        int end = row + width * channels;
        for (int i = row + channels - 1; i < end; i += channels) {
          if (channels == 4 && data.getElem(i - 3) == 0) continue;
          int red = data.getElem(i), green = data.getElem(i - 1), blue = data.getElem(i - 2);
          r += red;
          g += green;
          b += blue;
          n++;
          hr[red]++;
          hg[green]++;
          hb[blue]++;
        }
      }
      return new float[]{r, g, b, n};
    }
  }

  static void report() {
    if (failure != null) throw failure;
    if (MODE.equals("rows")) return;
    if (VERIFY && checked.sum() != scans.sum()) throw new AssertionError("Incomplete RGB verification");
    System.out.printf("[Probe] pixel scan mode=%s images=%d pixels=%d verified=%d reused=%d%n", MODE, scans.sum(),
        pixels.sum(), checked.sum(), reused.sum());
  }

  private static float[] scan(Raster raster, int channels, float[] hr, float[] hg, float[] hb) {
    // Float accumulation order matters for large images. Alpha is a mask,
    // not a weight. The decoder owns the image throughout this scan.
    float r = 0, g = 0, b = 0, n = 0;
    int width = raster.getWidth();
    int[] row = new int[width * channels];
    for (int y = raster.getHeight() - 1; y >= 0; y--) {
      raster.getPixels(0, y, width, 1, row);
      for (int i = 0; i < row.length; i += channels) {
        if (channels == 4 && row[i + 3] == 0) continue;
        int red = row[i], green = row[i + 1], blue = row[i + 2];
        r += red;
        g += green;
        b += blue;
        n++;
        hr[red]++;
        hg[green]++;
        hb[blue]++;
      }
    }
    return new float[]{r, g, b, n};
  }
}
