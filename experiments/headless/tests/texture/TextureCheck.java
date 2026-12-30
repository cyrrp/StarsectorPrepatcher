import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import javax.imageio.ImageIO;
import org.lwjgl.opengl.GL11;
import com.fs.graphics.Texture;
import com.fs.graphics.TextureLoader;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import com.starsector.prepatcher.headless.core.RasterStatistics;

/** Run only a loader and Sprite in each JVM. No game entry point or window. */
public final class TextureCheck {
  public static void premain(String mode, Instrumentation inst) throws Exception {
    String gl = "org/lwjgl/opengl/GL11";
    byte[] stub = Files.readAllBytes(Path.of("stubs", gl + ".class"));
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
        if (gl.equals(name)) return StubSymbols.supplement(gl, input, stub);
        if (mode.equals("cpu") && CpuTexture.TARGET.equals(name)) return CpuTexture.install(input);
        return null;
      }
    });
    if (Boolean.getBoolean("captureTextures"))
      Files.write(Path.of("../textures.txt"), Arrays.asList(CaptureCheck.NAME, "astral", CaptureCheck.NAME, "missing"));
    if (mode.equals("cpu")) CpuTexture.select();
  }

  private static void verifyAdapter() throws Exception {
    try (var in = TextureCheck.class.getResourceAsStream("/" + CpuTexture.TARGET + ".class")) {
      byte[] raw = in.readAllBytes();
      byte[] cpu = CpuTexture.apply(raw);
      for (var method : ClassFile.of().parse(cpu).methods()) {
        for (var e : method.code().orElseThrow()) {
          if (!(e instanceof InvokeInstruction call)) continue;
          String owner = call.owner().asInternalName();
          if (owner.startsWith("org/lwjgl/")
              || call.name().equalsString("bind") && owner.equals("com/fs/graphics/Texture")
              || owner.equals("java/nio/ByteBuffer") && call.name().equalsString("put")) {
            throw new AssertionError(method.methodName() + " calls " + owner + "." + call.name());
          }
        }
      }
      raw[0] ^= 1;
      try {
        CpuTexture.apply(raw);
        throw new AssertionError("Unexpected loader accepted");
      } catch (IllegalArgumentException expected) {
        if (!expected.getMessage().contains("Unexpected RC10")) throw expected;
      }
    }
  }

  private static Map<String, BufferedImage> cache;
  private static TextureLoader loader;

  private static void snapshot(String kind, Texture t) throws Exception {
    StringBuilder s = new StringBuilder("CASE " + kind);
    for (Field f : Texture.class.getDeclaredFields()) {
      if (Modifier.isStatic(f.getModifiers())) continue;
      f.setAccessible(true);
      Object value = f.get(t);
      s.append(' ').append(f.getName()).append('=').append(value);
      if (value instanceof java.awt.Color color) s.append('/').append(Integer.toHexString(color.getRGB()));
    }
    int bound = GL11.glGetInteger(32873);
    if (bound != t.getTextureID() || !GL11.glIsTexture(bound)) throw new AssertionError();
    for (int k : new int[]{4096, 4097, 4099, 34465}) s.append(' ').append(GL11.glGetTexLevelParameteri(3553, 0, k));
    System.out.println(s);
  }

  private static void one(String name, BufferedImage image) throws Exception {
    Texture t = loader.o00000(image, 3553, 6407, 9729, 9729);
    snapshot(name + "-image", t);
    cache.put(name, image);
    t = loader.o00000(null, name, 3553, 6408, 9729, 9729, false);
    snapshot(name + "-file", t);
    cache.put(name, image);
    if (t != loader.o00000(t, name, 3553, 6407, 9729, 9729, true)) throw new AssertionError();
    snapshot(name + "-reuse", t);
    if (!cache.isEmpty()) throw new AssertionError();
  }

  private static BufferedImage synthetic(int type, int w, int h) {
    BufferedImage image = new BufferedImage(w, h, type);
    var random = new Random(type);
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        int i = random.nextInt();
        image.setRGB(x, y, x % 3 == 0 ? i & 0xffffff : i);
      }
    }
    return image;
  }

  private static void sprite(boolean lazy) throws Exception {
    var store = Class.forName("com.fs.graphics.void");
    String key = "load" + lazy;
    cache.put(key, ImageIO.read(new File("/astral.png")));
    store.getMethod("super", boolean.class).invoke(null, lazy);
    store.getMethod("Ó00000", String.class, String.class).invoke(null, key, key);
    var t = (Texture) store.getMethod("Ò00000", String.class).invoke(null, key);
    if (t.isDeferred() != lazy || cache.containsKey(key) != lazy) throw new AssertionError();
    store.getMethod("super", boolean.class).invoke(null, false);
    var sprite = new com.fs.graphics.Sprite(t);
    if (t.isDeferred() || !cache.isEmpty()) throw new AssertionError();
    snapshot(key, t);
    System.out.println("CASE " + key + " sprite " + sprite.getWidth() + " " + sprite.getHeight() + " "
        + sprite.getAverageColor() + " " + sprite.getAverageBrightColor());
  }

  private static void interoperability() throws Exception {
    int initial = CpuTextureStore.bound();
    GL11.glPushAttrib(0x40000);
    CpuTextureStore.select(1);
    int foreign = GL11.glGenTextures();
    GL11.glBindTexture(3553, foreign);
    if (CpuTextureStore.bound() != foreign || CpuTextureStore.image(foreign) != null) throw new AssertionError();
    Texture t = loader.o00000(synthetic(6, 17, 7), 3553, 6408, 9729, 9729);
    if (t.getTextureID() != foreign + 1
        || !new CpuTextureStore.Image(32, 8, 6408, false).equals(CpuTextureStore.image(t.getTextureID()))) {
      throw new AssertionError();
    }
    GL11.glDeleteTextures(t.getTextureID());
    if (CpuTextureStore.bound() != 0 || CpuTextureStore.exists(t.getTextureID())) throw new AssertionError();
    GL11.glPopAttrib();
    if (CpuTextureStore.selected() != 0 || CpuTextureStore.bound() != initial) throw new AssertionError();
  }

  @SuppressWarnings("unchecked")
  public static void main(String[] args) throws Exception {
    boolean cpu = args[0].equals("cpu");
    if (!"transformer-installed".equals(System.getProperty("starsector.prepatcher.status"))) {
      throw new AssertionError("Prepatcher failed");
    }
    loader = new TextureLoader();
    if (cpu) {
      CpuTexture.requireInstalled();
      verifyAdapter();
    }
    // Prime the stock decoder's cache to isolate the exact same decoded input in both modes.
    Field field = Class.forName("com.fs.graphics.L").getDeclaredField("Ø00000");
    field.setAccessible(true);
    cache = (Map<String, BufferedImage>) field.get(null);
    if (cpu && CpuTexturePixels.PREPARE) {
      if (!cache.isEmpty()) throw new AssertionError("Unexpected pre-populated cache");
      // Only replace the image supplier. Exercise the real RC10 loader including
      // the branch where a user filter changes pixels without changing identity.
      cache = new java.util.HashMap<>() {
        @Override
        public BufferedImage get(Object key) {
          var image = super.get(key);
          CpuTexturePixels.offer(RasterStatistics.prepare(image));
          return image;
        }
      };
      field.set(null, cache);
    }
    one("astral", ImageIO.read(new File("/astral.png")));
    for (int t = 1; t <= 13; t++) {
      var img = synthetic(t, 67, 45);
      one("kind" + t, img);
      one("sub" + t, img.getSubimage(13, 17, 31, 11));
    }
    one("empty", new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB));
    one("bigrgb", synthetic(5, 1025, 243));
    one("bigrgba", synthetic(6, 1025, 241));
    one("2048", new BufferedImage(2048, 2048, 5));
    loader.o00000(img -> img.getSubimage(0, 0, 9, 7));
    one("resize", synthetic(6, 93, 26));
    loader.o00000(img -> {
      img.setRGB(1, 1, img.getRGB(1, 1) ^ 0xffffffff);
      return img;
    });
    one("in-place", synthetic(6, 18, 19));
    loader.o00000((com.fs.graphics.I) null);
    sprite(false);
    sprite(true);
    probe.Counts.report();
    if (cpu != (GL11.count == 0)) throw new AssertionError("uploads " + GL11.count);
    interoperability();
    for (int kind : new int[]{5, 6}) {
      var image = synthetic(kind, 1024, 1024);
      long[] times = new long[13];
      for (int i = 0; i < times.length; i++) {
        long start = System.nanoTime();
        loader.o00000(image, 3553, 6408, 9729, 9729);
        times[i] = System.nanoTime() - start;
      }
      Arrays.sort(times, 4, times.length);
      System.out.printf("%s type=%d 1024x1024 median %.3f ms%n", args[0], kind, times[8] / 1e6);
    }
    if (cpu) CpuTexturePixels.report();
  }
}
