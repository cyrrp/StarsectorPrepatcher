import com.fs.graphics.L;
import com.fs.util.C;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Random;
import javax.imageio.ImageIO;

/** Installed RC10 C and L. Change the winning mount between preview and consumption. */
final class OrderCheck {
  private static final String NAME = "overlap.png";
  private static final C vfs = C.Object();

  private static byte[] png(int value) throws Exception {
    var image = new BufferedImage(128, 128, BufferedImage.TYPE_3BYTE_BGR);
    var random = new Random(73);
    for (int y = 0; y < 128; y++) for (int x = 0; x < 128; x++) image.setRGB(x, y, random.nextInt());
    image.setRGB(127, 127, value);
    var out = new ByteArrayOutputStream();
    ImageIO.write(image, "png", out);
    return out.toByteArray();
  }

  private static BufferedImage read() throws IOException {
    return L.Ò00000(NAME);
  }

  private static void expect(String phase, int value) {
    var image = L.Ò00000(NAME);
    if (image == null || image.getRGB(127, 127) != value) throw new AssertionError(phase);
  }

  private static void start() {
    L.Ó00000(NAME);
    L.Ó00000();
  }

  public static void main(String[] args) throws Exception {
    ImageIO.setUseCache(false);
    int red = 0xffff0000, blue = 0xff0000ff;
    var base = Files.createDirectories(Path.of("base"));
    var mod = Files.createDirectories(Path.of("mod"));
    Files.write(base.resolve(NAME), png(blue));
    Files.write(mod.resolve(NAME), png(red));
    vfs.Õ00000(base.toString());
    vfs.o00000(mod.toString(), true, null);

    start();
    Collections.reverse(vfs.Ô00000());
    expect("root order", blue);
    Collections.reverse(vfs.Ô00000());
    L.Ò00000();

    var suffix = C.class.getMethod("return", String.class);
    suffix.invoke(vfs, "base");
    start();
    try (var in = vfs.Ô00000(NAME)) {
      if (ImageIO.read(in).getRGB(127, 127) != blue) throw new AssertionError("preview consumed suffix");
    }
    expect("ordinary mod", red);
    L.Ò00000();

    start();
    suffix.invoke(vfs, "base");
    expect("late suffix", blue);
    expect("suffix must expire", red);
    L.Ò00000();

    C.o00000 = true;
    start();
    if (!C.o00000) throw new AssertionError("preview consumed mod filter");
    expect("base only", blue);
    if (C.o00000) throw new AssertionError("mod filter still set");
    expect("mod again", red);
    L.Ò00000();

    start();
    suffix.invoke(vfs, "absent");
    try {
      L.Ò00000(NAME);
      throw new AssertionError("preview hid a failed open");
    } catch (RuntimeException expected) {
      if (!expected.getMessage().contains(NAME)) throw expected;
    }
    expect("suffix expires on failure", red);
    L.Ò00000();

    // A replacement may end exactly at a comparison block, even with no change of mount.
    start();
    try (var file = java.nio.channels.FileChannel.open(mod.resolve(NAME), java.nio.file.StandardOpenOption.WRITE)) {
      file.truncate(16384);
    }
    try {
      read();
      throw new AssertionError("preview hid a short IDAT");
    } catch (javax.imageio.IIOException expected) {
      // The decoder must see the actual EOF.
    }
    L.Ò00000();

    byte[] corrupt = png(red);
    corrupt[41] = 0;
    Files.write(mod.resolve(NAME), corrupt);
    start();
    C.o00000 = true;
    expect("stale worker failure", blue);
    L.Ò00000();
    System.out.println("RC10 image roots, one-shot filters and failed opens OK");
  }
}
