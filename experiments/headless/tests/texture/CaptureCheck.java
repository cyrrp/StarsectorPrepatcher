import com.fs.graphics.Texture;
import com.fs.graphics.TextureLoader;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import com.starsector.prepatcher.headless.core.TextureCapture;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;

final class CaptureCheck {
  static final String NAME = "graphics/Мод/Корабль.png";
  private static final Path OUTPUT = Path.of("../textures");
  private static Map<String, BufferedImage> cache;
  private static TextureLoader loader;

  private static Texture load(Texture replace, String name, BufferedImage source) throws Exception {
    cache.put(name, source);
    return loader.o00000(replace, name, 3553, 6408, 9729, 9729, replace != null);
  }

  private static void verify(int id, BufferedImage source, int width, int height) throws Exception {
    var data = ByteBuffer.wrap(Files.readAllBytes(OUTPUT.resolve(id + ".txr"))).order(ByteOrder.LITTLE_ENDIAN);
    if (data.getInt() != 0x31525854 || data.getInt() != id || data.getInt() != width || data.getInt() != height)
      throw new AssertionError("Wrong header");
    data.order(ByteOrder.BIG_ENDIAN);
    for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
      int argb = x < source.getWidth() && y < source.getHeight() ? source.getRGB(x, y) : 0;
      if (data.getInt() != Integer.rotateLeft(argb, 8)) throw new AssertionError("Wrong RGBA " + x + "," + y);
    }
    if (data.hasRemaining()) throw new AssertionError();
  }

  private static void expectFailure(String reason) throws Exception {
    try {
      TextureCapture.export(OUTPUT);
      throw new AssertionError("Unexpected successful recording");
    } catch (IOException expected) {
      if (Files.exists(OUTPUT) || !expected.toString().contains(reason)
          && (expected.getCause() == null || !expected.getCause().toString().contains(reason)))
        throw expected;
    }
  }

  private static void verifyHook(boolean enabled) throws Exception {
    try (var in = CaptureCheck.class.getResourceAsStream("/" + CpuTexture.TARGET + ".class")) {
      int hooks = 0;
      var hook = TextureCapture.class.describeConstable().orElseThrow();
      var model = ClassFile.of().parse(CpuTexture.apply(in.readAllBytes()));
      for (var method : model.methods()) for (var e : method.code().orElseThrow()) {
        if (e instanceof InvokeInstruction i && i.owner().asSymbol().equals(hook)) hooks++;
      }
      if (hooks != (enabled ? 2 : 0)) throw new AssertionError("Unexpected capture hooks " + hooks);
    }
  }

  @SuppressWarnings("unchecked")
  public static void main(String[] args) throws Exception {
    boolean enabled = Boolean.getBoolean("captureTextures");
    verifyHook(enabled);
    try {
      TextureCapture.select(List.of(NAME));
      throw new AssertionError("Late selection accepted");
    } catch (IllegalStateException expected) {
      if (!expected.getMessage().contains("before defining")) throw expected;
    }
    var field = Class.forName("com.fs.graphics.L").getDeclaredField("Ø00000");
    field.setAccessible(true);
    cache = (Map<String, BufferedImage>) field.get(null);
    loader = new TextureLoader();
    if (args[0].equals("limit")) {
      loader.o00000(img -> img.getSubimage(0, 0, 1, 1));
      load(null, NAME, new BufferedImage(2049, 2049, BufferedImage.TYPE_INT_ARGB));
      expectFailure("64 MiB TXR1");
      return;
    }
    var original = new BufferedImage(1025, 7, BufferedImage.TYPE_INT_ARGB);
    original.setRGB(1, 1, 0x00554433);
    original.setRGB(2, 1, 0x80010203);
    original.setRGB(3, 2, 0xffaabbcc);
    loader.o00000(img -> img.getSubimage(1, 1, 3, 2));
    var selected = load(null, NAME, original);
    load(selected, NAME, original);
    int id = selected.getTextureID();
    original.setRGB(2, 1, 0xffff0000);
    if (!enabled) {
      TextureCapture.export(OUTPUT);
      if (Files.exists(OUTPUT)) throw new AssertionError();
      return;
    }
    switch (args[0]) {
      case "name" -> {
        load(selected, "not-requested", original);
        expectFailure("Reassigned texture");
        return;
      }
      case "pixels" -> {
        load(selected, NAME, original);
        expectFailure("Changed pixels");
        return;
      }
      case "storage" -> {
        CpuTextureStore.define(6408, 2048, 8, false);
        expectFailure("replaced texture");
        return;
      }
    }
    TextureCapture.publishLive(OUTPUT);
    var boot = List.of(id + "\t3\t2\t" + NAME);
    if (Files.exists(OUTPUT.resolve("index.tsv")) || !Files.readAllLines(OUTPUT.resolve("live-index.tsv")).equals(boot))
      throw new AssertionError();
    var key =
        Files.readAttributes(OUTPUT.resolve(id + ".txr"), java.nio.file.attribute.BasicFileAttributes.class).fileKey();
    CpuTextureStore.delete(id);
    loader.o00000((com.fs.graphics.I) null);
    var second = load(null, NAME, original);
    var index = OUTPUT.resolve("late-index.tsv");
    TextureCapture.publishPending();
    var live = List.of(second.getTextureID() + "\t1025\t7\t" + NAME);
    if (!Files.readAllLines(index).equals(live)) throw new AssertionError("Missing late material");
    var inode = Files.getAttribute(index, "basic:fileKey");
    TextureCapture.publishPending();
    if (!Objects.equals(inode, Files.getAttribute(index, "basic:fileKey"))) throw new AssertionError("Rewrote index");
    load(null, "unrequested", original);
    var astral = ImageIO.read(Path.of("/astral.png").toFile());
    var real = load(null, "astral", astral);
    TextureCapture.export(OUTPUT);
    if (!Files.readAllLines(OUTPUT.resolve("live-index.tsv")).equals(boot) || !Files.readAllLines(index).equals(live)
        || !Objects.equals(key, Files
            .readAttributes(OUTPUT.resolve(id + ".txr"), java.nio.file.attribute.BasicFileAttributes.class).fileKey()))
      throw new AssertionError();
    if (!Files.readAllLines(OUTPUT.resolve("missing.txt")).equals(List.of("missing"))) throw new AssertionError();
    if (!Files.readAllLines(OUTPUT.resolve("index.tsv"))
        .equals(List.of(id + "\t3\t2\t" + NAME, second.getTextureID() + "\t1025\t7\t" + NAME,
            real.getTextureID() + "\t" + astral.getWidth() + "\t" + astral.getHeight() + "\tastral")))
      throw new AssertionError();
    verify(second.getTextureID(), original, 2048, 8);
    original.setRGB(2, 1, 0x80010203);
    verify(id, original.getSubimage(1, 1, 3, 2), 2048, 8);
    var storage = CpuTextureStore.image(real.getTextureID());
    verify(real.getTextureID(), astral, storage.width(), storage.height());
    System.out
        .println("TXR1 original pixels, post-filter copy, updates, unload, repeated names and missing requests OK");
  }
}
