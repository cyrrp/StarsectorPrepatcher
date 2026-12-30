package com.starsector.prepatcher.headless.core;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.PixelInterleavedSampleModel;
import java.awt.image.Raster;

/**
 * Raw RGB statistics for decoded rasters. Both paths increment three caller-owned 256-bin histograms
 * and return red, green and blue sums followed by the number of samples. Zero alpha skips a pixel.
 * Keep stored values even for premultiplied images. Float rounding depends on the bottom-up row order.
 */
public final class RasterStatistics {
  private final DataBufferByte data;
  private final int first, stride, width, height, channels;

  private RasterStatistics(DataBufferByte data, int first, int stride, int width, int height, int channels) {
    this.data = data;
    this.first = first;
    this.stride = stride;
    this.width = width;
    this.height = height;
    this.channels = channels;
  }

  /** A scan of this exact image before any filtering. The consumer owns the arrays. */
  public record Prepared(BufferedImage image, float[] sums, float[] red, float[] green, float[] blue) {
    // RC10 allocates all three empty arrays immediately before this site.
    public float[] copyTo(float[] hr, float[] hg, float[] hb) {
      System.arraycopy(red, 0, hr, 0, 256);
      System.arraycopy(green, 0, hg, 0, 256);
      System.arraycopy(blue, 0, hb, 0, 256);
      return sums;
    }
  }

  /** A single invocation of TextureLoader's unfiltered file path can claim the result. */
  public static final class Claim {
    private Claim() {}

    private static final Prepared READING = new Prepared(null, null, null, null, null);
    private static final ThreadLocal<Prepared> pending = new ThreadLocal<>();

    public static void startFile() {
      pending.set(READING);
    }

    public static void discard() {
      pending.remove();
    }

    public static void offer(Prepared computed) {
      if (computed != null && pending.get() == READING) pending.set(computed);
    }

    public static Prepared take(BufferedImage image) {
      var prepared = pending.get();
      if (prepared != null) discard();
      return prepared != null && prepared != READING && prepared.image() == image ? prepared : null;
    }

    public static float[] rows(BufferedImage image, float[] hr, float[] hg, float[] hb) {
      var prepared = take(image);
      if (prepared != null) return prepared.copyTo(hr, hg, hb);
      var layout = packed(image);
      return layout != null ? layout.scan(hr, hg, hb) : RasterStatistics.rows(image, hr, hg, hb);
    }
  }

  public static Prepared prepare(BufferedImage image) {
    if (image == null) return null;
    var layout = packed(image);
    if (layout == null) return null;
    float[] hr = new float[256], hg = new float[256], hb = new float[256];
    var sums = layout.scan(hr, hg, hb);
    return new Prepared(image, sums, hr, hg, hb);
  }

  private static int channels(BufferedImage image, boolean bytesOnly) {
    if (image.getClass() != BufferedImage.class) return 0;
    int channels = switch (image.getType()) {
      case BufferedImage.TYPE_3BYTE_BGR -> 3;
      case BufferedImage.TYPE_4BYTE_ABGR, BufferedImage.TYPE_4BYTE_ABGR_PRE -> 4;
      case BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_INT_BGR -> bytesOnly ? 0 : 3;
      case BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_INT_ARGB_PRE -> bytesOnly ? 0 : 4;
      default -> 0;
    };
    if (channels == 0) return 0;
    Raster raster = image.getRaster();
    if (raster.getClass().getClassLoader() != null || raster.getNumBands() != channels) return 0;
    return channels;
  }

  /** A direct view for BGR and ABGR byte rasters, or null if a row scan is required. */
  public static RasterStatistics packed(BufferedImage image) {
    int channels = channels(image, true);
    if (channels == 0) return null;
    var raster = image.getRaster();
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
        return new RasterStatistics(data, (int) first, stride, width, height, channels);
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
  public float[] scan(float[] hr, float[] hg, float[] hb) {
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

  /** Return null without touching the histograms for unsupported or custom layouts. */
  public static float[] rows(BufferedImage image, float[] hr, float[] hg, float[] hb) {
    int channels = channels(image, false);
    if (channels == 0) return null;
    var raster = image.getRaster();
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
