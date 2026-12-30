import static java.awt.image.BufferedImage.*;

import com.starsector.prepatcher.headless.core.RasterStatistics;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Random;

/** Compare the library with raw per-pixel reads using only the JDK. */
final class RasterCheck {
  private static float[][] bins() {
    float[][] hist = new float[3][256];
    hist[0][37] = 3;
    return hist;
  }

  private static void check(BufferedImage image, boolean direct) {
    var raster = image.getRaster();
    Random random = new Random(73);
    int[] pixel = new int[raster.getNumBands()];
    float[][] expected = bins();
    float[] sums = new float[4];
    for (int y = image.getHeight() - 1; y >= 0; y--) {
      for (int x = 0; x < image.getWidth(); x++) {
        int alpha = pixel.length == 4 ? switch (x % 4) {
          case 0 -> 0;
          case 1 -> 1;
          case 2 -> 128;
          default -> 255;
        } : 255;
        if (pixel.length == 4) pixel[3] = alpha;
        int range = image.isAlphaPremultiplied() ? alpha + 1 : 256;
        for (int i = 0; i < 3; i++) pixel[i] = random.nextInt(range);
        raster.setPixel(x, y, pixel);
        raster.getPixel(x, y, pixel);
        if (pixel.length == 4 && pixel[3] == 0) continue;
        for (int i = 0; i < 3; i++) {
          sums[i] += pixel[i];
          expected[i][pixel[i]]++;
        }
        sums[3]++;
      }
    }
    var packed = RasterStatistics.packed(image);
    if ((packed != null) != direct) throw new AssertionError("Unexpected layout " + image);
    float[][] hist = bins();
    float[] rows = RasterStatistics.rows(image, hist[0], hist[1], hist[2]);
    if (!Arrays.equals(rows, sums) || !Arrays.deepEquals(hist, expected)) throw new AssertionError("Rows " + image);
    if (packed == null) return;
    hist = bins();
    float[] scan = packed.scan(hist[0], hist[1], hist[2]);
    if (!Arrays.equals(scan, sums) || !Arrays.deepEquals(hist, expected)) throw new AssertionError("Packed " + image);
  }

  private static void reject(BufferedImage image) {
    float[][] hist = bins();
    if (RasterStatistics.packed(image) != null || RasterStatistics.rows(image, hist[0], hist[1], hist[2]) != null
        || !Arrays.deepEquals(hist, bins()))
      throw new AssertionError("Fallback " + image);
  }

  public static void main(String[] args) {
    for (int type : new int[]{TYPE_INT_RGB, TYPE_INT_BGR, TYPE_INT_ARGB, TYPE_INT_ARGB_PRE})
      check(new BufferedImage(23, 16, type).getSubimage(2, 3, 17, 11), false);
    for (int type : new int[]{TYPE_3BYTE_BGR, TYPE_4BYTE_ABGR, TYPE_4BYTE_ABGR_PRE})
      check(new BufferedImage(23, 16, type).getSubimage(2, 3, 17, 11), true);
    check(new BufferedImage(1024, 257, TYPE_3BYTE_BGR), true); // Float sums exceed 2^24.
    reject(new BufferedImage(2, 2, TYPE_3BYTE_BGR) {});
    reject(new BufferedImage(2, 2, TYPE_BYTE_INDEXED));
    reject(new BufferedImage(2, 2, TYPE_USHORT_565_RGB));
    System.out.println("Raw raster sums, histograms, subimages and unsupported images OK");
  }
}
