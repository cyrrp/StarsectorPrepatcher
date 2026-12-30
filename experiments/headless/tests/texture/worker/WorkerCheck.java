import com.fs.graphics.I;
import com.fs.graphics.L;
import com.fs.graphics.Texture;
import com.fs.graphics.TextureLoader;
import com.fs.util.C;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.IIOException;
import javax.imageio.ImageIO;

/** Run both RC10 transformations together. Only the VFS is a fixture. */
final class PrepareWorkers {
  public static void main(String[] args) throws Exception {
    for (String name : new String[]{ImagePrefetch.TARGET, CpuTexture.TARGET}) {
      var file = Path.of("worker", name + ".class");
      Files.createDirectories(file.getParent());
      try (var in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
        var bytes = in.readAllBytes();
        Files.write(file, name.equals(ImagePrefetch.TARGET) ? ImagePrefetch.apply(bytes) : CpuTexture.apply(bytes));
      }
    }
  }
}

public final class WorkerCheck {
  private static BufferedImage paint(BufferedImage image, Color color) {
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, color.getRGB());
    return image;
  }

  private static Texture load(TextureLoader loader, String name) throws IOException {
    return loader.o00000(null, name, 3553, 6408, 9729, 9729, false);
  }

  private static void color(Texture texture, Color expected) {
    if (!expected.equals(texture.getAverageColor()))
      throw new AssertionError("Expected " + expected + ", got " + texture.getAverageColor());
  }

  private static void failedRead(TextureLoader loader, String name, Class<? extends IOException> type, String direct)
      throws IOException {
    try {
      load(loader, name);
      throw new AssertionError("Expected failed load");
    } catch (IOException failure) {
      if (!type.isInstance(failure)) throw failure;
    }
    // A failed file request must not claim a later direct L read. That image belongs to
    // its caller, who may edit it before passing it to the BufferedImage overload.
    var image = L.Ò00000(direct);
    if (image.getRGB(0, 0) != Color.RED.getRGB()) throw new AssertionError("Unexpected decoder output");
    paint(image, Color.BLUE);
    color(loader.o00000(image, 3553, 6408, 9729, 9729), Color.BLUE);
  }

  public static void main(String[] args) throws Exception {
    ImageIO.setUseCache(false);
    var data = new ByteArrayOutputStream();
    ImageIO.write(paint(new BufferedImage(16, 16, BufferedImage.TYPE_4BYTE_ABGR), Color.RED), "png", data);
    for (String name : new String[]{"one.png", "direct.png", "bad.png", "other.png", "outer.png", "nested.png"}) {
      var bytes = data.toByteArray();
      if (name.equals("bad.png")) bytes[41] = 0; // IDAT, accepted for speculation but fails decoding
      C.files.put(name, bytes);
      L.Ó00000(name);
    }
    var loader = new TextureLoader();
    L.Ó00000();
    try {
      color(load(loader, "one.png"), Color.RED);
      failedRead(loader, "missing.png", FileNotFoundException.class, "direct.png");
      failedRead(loader, "bad.png", IIOException.class, "other.png");
      var nested = new TextureLoader();
      loader.o00000(image -> {
        try {
          color(load(nested, "nested.png"), Color.RED);
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
        return paint(image, Color.GREEN);
      });
      color(load(loader, "outer.png"), Color.GREEN);
      loader.o00000((I) null);
    } finally {
      L.Ò00000();
    }
    if (Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().startsWith("image-decode-")))
      throw new AssertionError("Worker survived batch");
    CpuTexturePixels.report();
    System.out.println("PASS failed loads, caller mutation and nested filtered load");
  }
}
