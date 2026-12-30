import com.starsector.prepatcher.headless.core.PluginOrder;
import com.starsector.prepatcher.headless.compat.CampaignModDevices;
import com.starsector.prepatcher.headless.compat.CpuTextureHydro;
import com.starsector.prepatcher.headless.compat.LazyFontBuffers;
import com.starsector.prepatcher.headless.compat.ModDevices;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.awt.image.BufferedImage;
import java.lang.classfile.*;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Proxy;
import java.util.*;
import com.fs.starfarer.api.graphics.SpriteAPI;

/** Run the real atlas layout and BoxUtil width consumer without a GL context. */
public final class BootCheck extends ClassLoader {
  private static void pluginOrder(byte[] input) {
    var originals = new LinkedHashSet<>(List.of("x.Plugin", "a.Plugin", "b.Plugin", "Aa", "BB"));
    var names = new ArrayList<>(Collections.nCopies(17000, "x.Plugin"));
    for (int i = 0; i < 900; i++) names.add("ordinary.Script" + i);
    var all = new HashSet<String>();
    for (String name : names) all.add(name);
    all.addAll(originals);
    var expected = all.stream().filter(originals::contains).toList();
    var result = PluginOrder.frOrder(List.copyOf(names), Collections.unmodifiableSet(originals));
    if (!expected.equals(result) || result.equals(new ArrayList<>(originals)))
      throw new AssertionError("Wrong script order " + result);

    var owner = ResourceOrder.class.describeConstable().orElseThrow();
    for (boolean enabled : new boolean[]{true, false}) {
      byte[] patched = PluginOrder.apply(input, owner, enabled);
      var out = ClassFile.of().parse(patched);
      int partition = 0, plugins = 0;
      for (var method : out.methods()) {
        if (method.code().isEmpty()) continue;
        for (var element : method.code().get()) {
          if (element instanceof InvokeInstruction i) {
            if (i.owner().asInternalName().equals("ResourceOrder") && i.name().equalsString("partition")) partition++;
            if (i.owner().asSymbol().equals(PluginOrder.class.describeConstable().orElseThrow())
                && i.name().equalsString("plugins")) plugins++;
          }
        }
      }
      if (partition != 1 || plugins != (enabled ? 1 : 0)) throw new AssertionError("Wrong RC10 loader hooks");
      try {
        PluginOrder.apply(patched, owner, enabled);
        throw new AssertionError("Repeated priority transform");
      } catch (IllegalStateException expectedFailure) {
        if (!expectedFailure.getMessage().contains("resource selection")) throw expectedFailure;
      }
    }
    System.out.println("RC10 and FR plugin registration hooks, duplicates and hash collisions OK");
  }

  private static byte[] read(String name) throws Exception {
    try (var in = BootCheck.class.getResourceAsStream("/" + name + ".class")) {
      return in.readAllBytes();
    }
  }

  private Class<?> load(String name, byte[] bytes) {
    Class<?> type = defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
    resolveClass(type);
    return type;
  }

  // Compare the launcher's supplemented stub and the installed LWJGL in separate loaders.
  private static Map<String, Object> box(boolean original) throws Exception {
    var loader = new BootCheck();
    String caps = "org/lwjgl/opengl/ContextCapabilities";
    if (!original) loader.load(caps, StubSymbols.supplement(caps, read(caps),
        java.nio.file.Files.readAllBytes(java.nio.file.Path.of("caps", caps + ".class"))));
    String root = ModDevices.WRAPPER;
    var wrapper = loader.load(root, ModDevices.apply(root, read(root), original));
    var types = new ArrayList<Class<?>>();
    for (var m : ClassFile.of().parse(read(root)).methods()) {
      if (!m.methodName().equalsString("inline_init")) continue;
      for (var e : m.code().orElseThrow()) {
        if (!(e instanceof InvokeInstruction i) || !i.name().equalsString("init")) continue;
        String name = i.owner().asInternalName();
        byte[] raw = read(name);
        types.add(loader.load(name, original ? ModDevices.apply(name, raw, true) : raw));
      }
    }
    if (types.size() != 25) throw new AssertionError("Unexpected BoxUtil initializers");
    wrapper.getMethod("init").invoke(null);
    String db = ModDevices.DATABASE;
    var state = loader.load(db, ModDevices.apply(db, read(db), original)).getConstructor().newInstance();
    types.add(state.getClass());
    var result = new TreeMap<String, Object>();
    for (var type : types) {
      for (var f : type.getDeclaredFields()) {
        if (!f.getType().isPrimitive() && f.getType() != String.class) continue;
        f.setAccessible(true);
        result.put(type.getName() + "." + f.getName(), f.get(type == state.getClass() ? state : null));
      }
    }
    if (state.getClass().getField("BOXUTIL_VALID").getBoolean(state)
        || state.getClass().getField("MAX_TEXTURE_SIZE").getInt(state) != 16384)
      throw new AssertionError("Unexpected BoxUtil CPU capabilities");
    return result;
  }

  private static void atlas() throws Exception {
    var loader = new BootCheck();
    // Keep the logger independent of Global and the mod's static engine fields.
    var log = ClassFile.of().build(ClassDesc.ofInternalName(CpuTextureHydro.SETTINGS),
        c -> c.withFlags(ClassFile.ACC_PUBLIC).withMethodBody("out",
            MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V"), ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC,
            CodeBuilder::return_));
    loader.load(CpuTextureHydro.SETTINGS, log);
    String name = CpuTextureHydro.ATLAS;
    String region = name + "$Region";
    Class<?> r = loader.load(region, read(region));
    Class<?> type = loader.load(name, ModDevices.apply(name, read(name), true));
    var images = new LinkedHashMap<String, BufferedImage>();
    images.put("short", new BufferedImage(3, 5, BufferedImage.TYPE_INT_ARGB));
    images.put("tall", new BufferedImage(6, 8, BufferedImage.TYPE_INT_RGB));
    var atlas = type.getConstructor(Map.class, HashSet.class).newInstance(images, new HashSet<>(List.of("dir/")));
    int id = type.getField("texId").getInt(atlas);
    if (!new CpuTextureStore.Image(8, 17, 6408, false).equals(CpuTextureStore.image(id))
        || CpuTextureStore.bound() != 0)
      throw new AssertionError("Atlas metadata");
    var get = type.getMethod("getRegion", String.class);
    Object small = get.invoke(atlas, "short");
    Object large = get.invoke(atlas, "tall");
    var make = r.getConstructors()[0];
    if (small != get.invoke(atlas, "dir/short")
        || !small.equals(make.newInstance(1, 11, 3, 5, 1f / 8, 11f / 17, 4f / 8, 16f / 17))
        || !large.equals(make.newInstance(1, 1, 6, 8, 1f / 8, 1f / 17, 7f / 8, 9f / 17))) {
      throw new AssertionError(small + " " + large);
    }
  }

  private static void border(Class<?> type) throws Exception {
    int id = CpuTextureStore.allocate();
    CpuTextureStore.bind(id);
    CpuTextureStore.define(6408, 128, 64, false);
    CpuTextureStore.bind(0);
    SpriteAPI[] sprites = new SpriteAPI[9];
    Arrays.fill(sprites, Proxy.newProxyInstance(BootCheck.class.getClassLoader(), new Class<?>[]{SpriteAPI.class},
        (obj, method, args) -> {
          if (method.getName().equals("getTextureId")) return id;
          throw new AssertionError(method);
        }));
    var width = type.getDeclaredField("_sizeStyle");
    width.setAccessible(true);
    var instance = type.getConstructor(SpriteAPI[].class).newInstance((Object) sprites);
    if (width.getInt(instance) != 128 || CpuTextureStore.bound() != 0) throw new AssertionError("Border metadata");
  }

  private static List<Opcode> operations(byte[] bytes, String method, Map<String, Opcode> expected) {
    var code = ClassFile.of().parse(bytes).methods().stream()
        .filter(m -> m.methodName().equalsString(method) && m.methodType().equalsString("()V")).findFirst()
        .orElseThrow().code().orElseThrow();
    var ops = new ArrayList<Opcode>();
    for (var element : code) {
      if (element instanceof InvokeInstruction i && i.owner().asInternalName().equals("org/lwjgl/opengl/Display")) {
        var replacement = expected.get(i.name().stringValue() + i.type().stringValue());
        if (replacement == null) throw new AssertionError(i);
        ops.add(replacement);
      } else if (element instanceof Instruction i) ops.add(i.opcode());
    }
    return ops;
  }

  private static void display(byte[] raw, byte[] out, String method, String call, Opcode replacement) {
    if (!operations(raw, method, Map.of(call, replacement)).equals(operations(out, method, Map.of())))
      throw new AssertionError("Unexpected changes to " + method);
  }

  private static List<String> glCalls(byte[] bytes) {
    var calls = new ArrayList<String>();
    for (var m : ClassFile.of().parse(bytes).methods()) {
      if (m.code().isEmpty()) continue;
      for (var element : m.code().get()) {
        if (element instanceof InvokeInstruction i && i.owner().asInternalName().startsWith("org/lwjgl/opengl/"))
          calls.add(m.methodName().stringValue() + " " + i.name().stringValue() + i.type().stringValue());
      }
    }
    return calls;
  }

  private Class<?> fontClass(String name, String... removed) throws Exception {
    byte[] raw = read(name);
    byte[] out = BootGraphics.apply(name, raw);
    if (!Arrays.equals(out, LazyFontBuffers.apply(name, raw))) throw new AssertionError("CLI and library differ");
    try {
      LazyFontBuffers.apply(name, out);
      throw new AssertionError("Missing GL15 call accepted");
    } catch (IllegalStateException expectedFailure) {
      if (!expectedFailure.getMessage().contains("buffer ID")) throw expectedFailure;
    }
    var expected = glCalls(raw);
    for (var call : removed) if (!expected.remove(call)) throw new AssertionError(call);
    if (!expected.equals(glCalls(out))) throw new AssertionError("Unexpected font rendering changes");
    return load(name, out);
  }

  private static void font() throws Exception {
    var loader = new BootCheck();
    String font = "org/lazywizard/lazylib/ui/LazyFont";
    if (LazyFontBuffers.apply(font, read(font)) != null) throw new AssertionError("Unrelated font class");
    var handler = loader.fontClass(font + "$MemoryHandler", "checkClean glDeleteBuffers(I)V");
    var type = loader.fontClass(font + "$DrawableString", "<init> glGenBuffers()I", "dispose glDeleteBuffers(I)V");
    var create = type.getConstructors()[0];
    var id = type.getDeclaredField("bufferId");
    var queue = handler.getDeclaredField("toClean");
    var disposed = type.getDeclaredField("isDisposed");
    id.setAccessible(true);
    queue.setAccessible(true);
    disposed.setAccessible(true);
    var a = create.newInstance(null, "first", 12f, 64f, 20f, java.awt.Color.WHITE);
    var pending = (List<?>) queue.get(null);
    var release = type.getDeclaredMethod("finalize");
    release.setAccessible(true);
    release.invoke(a);
    if (!pending.equals(List.of(id.getInt(a)))) throw new AssertionError("LazyFont enqueue");
    var b = create.newInstance(null, "second", 12f, 64f, 20f, java.awt.Color.WHITE);
    if (id.getInt(a) == id.getInt(b) || !pending.isEmpty()) throw new AssertionError("LazyFont cleanup");
    type.getMethod("dispose").invoke(b);
    if (!disposed.getBoolean(b)) throw new AssertionError("LazyFont disposal");
  }

  public static void main(String[] args) throws Exception {
    var expected = box(false);
    var actual = box(true);
    if (!expected.equals(actual)) throw new AssertionError("BoxUtil CPU feature mismatch");
    System.out.println("Matching BoxUtil fields " + actual.size());
    atlas();
    font();
    var ids = java.nio.IntBuffer.allocate(4).position(1).limit(3);
    ModDevices.generate(ids);
    if (ids.get(1) <= 0 || ids.get(2) <= 0 || ids.get(1) == ids.get(2) || ids.position() != 1 || ids.limit() != 3
        || ids.array()[0] != 0 || ids.array()[3] != 0)
      throw new AssertionError("Texture allocation range");
    for (String name : List.of(BootGraphics.RESOURCES, BootGraphics.BATCH, ModDevices.BOX, ModDevices.BORDER,
        ModDevices.SHADERS, ModDevices.GRAPHICS_PLUGIN, ModDevices.SCREEN, ModDevices.CLOCK, ModDevices.APPRO,
        ModDevices.RADAR, ModDevices.TEXTURES, ModDevices.DATABASE, ModDevices.WRAPPER, ModDevices.HSI,
        ModDevices.CAMERA, CpuTextureHydro.LOGIC, ModDevices.TERRAIN)) {
      byte[] raw = read(name);
      byte[] out = BootGraphics.apply(name, raw);
      var cf = ClassFile.of();
      var model = cf.parse(out);
      if (name.equals(BootGraphics.RESOURCES)) {
        pluginOrder(out);
        continue;
      }
      if (name.equals(BootGraphics.BATCH)) continue; // PP still has to normalize dotted names.
      if (name.equals(ModDevices.CLOCK)) {
        byte[] campaign = CampaignModDevices.apply(BootCheck.class.getClassLoader(), name, raw);
        byte[] combined = ModDevices.apply(name, campaign, true);
        var clock = cf.parse(combined);
        var advance = clock.methods().stream()
            .filter(m -> m.methodName().equalsString("advance") && m.methodType().equalsString("(F)V"))
            .findFirst().orElseThrow().code().orElseThrow();
        if (!advance.elementStream().filter(Instruction.class::isInstance).map(e -> ((Instruction) e).opcode())
            .toList().equals(List.of(Opcode.RETURN))) throw new AssertionError("Campaign clock drawing restored");
        var constructor = clock.methods().stream()
            .filter(m -> m.methodName().equalsString("<init>") && m.methodType().equalsString("(Z)V"))
            .findFirst().orElseThrow().code().orElseThrow();
        if (constructor.elementStream().noneMatch(e -> e instanceof ConstantInstruction k
            && Integer.valueOf(768).equals(k.constantValue())) || constructor.elementStream()
            .anyMatch(e -> e instanceof InvokeInstruction i && i.owner().asInternalName().equals("org/lwjgl/opengl/Display")))
          throw new AssertionError("Campaign clock constructor lost its virtual height");
        new BootCheck().load(name, combined);
      }
      if (name.equals(ModDevices.BOX)) {
        var code = model.methods().stream()
            .filter(m -> m.methodName().equalsString("globalInitLater") && m.methodType().equalsString("()V"))
            .findFirst().orElseThrow().code().orElseThrow();
        if (!code.elementStream().filter(Instruction.class::isInstance).map(e -> ((Instruction) e).opcode()).toList()
            .equals(List.of(Opcode.RETURN)))
          throw new AssertionError("Late BoxUtil GPU initializer");
      }
      Class<?> type = new BootCheck().load(name, out);
      if (name.equals(ModDevices.BORDER)) border(type);
      if (name.equals(ModDevices.SHADERS)
          && !Integer.valueOf(0).equals(type.getMethod("loadShader", String.class, String.class).invoke(null,
              "uncompiled vertex", "uncompiled fragment")))
        throw new AssertionError("Unexpected program on the CPU");
      if (name.equals(ModDevices.GRAPHICS_PLUGIN)) {
        display(raw, out, "refresh", "processMessages()V", Opcode.NOP);
        type.getMethod("refresh").invoke(null);
      }
      if (name.equals(ModDevices.SCREEN))
        display(raw, out, "initScreenSize", "getPixelScaleFactor()F", Opcode.FCONST_1);
      System.out.println("Boot checked " + name);
    }
  }
}
