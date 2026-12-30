import com.starsector.prepatcher.headless.core.ImageDecodeQueue;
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

  public static void main(String[] args) throws Exception {
    ImageIO.setUseCache(false);
    var png = new ByteArrayOutputStream();
    var image = new BufferedImage(4, 8, BufferedImage.TYPE_3BYTE_BGR);
    image.setRGB(1, 2, 0xff123456);
    check(ImageIO.write(image, "png", png));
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
