import com.starsector.prepatcher.headless.core.ImageDecodeQueue;
import com.starsector.prepatcher.headless.core.RasterStatistics;
import com.starsector.prepatcher.headless.core.RasterStatistics.Prepared;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** JDK only. Equal pixels alone cannot establish that the real resource matched the preview. */
final class DecodeCheck {
  private static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  private static void jpeg() throws Exception {
    var image = new BufferedImage(171, 83, BufferedImage.TYPE_3BYTE_BGR);
    for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++)
      image.setRGB(x, y, x * 31263 + y * 157);
    var out = new ByteArrayOutputStream();
    check(ImageIO.write(image, "jpg", out));
    byte[] data = out.toByteArray();
    check(ImageDecodeQueue.reservation(data, true) > 0);
    // Missing/truncated segments, ICC, progressive and non-interleaved scans stay synchronous.
    for (int n = 0; n < 128; n++) check(ImageDecodeQueue.reservation(Arrays.copyOf(data, n), false) == 0);
    int frame = 2;
    while ((data[frame + 1] & 255) != 0xc0)
      frame += 2 + (data[frame + 2] & 255) * 256 + (data[frame + 3] & 255);
    int scan = frame;
    while ((data[scan + 1] & 255) != 0xda)
      scan += 2 + (data[scan + 2] & 255) * 256 + (data[scan + 3] & 255);
    for (int[] change : new int[][]{{3, 0xe2}, {5, 1}, {frame + 1, 0xc2}, {frame + 5, 64}, {scan + 4, 1}}) {
      byte[] other = data.clone();
      other[change[0]] = (byte) change[1];
      check(ImageDecodeQueue.reservation(other, true) == 0);
    }
    var expected = ImageIO.read(new ByteArrayInputStream(data));
    var offered = new ArrayList<Prepared>();
    try (var queue = new ImageDecodeQueue(2, name -> new ByteArrayInputStream(data), offered::add)) {
      queue.enqueue("a.jpg");
      queue.enqueue("b.jpeg");
      queue.start();
      var actual = queue.read(new ByteArrayInputStream(data), "a.jpg");
      check(Arrays.equals(expected.getRGB(0, 0, 171, 83, null, 0, 171), actual.getRGB(0, 0, 171, 83, null, 0, 171)));
      float[] r = new float[256], g = new float[256], b = new float[256];
      var prepared = offered.getFirst();
      check(prepared.image() == actual && Arrays.equals(prepared.sums(), RasterStatistics.rows(expected, r, g, b)));
      check(Arrays.equals(prepared.red(), r) && Arrays.equals(prepared.green(), g) && Arrays.equals(prepared.blue(), b));
      queue.issued();
      queue.read(new ByteArrayInputStream(Arrays.copyOf(data, data.length + 1)), "b.jpeg");
      check(queue.stats().submitted() == 2 && queue.stats().hits() == 1 && offered.size() == 1);
    }
  }

  private static void preview(byte[] png) throws Exception {
    byte[] full = Arrays.copyOf(png, 2 << 20);
    byte[] longer = Arrays.copyOf(full, full.length + 1);
    // A truncated IEND must not be completed with bytes from the previous preview.
    var files = new byte[][]{full, Arrays.copyOf(png, png.length - 1), longer, png, png};
    int[] closed = {0};
    try (var queue = new ImageDecodeQueue(2, name -> {
      check(!name.endsWith(".webp"));
      int id = name.charAt(0) - '0';
      return new java.io.FilterInputStream(new ByteArrayInputStream(files[id])) {
        public int available() { return id == 0 ? 1 : Integer.MAX_VALUE; }
        public int read(byte[] b, int off, int len) throws IOException {
          return super.read(b, off, Math.min(len, 3001));
        }
        public void close() throws IOException {
          super.close();
          closed[0]++;
          if (id == 3) throw new IOException("Preview close failed");
        }
      };
    }, null)) {
      for (int i = 0; i < files.length; i++) queue.enqueue(i + ".png");
      queue.enqueue("skipped.webp");
      queue.start();
      check(closed[0] == files.length && queue.stats().submitted() == 2);
      check(queue.stats().peakBytes() == ImageDecodeQueue.reservation(full, false)
          + ImageDecodeQueue.reservation(png, false));
      for (int i : new int[]{0, 2, 3, 4}) {
        check(queue.read(new ByteArrayInputStream(files[i]), i + ".png").getRGB(1, 2) == 0xff123456);
        queue.issued();
      }
      check(queue.stats().hits() == 2);
    }
  }

  private static void pressure() throws Exception {
    var out = new ByteArrayOutputStream();
    check(ImageIO.write(new BufferedImage(1664, 1664, BufferedImage.TYPE_3BYTE_BGR), "png", out));
    byte[] data = out.toByteArray();
    // Three rasters fit. One further compressed file fits but not one padded to 1 MiB.
    byte[] padded = Arrays.copyOf(data, 1 << 20);
    int left = ImageDecodeQueue.BUDGET - 3 * ImageDecodeQueue.reservation(data, false);
    check(data.length < left && left < padded.length);
    byte[] oversized = data.clone();
    java.nio.ByteBuffer.wrap(oversized).putInt(16, 4096).putInt(20, 4096);
    check(ImageDecodeQueue.reservation(oversized, false) > ImageDecodeQueue.BUDGET);
    var previews = new ArrayList<String>();
    try (var queue = new ImageDecodeQueue(2, name -> {
      previews.add(name);
      return new ByteArrayInputStream(switch (name) {
        case "oversized.png" -> oversized;
        case "4.png" -> padded;
        default -> data;
      });
    }, null)) {
      queue.enqueue("oversized.png");
      for (int i = 0; i < 6; i++) queue.enqueue(i + ".png");
      queue.start();
      check(queue.stats().submitted() == 3 && previews.size() == 5);
      for (int i = 0; i < 6; i++) {
        check(queue.read(new ByteArrayInputStream(i == 4 ? padded : data), i + ".png").getWidth() == 1664);
        queue.issued();
      }
      check(queue.stats().hits() == 6 && previews.size() == 8 && queue.stats().peakBytes() <= ImageDecodeQueue.BUDGET);
      check(java.util.Collections.frequency(previews, "4.png") == 2);
    }
  }

  public static void main(String[] args) throws Exception {
    ImageIO.setUseCache(false);
    jpeg();
    pressure();
    var png = new ByteArrayOutputStream();
    var image = new BufferedImage(4, 8, BufferedImage.TYPE_3BYTE_BGR);
    image.setRGB(1, 2, 0xff123456);
    check(ImageIO.write(image, "png", png));
    preview(png.toByteArray());
    // ImageIO stops at IEND. Only a full comparison detects a change in the trailing bytes.
    byte[] data = Arrays.copyOf(png.toByteArray(), 16384);
    Thread owner = Thread.currentThread();
    var offered = new ArrayList<Prepared>();
    try (var queue = new ImageDecodeQueue(1, name -> {
      check(owner == Thread.currentThread());
      return new ByteArrayInputStream(data);
    }, value -> {
      check(owner == Thread.currentThread());
      offered.add(value);
    })) {
      for (int i = 0; i < 7; i++) queue.enqueue(i + ".png");
      queue.start();
      check(queue.stats().submitted() == 4);
      var first = queue.read(new ByteArrayInputStream(data), "0.png");
      queue.issued();
      check(offered.size() == 1 && offered.getFirst().image() == first && offered.getFirst().red()[18] == 1);
      first.setRGB(1, 2, 0);
      var second = queue.read(new ByteArrayInputStream(data), "0.png");
      check(second != first && second.getRGB(1, 2) == 0xff123456);
      queue.issued();
      for (int i = 1; i <= 3; i++) {
        byte[] actual = Arrays.copyOf(data, data.length + i - 2);
        if (i == 2) actual[actual.length - 1]++;
        check(queue.read(new ByteArrayInputStream(actual), i + ".png").getRGB(1, 2) == 0xff123456);
        queue.issued();
      }
      check(queue.stats().hits() == 1 && offered.size() == 1);
      check(queue.stats().peakBytes() <= ImageDecodeQueue.BUDGET);
    }
    offered.clear();
    try (var queue = new ImageDecodeQueue(1, name -> new ByteArrayInputStream(data), offered::add)) {
      queue.enqueue("nested.png");
      queue.start();
      var source = new ByteArrayInputStream(data) {
        @Override
        public void close() throws IOException {
          check(offered.isEmpty() && queue.stats().hits() == 0);
          check(queue.read(new ByteArrayInputStream(data), "nested.png").getRGB(1, 2) == 0xff123456);
          throw new IOException("Real stream close failed");
        }
      };
      try {
        queue.read(source, "nested.png");
        throw new AssertionError("Lost close failure");
      } catch (IOException expected) {
        check(expected.getMessage().equals("Real stream close failed"));
      }
      check(offered.isEmpty() && queue.stats().hits() == 0);
    }
    System.out.println("JDK image queue checked byte identity, owner handoff, independent rasters and close failure");
  }
}
