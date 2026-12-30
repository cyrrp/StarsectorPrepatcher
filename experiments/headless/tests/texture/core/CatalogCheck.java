import com.fs.graphics.L;
import com.fs.graphics.Texture;
import com.fs.graphics.TextureLoader;
import com.fs.util.C;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import com.starsector.prepatcher.headless.core.TextureCatalog;
import com.starsector.prepatcher.headless.core.ImageDecodeQueue;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.imageio.spi.IIORegistry;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.spi.ImageInputStreamSpi;

/** Compare the real RC10 loader, recording and replay in fresh processes. */
public final class CatalogCheck {
  private static void result(Texture t) {
    var id = t.getTextureID();
    System.out.printf("RESULT %d %d %s %dx%d %a %a %s", id, CpuTextureStore.bound(), t.getResourceName(),
        t.getImageWidth(), t.getImageHeight(), t.getWidth(), t.getHeight(), CpuTextureStore.image(id));
    for (Color c : List.of(t.getAverageColor(), t.getAverageBrightColor(), t.getMedianColor()))
      System.out.printf(" %08x/%b", c.getRGB(), c == Color.white);
    System.out.println();
  }

  public static void main(String[] args) throws Exception {
    var file = Path.of("catalog.bin");
    boolean read = args[0].equals("read");
    if (read) {
      for (int index : new int[]{0, (int) Files.size(file) - 1}) {
        var corrupt = Files.readAllBytes(file);
        corrupt[index] ^= 1;
        try {
          TextureCatalog.reuse(Files.write(Path.of("corrupt.bin"), corrupt));
          throw new AssertionError("Wrong profile or checksum accepted");
        } catch (IOException expected) {}
      }
    }
    ImageIO.setUseCache(false);
    try (var catalog = read ? TextureCatalog.reuse(file) : args[0].equals("write") ? TextureCatalog.record() : null) {
      var root = Files.createDirectories(Path.of("assets"));
      C.Object().Õ00000(root.toAbsolutePath().toString());
      var small = new BufferedImage(13, 7, BufferedImage.TYPE_4BYTE_ABGR);
      small.setRGB(1, 1, Color.RED.getRGB());
      var large = new BufferedImage(1025, 5, BufferedImage.TYPE_3BYTE_BGR);
      for (String name : List.of("small.png", "large.png", "filter.png", "changed.png")) {
        ImageIO.write(name.equals("large.png") ? large : small, "png", root.resolve(name).toFile());
        L.Ó00000(name);
      }
      // RC10 progressive JPEG is always synchronous. The second startup can use its metadata.
      var jpeg = Files.readAllBytes(Path.of("/urban.jpg"));
      if (ImageDecodeQueue.reservation(jpeg, true) != 0) throw new AssertionError("Unexpected JPEG preview");
      Files.write(root.resolve("urban.jpg"), jpeg);
      L.Ó00000("urban.jpg");
      L.Ó00000();
      try {
        var loader = new TextureLoader();
        result(loader.o00000(null, "urban.jpg", 3553, 6408, 9729, 9729, false));
        var t = loader.o00000(null, "small.png", 3553, 6408, 9729, 9729, false);
        result(t);
        result(loader.o00000(t, "large.png", 3553, 6407, 9729, 9729, true));
        result(loader.o00000(t, "small.png", 3553, 6407, 9729, 9729, true));
        small.setRGB(1, 1, Color.BLUE.getRGB());
        ImageIO.write(small, "png", root.resolve("changed.png").toFile());
        result(loader.o00000(null, "changed.png", 3553, 6408, 9729, 9729, false));
        loader.o00000(image -> image.getSubimage(0, 0, 2, 1));
        result(loader.o00000(null, "filter.png", 3553, 6408, 9729, 9729, false));
        loader.o00000((com.fs.graphics.I) null);
        var registry = IIORegistry.getDefaultInstance();
        var readers = registry.getServiceProviders(ImageReaderSpi.class, false);
        while (readers.hasNext()) {
          var reader = readers.next();
          if (reader.getPluginClassName().endsWith("JPEGImageReader")) {
            registry.deregisterServiceProvider(reader);
            result(loader.o00000(null, "small.png", 3553, 6408, 9729, 9729, false));
            registry.registerServiceProvider(reader);
            break;
          }
        }
        var streams = registry.getServiceProviders(ImageInputStreamSpi.class, false);
        var stream = streams.next();
        while (stream.getInputClass() != java.io.InputStream.class) stream = streams.next();
        registry.deregisterServiceProvider(stream);
        try {
          loader.o00000(null, "small.png", 3553, 6408, 9729, 9729, false);
          throw new AssertionError("Missing stream provider ignored");
        } catch (javax.imageio.IIOException expected) {} finally {
          registry.registerServiceProvider(stream);
        }
        if (L.Ò00000("small.png").getRGB(1, 1) != Color.RED.getRGB()) throw new AssertionError("Direct");
      } finally {
        L.Ò00000();
      }
      if (catalog == null) return;
      if (catalog.hits() != (read ? 4 : 0) || catalog.size() != 3)
        throw new AssertionError(catalog.hits() + "/" + catalog.size());
      if (!read) catalog.save(file);
    }
  }
}
