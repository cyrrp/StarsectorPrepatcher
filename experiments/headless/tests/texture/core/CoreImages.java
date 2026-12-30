import com.fs.graphics.L;
import com.fs.graphics.TextureLoader;
import com.fs.util.C;
import com.starsector.prepatcher.headless.core.CpuTextureLoader;
import com.starsector.prepatcher.headless.core.DirectImages;
import com.starsector.prepatcher.headless.core.RasterStatistics;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;

/** Both original RC10 classes, real mounts and no worker CLI, LWJGL or agents. */
final class PrepareFast {
  public static void main(String[] args) throws Exception {
    boolean read = args.length > 0 && args[0].equals("read");
    if (read) com.starsector.prepatcher.headless.core.TextureCatalog.reuse(Path.of("catalog.bin"));
    else if (args.length > 0) com.starsector.prepatcher.headless.core.TextureCatalog.record();
    for (String name : List.of(DirectImages.TARGET, CpuTextureLoader.TARGET)) {
      var path = Path.of("fast", name + ".class");
      Files.createDirectories(path.getParent());
      try (var in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
        var bytes = in.readAllBytes();
        Files.write(path, name.equals(DirectImages.TARGET) ? DirectImages.apply(bytes, read ? 0 : 2)
            : CpuTextureLoader.apply(bytes, !read));
      }
    }
  }
}

public final class CoreImages {
  private static void stopped() {
    if (Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().startsWith("image-decode-")))
      throw new AssertionError("Worker survived batch");
  }

  public static void main(String[] args) throws Exception {
    ImageIO.setUseCache(false);
    var root = Files.createDirectories(Path.of("assets"));
    C.Object().Õ00000(root.toAbsolutePath().toString());
    var image = new BufferedImage(13, 7, BufferedImage.TYPE_4BYTE_ABGR);
    image.setRGB(1, 1, Color.RED.getRGB());
    for (String name : List.of("first.png", "filtered.png", "direct.png")) {
      ImageIO.write(image, "png", root.resolve(name).toFile());
      L.Ó00000(name);
    }
    try {
      L.Ó00000();
      var loader = new TextureLoader();
      var first = loader.o00000(null, "first.png", 3553, 6408, 9729, 9729, false);
      if (!Color.RED.equals(first.getAverageColor())) throw new AssertionError("First color");
      loader.o00000(input -> {
        input.setRGB(1, 1, Color.BLUE.getRGB());
        return input;
      });
      var filtered = loader.o00000(null, "filtered.png", 3553, 6408, 9729, 9729, false);
      if (!Color.BLUE.equals(filtered.getAverageColor())) throw new AssertionError("Stale filtered statistics");
      RasterStatistics.Claim.startFile();
      var direct = L.Ò00000("direct.png");
      var prepared = RasterStatistics.Claim.take(direct);
      if (prepared == null || prepared.red()[255] != 1 || RasterStatistics.Claim.take(direct) != null)
        throw new AssertionError("Expected one worker result");
      L.Ò00000();
      stopped();
      // Startup can also fail before the normal RC10 cleanup.
      L.Ó00000("first.png");
      L.Ó00000();
    } finally {
      DirectImages.stop();
    }
    stopped();
    System.out.println("PASS standalone RC10 prefetch, mutable filter and cleanup");
  }
}
