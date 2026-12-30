import com.starsector.prepatcher.headless.core.ImageDecodeQueue;
import com.fs.graphics.L;
import com.fs.util.C;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;

final class PrepareImages {
  public static void main(String[] args) throws Exception {
    String path = ImagePrefetch.TARGET + ".class";
    try (var in = ClassLoader.getSystemResourceAsStream(path)) {
      Path file = Path.of("classes", path);
      Files.createDirectories(file.getParent());
      Files.write(file, ImagePrefetch.apply(in.readAllBytes()));
    }
  }
}

public final class ImageCheck {
  private static void check(boolean value) {
    if (!value) throw new AssertionError();
  }

  private static byte[] png(int size, int seed) throws IOException {
    var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
    for (int i = 0; i < size; i++) image.setRGB(i, i, seed * 0x12121217 ^ i * 0x07030509);
    var data = new ByteArrayOutputStream();
    check(ImageIO.write(image, "png", data));
    return data.toByteArray();
  }

  private static BufferedImage read(String path) throws IOException {
    // The JVM allows RC10's method to propagate IOException despite its undeclared throws.
    return L.Ò00000(path);
  }

  private static void compare(String path) throws IOException {
    var actual = read(path);
    var ref = ImageIO.read(new ByteArrayInputStream(C.files.get(path)));
    int w = ref.getWidth(), h = ref.getHeight();
    check(w == actual.getWidth() && h == actual.getHeight() && ref.getType() == actual.getType());
    for (int y = 0; y < h; y++)
      check(Arrays.equals(ref.getRGB(0, y, w, 1, null, 0, w), actual.getRGB(0, y, w, 1, null, 0, w)));
  }

  private static void stopped() {
    L.Ò00000();
    noWorkers();
  }

  private static void noWorkers() {
    check(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().startsWith("image-decode-")));
  }

  private static void expectFailure(String path, Class<? extends IOException> type) {
    try {
      read(path);
      throw new AssertionError("Expected failure for " + path);
    } catch (IOException expected) {
      check(type.isInstance(expected));
    }
  }

  public static void main(String[] args) throws Exception {
    ImageIO.setUseCache(false);
    C.files.put("plain.png", png(13, 7));
    compare("plain.png");
    C.files.put("a.png", png(87, 2));
    C.files.put("b.png", png(90, 8));
    C.files.put("unknown.png", new byte[]{12, 31, 5});
    C.files.put("renamed.bin", png(8, 92));
    var corrupt = png(42, 99);
    check(ImageDecodeQueue.reservation(corrupt, CpuTexturePixels.PREPARE) > 0);
    corrupt[41] = 0; // invalid zlib header in first IDAT, intact dimensions and chunk boundaries
    C.files.put("corrupt.png", corrupt);
    for (String name : new String[]{"a.png", "b.png", "a.png", "corrupt.png", "unknown.png", "missing.png",
        "renamed.bin", "unclaimed.png"})
      L.Ó00000(name);
    compare("plain.png");
    check(!C.reads.containsKey("a.png"));
    L.Ó00000();
    check(!C.reads.containsKey("a.png") && C.previews.contains("a.png") == (ImagePrefetch.WORKERS != 0));
    compare("b.png");
    CpuTexturePixels.startFile();
    var first = read("a.png");
    check(CpuTexturePixels.rows(first, new float[256], new float[256], new float[256]) != null);
    int sample = first.getRGB(2, 2);
    first.setRGB(2, 2, ~sample);
    // A second use of the same object must rescan the changed pixels.
    check(CpuTexturePixels.rows(first, new float[256], new float[256], new float[256]) != null);
    var second = read("a.png");
    check(first != second && second.getRGB(2, 2) == sample && C.reads.get("a.png") == 2);
    expectFailure("missing.png", FileNotFoundException.class);
    expectFailure("corrupt.png", javax.imageio.IIOException.class);
    check(read("unknown.png") == null);
    compare("renamed.bin");
    compare("plain.png");
    stopped();
    compare("a.png");
    check(C.reads.get("a.png") == 3);

    // A real open can ask for the same image again before its contents have been validated.
    L.Ó00000("b.png");
    L.Ó00000();
    var nested = new BufferedImage[1];
    C.onRead = () -> nested[0] = L.Ò00000("b.png");
    var outer = read("b.png");
    check(nested[0] != null && outer != nested[0] && outer.getRGB(2, 2) == nested[0].getRGB(2, 2));
    stopped();

    // More retained rasters than the byte budget permits even though the compressed files are tiny.
    var large = png(1536, 12);
    check(ImageDecodeQueue.reservation(large, CpuTexturePixels.PREPARE) * 4 > ImageDecodeQueue.BUDGET);
    for (int i = 0; i < 16; i++) {
      C.files.put("large" + i + ".png", large);
      L.Ó00000("large" + i + ".png");
    }
    L.Ó00000();
    check(C.previews.stream().filter(n -> n.startsWith("large")).count() <= 4);
    check(read("large0.png").getWidth() == 1536);
    check(read("large15.png").getHeight() == 1536);
    stopped();

    // No consumer. Closing must join workers and release every result before a repeat batch.
    L.Ó00000("large1.png");
    L.Ó00000("corrupt.png");
    L.Ó00000();
    stopped();
    C.files.put("large1.png", png(7, 42));
    compare("large1.png");

    // A failed consumer may interrupt the loader while another decode is in flight.
    L.Ó00000("corrupt.png");
    L.Ó00000("large2.png");
    L.Ó00000();
    expectFailure("corrupt.png", javax.imageio.IIOException.class);
    Thread.currentThread().interrupt();
    stopped();
    check(Thread.interrupted());

    // No caller-side stop on a partial start. The next batch must be independent.
    ImagePrefetch.queue("large3.png");
    ImagePrefetch.queue("abort.png");
    if (ImagePrefetch.WORKERS == 0) {
      ImagePrefetch.start();
      ImagePrefetch.stop();
    } else {
      try {
        ImagePrefetch.start();
        throw new AssertionError("VFS error was swallowed");
      } catch (AssertionError expected) {
        check(expected == C.aborted);
      }
    }
    noWorkers();

    // The RC10 samples include iTXt and iCCP chunks ignored by the same JDK reader.
    for (String file : args) {
      byte[] data = Files.readAllBytes(Path.of(file));
      check(ImageDecodeQueue.reservation(data, CpuTexturePixels.PREPARE) > 0);
      C.files.put(file, data);
      L.Ó00000(file);
    }
    L.Ó00000();
    for (String file : args) compare(file);
    stopped();
    CpuTexturePixels.report();
  }
}
