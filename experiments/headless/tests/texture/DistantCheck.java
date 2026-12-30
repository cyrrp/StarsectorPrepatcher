import com.starsector.prepatcher.headless.compat.CpuTextureHydro;
import com.starsector.prepatcher.headless.compat.ModDevices;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.awt.image.BufferedImage;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.lwjgl.opengl.GL11;
import probe.Counts;

/** Run Hydrofoil's real background compositor against the LWJGL test doubles and the numeric adapter. */
public final class DistantCheck extends ClassLoader {
  private static final ClassFile CF = ClassFile.of();

  private Class<?> load(String name, byte[] bytes) {
    return defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
  }

  private Class<?> load(String name, boolean cpu) throws Exception {
    byte[] raw;
    try (var in = getResourceAsStream(name + ".class")) {
      raw = in.readAllBytes();
    }
    if (!cpu) return load(name, raw);
    var out = BootGraphics.apply(name, raw);
    int random = 0;
    for (var method : CF.parse(out).methods()) {
      if (!List.of("<clinit>", "getCompositedEntity").contains(method.methodName().stringValue())) continue;
      for (var e : method.code().orElseThrow()) if (e instanceof InvokeInstruction i) {
        var owner = i.owner().asInternalName();
        if (owner.startsWith("org/lwjgl/") || owner.equals("java/nio/ByteBuffer")
            || i.name().equalsString("createGraphics") || i.name().equalsString("getRGB"))
          throw new AssertionError(i);
        if (owner.equals("java/util/Random") && i.name().equalsString("<init>")) random++;
      }
    }
    if (random != 1) throw new AssertionError("Changed static random source");
    return load(name, out);
  }

  private void run(boolean cpu) throws Exception {
    probe.RunPhase.current = cpu ? "advance" : "boot";
    // Keep only the configuration fields used here. No game singleton or mod initialization.
    int stat = ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC;
    var settings = load(CpuTextureHydro.SETTINGS, CF.build(ClassDesc.ofInternalName(CpuTextureHydro.SETTINGS),
        c -> c.withFlags(ClassFile.ACC_PUBLIC)
            .withField("terrainMinEntityResolution", int.class.describeConstable().orElseThrow(), stat)
            .withField("terrainParallaxDistant", float.class.describeConstable().orElseThrow(), stat)
            .withField("textureIDsToUnload", ClassDesc.of("java.util.List"), stat)
            .withMethodBody("out", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V"), stat, CodeBuilder::return_)));
    var ids = new ArrayList<Integer>();
    settings.getField("textureIDsToUnload").set(null, ids);
    settings.getField("terrainMinEntityResolution").setInt(null, 3);
    settings.getField("terrainParallaxDistant").setFloat(null, .5f);
    var rock = load(ModDevices.ROCKS, cpu);
    var type = load(CpuTextureHydro.DISTANT, cpu);
    var diagonal = rock.getDeclaredField("DISPLAY_DIAGONAL");
    diagonal.setAccessible(true);
    if (diagonal.getFloat(null) != 1280f || type.getField("displayWidth").getInt(null) != 1024
        || type.getField("displayHeight").getInt(null) != 768
        || type.getField("displayDiagonal").getFloat(null) != 1280f
        || type.getField("FOREGROUND_PARALLAX_EXCURSION").getFloat(null) != 20.48f
        || type.getField("FIELD_OF_VIEW_FACTOR").getFloat(null) != 32f)
      throw new AssertionError("Viewport");
    var image = BufferedImage.class;
    var method = type.getDeclaredMethod("getCompositedEntity", image, image, image, float.class, float[].class,
        float[].class, float[].class, float.class, float.class, boolean.class);
    method.setAccessible(true);
    var rand = (Random) type.getField("rand").get(null);
    rand.setSeed(19);
    var overlay = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
    float[] tint = {1, .7f, .9f, .5f};
    if ((int) method.invoke(null, null, null, null, 0, null, null, null, 0, 0, false) != -1 || !ids.isEmpty())
      throw new AssertionError("Missing image");
    for (int[] shape : List.of(new int[]{3, 5, 1}, new int[]{39, 20, 9}, new int[]{1, 21, 8}, new int[]{22, 43, 40})) {
      var base = new BufferedImage(shape[0], shape[1], BufferedImage.TYPE_INT_ARGB);
      base.setRGB(0, 0, 0xff507090);
      int before = ids.size();
      int id = (int) method.invoke(null, base, overlay, overlay, (float) shape[2], tint, tint, tint, 46f, .3f, true);
      if (id <= 0 || ids.size() != before + 1 || ids.getLast() != id || CpuTextureStore.bound() != 0
          || base.getRGB(0, 0) != 0xff507090 || CpuTextureStore.image(id) == null)
        throw new AssertionError("Texture state");
      System.out.println("CASE " + id + " " + CpuTextureStore.image(id));
    }
    try {
      method.invoke(null, overlay, overlay, null, 0, tint, new float[]{0, 0, 0, 2}, null, 0, 0, false);
      throw new AssertionError("Invalid shadow alpha");
    } catch (InvocationTargetException expected) {
      if (!(expected.getCause() instanceof IllegalArgumentException)) throw expected;
    }
    if (!ids.equals(List.of(1, 2, 3, 4)) || rand.nextLong() != new Random(19).nextLong() || GL11.count != (cpu ? 0 : 4))
      throw new AssertionError("Compositor side effects");
    Counts.verify(true, cpu);
  }

  public static void main(String[] args) throws Exception {
    new DistantCheck().run(args[0].equals("cpu"));
  }
}
