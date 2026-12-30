import com.fs.graphics.TextureLoader;
import com.starsector.prepatcher.headless.core.CpuTextureLoader;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Define the transformed RC10 loader without agents, LWJGL, the runner or its hooks. */
final class PrepareCore {
  public static void main(String[] args) throws Exception {
    var path = Path.of("core", CpuTextureLoader.TARGET + ".class");
    Files.createDirectories(path.getParent());
    try (var in = ClassLoader.getSystemResourceAsStream(CpuTextureLoader.TARGET + ".class")) {
      Files.write(path, CpuTextureLoader.apply(in.readAllBytes()));
    }
  }
}

public final class CoreTextureCheck {
  @SuppressWarnings("unchecked")
  public static void main(String[] args) throws Exception {
    var loader = new TextureLoader();
    var image = new BufferedImage(13, 7, BufferedImage.TYPE_4BYTE_ABGR);
    image.setRGB(1, 1, Color.RED.getRGB());
    var direct = loader.o00000(image, 3553, 6408, 9729, 9729);
    var storage = new CpuTextureStore.Image(16, 8, 6408, false);
    if (!Color.RED.equals(direct.getAverageColor()) || direct.getTextureID() != CpuTextureStore.bound()
        || !storage.equals(CpuTextureStore.image(direct.getTextureID()))) throw new AssertionError("image");

    var field = Class.forName("com.fs.graphics.L").getDeclaredField("Ø00000");
    field.setAccessible(true);
    var cache = (Map<String, BufferedImage>) field.get(null);
    cache.put("filtered", image);
    loader.o00000(input -> {
      input.setRGB(1, 1, Color.BLUE.getRGB());
      return input.getSubimage(0, 0, 3, 2);
    });
    var file = loader.o00000(null, "filtered", 3553, 6408, 9729, 9729, false);
    if (!cache.isEmpty() || file.getTextureID() == direct.getTextureID() || file.getTextureID() != CpuTextureStore.bound()
        || !Color.BLUE.equals(file.getAverageColor()) || file.getImageWidth() != 3 || file.getImageHeight() != 2
        || !storage.equals(CpuTextureStore.image(file.getTextureID()))) throw new AssertionError("file");
    System.out.println("PASS core RC10 image and filtered file without LWJGL");
  }
}
