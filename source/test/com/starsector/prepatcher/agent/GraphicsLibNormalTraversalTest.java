package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.GraphicsLibPerSpriteNormalCache.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.function.BiFunction;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Real traversal, entry and PNG writer. Replace only the graphics context and settings. */
public final class GraphicsLibNormalTraversalTest {
  private static final String SOURCE = "test-hull.png";
  private static final String OUTPUT = "cache/shuttlepod___SHIP_normal.png";
  private static final Set<String> resident = new HashSet<>();
  private static int reads, loads, mipmaps, unloads, deletes, width, height;
  private static final Map<String, Integer> multiple = new LinkedHashMap<>();
  private static int pixel, scenario;
  private static float flatness = 1f;
  private static boolean failLoad;
  private static boolean preload, override, missingSource;
  public static boolean enabled = true;
  public static boolean enableNormal() {
    return true;
  }
  public static boolean autoGenNormals() {
    return true;
  }
  public static boolean optimizeNormals() {
    return false;
  }
  public static boolean preloadAllMaps() {
    return preload;
  }
  public static boolean loadMaterial() {
    return false;
  }
  public static boolean loadSurface() {
    return false;
  }
  public static float normalFlatness() {
    return flatness;
  }
  public static int glGetInteger(int key) {
    return 0;
  }
  public static int glGetTexLevelParameteri(int target, int level, int key) {
    return key == 4096 ? width : height;
  }
  public static void glBindTexture(int target, int texture) {}
  public static void glDeleteTextures(int texture) {
    deletes++;
  }
  public static void glGetTexImage(int target, int level, int format, int type, ByteBuffer out) {
    reads++;
    fill(out);
  }
  private static void fill(ByteBuffer out) {
    for (int i = 0; i < out.capacity(); i++) out.put(i, (byte) (i + pixel));
  }

  private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> call) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (proxy, method, args) -> call.apply(method.getName(), args)));
  }

  private static ShipHullSpecAPI hull(String id) {
    return stub(ShipHullSpecAPI.class, (method, args) -> switch (method) {
      case "getHullId", "getBaseHullId" -> id;
      case "getSpriteName" -> multiple.isEmpty() ? SOURCE : id + ".png";
      case "isDefaultDHull" -> false;
      case "hasTag" -> override && args[0].equals("graphicslib_autogen_override");
      default -> null;
    });
  }

  private static SettingsAPI settings(Path dir) {
    var lib = stub(ModSpecAPI.class, (method, args) -> method.equals("getPath") ? dir.toString() : "shaderLib");
    var mods = stub(ModManagerAPI.class, (method, args) -> method.equals("getModSpec") ? lib : List.of(lib));
    var sprite = stub(SpriteAPI.class, (method, args) -> switch (method) {
      case "getHeight" -> 5f;
      case "getWidth" -> 3f;
      case "getTextureWidth" -> 3f / width;
      case "getTextureHeight" -> 5f / height;
      case "getTextureId" -> 5;
      case "bindTexture" -> null;
      default -> throw new AssertionError(method);
    });
    return stub(SettingsAPI.class, (method, args) -> switch (method) {
      case "getModManager" -> mods;
      case "getGameVersion" -> "test";
      case "getHullSpec" -> hull((String) args[0]);
      case "getSpriteKeys", "getActuallyAllWeaponSpecs" -> List.of();
      case "getAllShipHullSpecs" -> multiple.isEmpty() ? List.of(hull("shuttlepod"), hull("alias"))
          : multiple.keySet().stream().map(s -> hull(s.substring(0, 1))).toList();
      case "getSprite" -> {
        if (multiple.containsKey(args[0])) {
          pixel = multiple.get(args[0]);
          yield sprite;
        }
        if ((!missingSource && SOURCE.equals(args[0])) || resident.contains(args[0])) yield sprite;
        if ("null".equals(fault)) yield null;
        yield stub(SpriteAPI.class, new BiFunction<String, Object[], Object>() {
          int queried;
          @Override
          public Object apply(String method, Object[] unused) {
            if (!method.equals("getHeight") || ++queried != 1)
              throw new AssertionError("extra empty wrapper read " + method);
            return "fraction".equals(fault) ? 0.75f : 0f;
          }
        });
      }
      case "fileExistsInCommon" -> false;
      case "writeTextFileToCommon", "loadJSON" -> null;
      case "forceMipmapsFor" -> {
        mipmaps++;
        if ("mipmap".equals(fault)) throw new RuntimeException("mipmap allocation");
        var nested = onForce;
        onForce = null;
        if (nested != null) nested.run();
        yield null;
      }
      case "loadTexture" -> {
        loads++;
        if (failLoad) {
          failLoad = false;
          throw new RuntimeException("temporary upload error");
        }
        resident.add((String) args[0]);
        yield null;
      }
      case "unloadTexture" -> {
        unloads++;
        resident.remove(args[0]);
        yield null;
      }
      default -> throw new AssertionError(method);
    });
  }

  private static Object field(Class<?> owner, String name) throws Exception {
    var field = owner.getDeclaredField(name);
    field.setAccessible(true);
    return field.get(null);
  }

  private static void require(boolean valid, String message) {
    if (!valid) throw new AssertionError(message + " reads=" + reads + " loads=" + loads + " unloads=" + unloads
        + " deletes=" + deletes + " mipmaps=" + mipmaps);
  }

  // Define the optional FR types in a disposable loader. They must never shadow the real FR on the test classpath.
  public static class Carrier {}
  public static String ddsMode;
  public static int ddsBytes;
  public static class Upload {
    private boolean observed;

    public static Upload capture(Object carrier, int id) {
      return id == 5 ? new Upload() : null;
    }
    public boolean matches(int id, int w, int h, int tw, int th) {
      return id == 5 && w == 3 && h == 5 && tw == 4 && th == 8;
    }
    public boolean pending() {
      return !observed && !"bound".equals(ddsMode);
    }
    public static String decoder() {
      return switch (ddsMode) {
        case "unknown" -> null;
        case "driver" -> "other";
        default -> "test";
      };
    }
    public byte[] content(byte[] scratch) throws Exception {
      if ("missing".equals(ddsMode)) return null;
      return java.security.MessageDigest.getInstance("SHA-256").digest(new byte[]{(byte) ddsBytes});
    }
    public void observe() {
      observed = true;
    }
    public byte[] uploaded() throws Exception {
      return observed && !"unconfirmed".equals(ddsMode) ? content(null) : null;
    }
  }

  private static final class Rendering extends ClassLoader {
    Class<?> alias(Class<?> source, String name) throws Exception {
      String from = Type.getInternalName(source);
      var node = new ClassNode();
      new org.objectweb.asm.ClassReader(from).accept(new org.objectweb.asm.commons.ClassRemapper(node,
          new org.objectweb.asm.commons.Remapper(org.objectweb.asm.Opcodes.ASM9) {
            public String map(String n) {
              return from.equals(n) ? name : n;
            }
          }), 0);
      node.nestHostClass = null;
      node.innerClasses.clear();
      var bytes = writeClass(node);
      return defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
    }
  }

  private static void dds(byte[] target, Path jar, Path dir, Map<String, com.fs.graphics.Texture> textures)
      throws Exception {
    Path index = dir.resolve("cache/prepatcher-normal-content.bin"), output = dir.resolve(OUTPUT);
    Files.deleteIfExists(index);
    Files.deleteIfExists(output);
    var fr = new Rendering();
    fr.alias(Upload.class, "com/genir/renderer/bridge/context/DeferredDDS");
    var carrier = fr.alias(Carrier.class, NormalTextureCapture.DATA).getConstructor().newInstance();
    byte[] original = null, previousIndex = null;
    width = 4;
    height = 8;
    pixel = ddsBytes = 0;
    override = missingSource = false;
    textures.remove(OUTPUT);
    try {
      for (String mode : List.of("legacy", "learn", "warm", "unknown", "driver", "bound", "all", "missing",
          "unconfirmed", "retry", "tamper", "change", "again", "revoke")) {
        ddsMode = mode;
        preload = mode.equals("all");
        reads = loads = unloads = deletes = mipmaps = 0;
        resident.clear();
        var texture = new com.fs.graphics.Texture(3553, 5, SOURCE);
        texture.setWidth(3);
        texture.setHeight(5);
        texture.setTextureWidth(width);
        texture.setTextureHeight(height);
        textures.put(SOURCE, texture);
        if (mode.equals("unconfirmed")) ddsBytes++;
        if (mode.equals("change")) {
          ddsBytes++;
          pixel += 57;
        }
        if (mode.equals("tamper")) {
          var bytes = Files.readAllBytes(output);
          var stamp = Files.getLastModifiedTime(output);
          bytes[bytes.length - 8]++;
          Files.write(output, bytes);
          Files.setLastModifiedTime(output, stamp);
        }
        StarsectorPrepatcherDocuments.begin(2);
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}) {
          Class<?> data() {
            return defineClass(TARGET.replace('/', '.'), target, 0, target.length);
          }
        }) {
          if (!mode.equals("legacy")) StarsectorPrepatcherTextureSources.commit(texture, carrier);
          if (mode.equals("revoke")) onForce = () -> StarsectorPrepatcherTextureSources.commit(texture, carrier);
          loader.data().getMethod("autoGenMissingNormalMaps").invoke(null);
          boolean hot = Set.of("warm", "all", "again", "revoke").contains(mode);
          boolean ordinary = Set.of("legacy", "unknown", "bound", "missing", "unconfirmed", "revoke").contains(mode);
          require(reads == (hot ? 0 : 1) && loads == (ordinary || preload ? 1 : 0) && deletes == (ordinary ? 1 : 0),
              "DDS " + mode);
          var bytes = Files.readAllBytes(output);
          if (mode.equals("legacy")) original = bytes;
          require(Arrays.equals(bytes, original) == (pixel == 0), "DDS output " + mode);
          byte[] saved = Files.readAllBytes(index);
          if (mode.equals("legacy")) require(saved.length == 64, "legacy index");
          if (mode.equals("learn")) require(saved.length == 128, "learned index");
          if (Set.of("warm", "unknown", "bound", "all", "missing", "unconfirmed", "again", "revoke").contains(mode))
            require(Arrays.equals(previousIndex, saved), "DDS unexpected publication " + mode);
          previousIndex = saved;
        } finally {
          StarsectorPrepatcherDocuments.end();
          onForce = null;
        }
      }
    } finally {
      resident.clear();
      textures.remove(SOURCE);
      Files.deleteIfExists(index);
      Files.deleteIfExists(output);
      ddsMode = null;
      pixel = 0;
      preload = false;
    }
  }

  private static void incremental(byte[] target, Path jar, Path dir, Map<String, com.fs.graphics.Texture> textures)
      throws Exception {
    Path low = Files.createDirectories(dir.resolve("low"));
    Path high = Files.createDirectories(dir.resolve("high"));
    var winner = new LinkedHashMap<String, Path>();
    for (String id : List.of("a", "b", "c")) winner.put(id, Files.write(high.resolve(id), new byte[]{2}));
    Files.write(low.resolve("b"), new byte[]{4});
    Files.write(low.resolve("c"), new byte[]{2});
    width = 3;
    height = 5;
    override = missingSource = preload = false;
    try {
      for (String expected : List.of("abc", "d", "b", "", "b", "", "", "b", "c", "abcd", "")) {
        int step = scenario++;
        if (step == 1) winner.put("d", Files.write(high.resolve("d"), new byte[]{6}));
        if (step == 2) {
          var file = high.resolve("b");
          var mtime = Files.getLastModifiedTime(file);
          Files.write(file, new byte[]{9});
          Files.setLastModifiedTime(file, mtime);
        }
        if (step == 3) Files.write(low.resolve("b"), new byte[]{7});
        if (step == 4) winner.put("b", low.resolve("b"));
        if (step == 5) winner.put("c", low.resolve("c"));
        if (step == 8) Files.delete(dir.resolve("cache/c___SHIP_normal.png"));
        if (step == 9) flatness = 2f;
        StarsectorPrepatcherDocuments.begin(2);
        resident.clear();
        reads = loads = unloads = 0;
        var untouched = new HashMap<Path, byte[]>();
        for (var entry : winner.entrySet()) {
          String id = entry.getKey();
          String path = id + ".png";
          pixel = Files.readAllBytes(entry.getValue())[0];
          multiple.put(path, pixel);
          var texture = new com.fs.graphics.Texture(3553, 5, path);
          texture.setWidth(width);
          texture.setHeight(height);
          texture.setTextureWidth(width);
          texture.setTextureHeight(height);
          textures.put(path, texture);
          var buffer = ByteBuffer.allocateDirect(width * height * 4);
          fill(buffer);
          StarsectorPrepatcherTextureSources.capture(texture, buffer);
          if (!expected.contains(id)) {
            var output = dir.resolve("cache/" + id + "___SHIP_normal.png");
            untouched.put(output, Files.readAllBytes(output));
            Files.setLastModifiedTime(output, java.nio.file.attribute.FileTime.fromMillis(5000));
          }
        }
        if (step == 6) Files.write(low.resolve("b"), new byte[]{11});
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}) {
          Class<?> data() {
            return defineClass(TARGET.replace('/', '.'), target, 0, target.length);
          }
        }) {
          var data = loader.data();
          data.getMethod("autoGenMissingNormalMaps").invoke(null);
          require(reads == expected.length() && loads == 0 && unloads == 0, "incremental step " + step);
          for (var old : untouched.entrySet())
            require(
                Arrays.equals(old.getValue(), Files.readAllBytes(old.getKey()))
                    && Files.getLastModifiedTime(old.getKey()).toMillis() == 5000,
                "unexpected rewrite " + old.getKey());
        } finally {
          StarsectorPrepatcherDocuments.end();
        }
      }
    } finally {
      flatness = 1f;
      scenario = 0;
      textures.keySet().removeAll(multiple.keySet());
      multiple.clear();
    }
  }

  private static String fault;
  private static Runnable onForce;
  public static boolean write(java.lang.invoke.MethodHandle writer, java.awt.image.RenderedImage image, String format,
      Object file, Object call) throws Throwable {
    if ("false".equals(fault)) return false;
    if ("throw".equals(fault)) throw new java.io.IOException("no writer");
    boolean result = StarsectorPrepatcherNormalCache.save(writer, image, format, file, call);
    if ("replace".equals(fault)) {
      var replacement = new java.awt.image.BufferedImage(3, 5, java.awt.image.BufferedImage.TYPE_4BYTE_ABGR);
      javax.imageio.ImageIO.write(replacement, "png", (java.io.File) file);
    }
    return result;
  }

  private static void cases(byte[] target, Path jar, Path dir, Map<String, com.fs.graphics.Texture> textures)
      throws Exception {
    var output = dir.resolve(OUTPUT);
    var index = dir.resolve("cache/prepatcher-normal-content.bin");
    override = missingSource = false;
    pixel = 23;
    width = 3;
    height = 5;
    long size = 80;
    var mutable = readClass(target);
    for (var method : mutable.methods) for (var n : method.instructions) {
      if (n instanceof MethodInsnNode m && m.owner.equals(Type.getInternalName(StarsectorPrepatcherNormalCache.class))
          && m.name.equals("save")) {
        m.setOpcode(org.objectweb.asm.Opcodes.INVOKESTATIC);
        m.name = "write";
        m.owner = Type.getInternalName(GraphicsLibNormalTraversalTest.class);
      }
    }
    var injected = writeClass(mutable);
    for (String mode : List.of("clean", "null", "fraction", "all", "resident", "noSource", "false", "throw", "replace",
        "tamper", "delete", "nested", "earlyFR", "lateFR", "mipmap")) {
      Files.deleteIfExists(output);
      Files.deleteIfExists(index);
      Files.deleteIfExists(dir.resolve("cache/foreign___SHIP_normal.png"));
      reads = loads = unloads = deletes = mipmaps = 0;
      preload = mode.equals("all");
      fault = mode;
      resident.clear();
      var texture = new com.fs.graphics.Texture(3553, 5, SOURCE);
      texture.setWidth(width);
      texture.setHeight(height);
      texture.setTextureWidth(width);
      texture.setTextureHeight(height);
      textures.put(SOURCE, texture);
      if (mode.equals("resident")) {
        textures.put(OUTPUT, texture);
        resident.add(OUTPUT);
      } else textures.remove(OUTPUT);
      StarsectorPrepatcherDocuments.begin(2);
      ByteBuffer pixels = ByteBuffer.allocateDirect(width * height * 4);
      fill(pixels);
      if (!mode.equals("noSource")) StarsectorPrepatcherTextureSources.capture(texture, pixels);
      byte[] active = Set.of("false", "throw", "replace").contains(mode) ? injected : target;
      try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}) {
        Class<?> data() {
          return defineClass(TARGET.replace('/', '.'), active, 0, active.length);
        }
      }) {
        var data = loader.data();
        if (mode.equals("nested")) onForce = () -> {
          try {
            var kind = loader.loadClass(data.getName() + "$ObjectType");
            var result = data.getMethod("autoGenNormalMap", String.class, String.class, kind, int.class).invoke(null,
                SOURCE, "foreign", kind.getField("SHIP").get(null), 0);
            require(result != null, "direct callback received deferred result");
          } catch (Exception failure) {
            throw new AssertionError(failure);
          }
        };
        if (mode.equals("tamper") || mode.equals("delete")) onForce = () -> {
          try {
            if (mode.equals("delete")) Files.delete(output);
            else {
              var time = Files.getLastModifiedTime(output);
              byte[] forged = Files.readAllBytes(output);
              forged[forged.length - 8]++;
              Files.write(output, forged);
              Files.setLastModifiedTime(output, time);
            }
          } catch (Exception failure) {
            throw new AssertionError(failure);
          }
        };
        data.getMethod("autoGenMissingNormalMaps").invoke(null);
        var entry = ((Map<?, ?>) field(data, "normalSpriteNameToEntry")).get(SOURCE);
        if (mode.equals("throw") || mode.equals("mipmap")) {
          require(entry == null && loads == 0 && reads == 2, mode);
          if (mode.equals("throw")) require(!Files.exists(index), "throw was recorded");
          continue;
        }
        require(entry != null && entry.getClass().getField("vramSize").getLong(entry) == size, mode);
        var type = entry.getClass();
        boolean foreign = mode.equals("nested");
        boolean replaced = mode.equals("resident");
        boolean fallback = Set.of("noSource", "false", "replace", "tamper", "delete").contains(mode);
        require(loads == (foreign || fallback || replaced || preload ? 1 : 0) && reads == (foreign ? 2 : 1)
            && mipmaps == reads && unloads == (replaced ? 2 : fallback ? 1 : 0) && deletes == unloads
            && type.getField("loaded").getBoolean(entry) == preload
            && (long) field(data, "vramUsageBytes") == (foreign || preload ? size : replaced ? -size : 0), mode);
        if (mode.equals("false") || mode.equals("replace")) require(!Files.exists(index), "bad write indexed");
        else require(Files.size(index) == (foreign ? 128 : 64), "bad ticket publication");
        if (mode.equals("earlyFR") || mode.equals("lateFR")) {
          boolean early = mode.equals("earlyFR");
          var force = data.getMethod("unloadAndPreloadTextures", Collection.class);
          failLoad = early;
          if (!early) StarsectorPrepatcherDocuments.end();
          force.invoke(null, new Object[]{null});
          StarsectorPrepatcherDocuments.end();
          force.invoke(null, new Object[]{null});
          require(type.getField("validToLoad").getBoolean(entry) == !early
              && type.getField("loaded").getBoolean(entry) == !early && loads == 1, mode);
        }
      } finally {
        StarsectorPrepatcherDocuments.end();
        fault = null;
        onForce = null;
        failLoad = false;
      }
    }
  }

  private static void warmBoundary(byte[] target, Path jar, Path dir, Map<String, com.fs.graphics.Texture> textures)
      throws Exception {
    var output = dir.resolve(OUTPUT);
    Files.deleteIfExists(output);
    pixel = 29;
    for (String mode : List.of("prime", "intact", "delete", "tamper", "throw", "badBefore", "source", "end",
        "preload")) {
      reads = loads = unloads = deletes = mipmaps = 0;
      preload = false;
      resident.clear();
      var texture = new com.fs.graphics.Texture(3553, 5, SOURCE);
      texture.setWidth(width);
      texture.setHeight(height);
      texture.setTextureWidth(width);
      texture.setTextureHeight(height);
      textures.put(SOURCE, texture);
      textures.remove(OUTPUT);
      StarsectorPrepatcherDocuments.begin(2);
      ByteBuffer pixels = ByteBuffer.allocateDirect(width * height * 4);
      fill(pixels);
      StarsectorPrepatcherTextureSources.capture(texture, pixels);
      if (mode.equals("badBefore")) Files.write(output, new byte[]{9});
      onForce = () -> {
        require(reads == (mode.equals("prime") || mode.equals("badBefore") ? 1 : 0), mode + " first mipmap");
        try {
          switch (mode) {
            case "delete" -> {
              Files.delete(output);
              failLoad = true;
            }
            case "tamper" -> {
              var time = Files.getLastModifiedTime(output);
              byte[] forged = Files.readAllBytes(output);
              forged[forged.length - 8]++;
              Files.write(output, forged);
              Files.setLastModifiedTime(output, time);
              failLoad = true;
            }
            case "throw" -> throw new RuntimeException("transient warm mipmap failure");
            case "source" -> textures.remove(SOURCE);
            case "end" -> StarsectorPrepatcherDocuments.end();
            case "preload" -> preload = true;
          }
        } catch (java.io.IOException e) {
          throw new AssertionError(e);
        }
      };
      try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}) {
        Class<?> data() {
          return defineClass(TARGET.replace('/', '.'), target, 0, target.length);
        }
      }) {
        var data = loader.data();
        data.getMethod("autoGenMissingNormalMaps").invoke(null);
        var entry = ((Map<?, ?>) field(data, "normalSpriteNameToEntry")).get(SOURCE);
        boolean retry = Set.of("delete", "tamper", "throw").contains(mode);
        boolean generated = retry || mode.equals("prime") || mode.equals("badBefore");
        boolean ordinary = Set.of("delete", "tamper", "source", "end", "preload").contains(mode);
        require(entry != null && entry.getClass().getField("loaded").getBoolean(entry) == preload
            && entry.getClass().getField("validToLoad").getBoolean(entry) && reads == (generated ? 1 : 0)
            && loads == (ordinary ? 1 : 0) && mipmaps == (retry ? 2 : 1)
            && unloads == (ordinary && !retry && !preload ? 1 : 0) && deletes == unloads && onForce == null
            && !failLoad, mode + " warm callback");
      } finally {
        StarsectorPrepatcherDocuments.end();
        preload = false;
        onForce = null;
        failLoad = false;
      }
    }
  }

  // A title-screen ship can request a previously unseen weapon mount after startup.
  private static void lateTurret(Class<?> data, Class<?> kind, Path dir, int frame) throws Exception {
    var method = data.getMethod("autoGenNormalMap", String.class, String.class, kind, int.class);
    var turret = kind.getField("TURRET").get(null);
    var name = "mininglaser__PRV_HIGH__HARDPOINT";
    var file = dir.resolve("cache/" + name + "___TURRET" + frame + "_normal.png");
    var index = dir.resolve("cache/prepatcher-normal-content.bin");
    require(!Files.exists(file), "unexpected turret before direct generation");
    long before = Files.size(index);
    int startReads = reads, startLoads = loads;
    for (int request = 1; request <= 2; request++) {
      resident.clear();
      var result = method.invoke(null, SOURCE, name, turret, frame);
      require(
          result != null && Files.isRegularFile(file) && resident.contains("cache/" + file.getFileName())
              && reads == startReads + request && loads == startLoads + request && Files.size(index) == before + 64,
          "late turret request " + request);
    }
  }

  static void check(byte[] bytes, Path jar) throws Exception {
    var lookup = NormalTextureCapture.lookup(GraphicsLibNormalTraversalTest.class.getClassLoader());
    var owner = lookup.getDeclaringClass();
    var field =
        Arrays.stream(owner.getDeclaredFields()).filter(f -> f.getType() == Map.class).findFirst().orElseThrow();
    field.setAccessible(true);
    @SuppressWarnings("unchecked")
    var textures = (Map<String, com.fs.graphics.Texture>) field.get(null);
    var node = readClass(bytes);
    String stub = Type.getInternalName(GraphicsLibNormalTraversalTest.class);
    String options = "org/dark/shaders/util/GraphicsLibSettings";
    for (var method : node.methods) {
      for (var insn : method.instructions) {
        if (insn instanceof MethodInsnNode m
            && (m.owner.equals(options) || m.owner.equals(GraphicsLibPerSpriteNormalCacheTest.LWJGL)
                || m.owner.equals(GraphicsLibPerSpriteNormalCacheTest.FR)))
          m.owner = stub;
        if (insn instanceof FieldInsnNode f && f.owner.equals("org/dark/shaders/util/ShaderLib")
            && f.name.equals("enabled"))
          f.owner = stub;
        if (insn instanceof LdcInsnNode l && Type.getObjectType(options).equals(l.cst))
          l.cst = Type.getObjectType(stub);
      }
    }
    var dir = Files.createTempDirectory("normal-test");
    try {
      Global.setSettings(settings(dir));
      Files.write(dir.resolve(SOURCE), new byte[]{1, 2, 3});
      var target = writeClass(node);
      dds(target, jar, dir, textures);
      incremental(target, jar, dir, textures);
      cases(target, jar, dir, textures);
      warmBoundary(target, jar, dir, textures);
      GraphicsLibPreloadTest.check(target, jar);
      for (boolean padded : new boolean[]{true, false}) {
        override = padded;
        width = padded ? 4 : 3;
        height = padded ? 8 : 5;
        long size = Math.round(16.0 * width * height / 3.0);
        Files.deleteIfExists(dir.resolve(OUTPUT));
        for (String mode : List.of("cold", "warm", "all", "resident", "unavailable", "padding", "deferred",
            "changedPath", "damaged", "changed", "manual")) {
          reads = loads = unloads = deletes = mipmaps = 0;
          resident.clear();
          missingSource = mode.equals("unavailable");
          preload = mode.equals("all");
          boolean loaded = mode.equals("resident");
          boolean generate = mode.equals("cold") || mode.equals("damaged") || mode.equals("changed");
          boolean delayed = mode.equals("deferred");
          boolean ordinary = missingSource || delayed;
          pixel = mode.equals("changed") ? 1 : 0;
          var texture = new com.fs.graphics.Texture(3553, 5, SOURCE);
          texture.setWidth(3);
          texture.setHeight(5);
          texture.setTextureWidth(width);
          texture.setTextureHeight(height);
          texture.setDeferred(delayed);
          textures.put(SOURCE, texture);
          if (loaded || missingSource) textures.put(OUTPUT, texture);
          else textures.remove(OUTPUT);
          var buffer = ByteBuffer.allocateDirect(width * height * 4);
          fill(buffer);
          if (padded && mode.equals("padding")) buffer.put(14, (byte) 64);
          if (mode.equals("changedPath"))
            Files.setLastModifiedTime(dir.resolve(SOURCE), java.nio.file.attribute.FileTime.fromMillis(5));
          StarsectorPrepatcherDocuments.begin(2);
          if (padded) StarsectorPrepatcherTextureSources.capture(texture, buffer);
          else {
            var carrier = new Object();
            StarsectorPrepatcherTextureSources.decoded(carrier, buffer, 3, 5, true);
            StarsectorPrepatcherTextureSources.commit(texture, carrier);
          }
          require(buffer.position() == 0 && buffer.limit() == width * height * 4, "buffer consumed");
          if (mode.equals("changed")) {
            var source = dir.resolve(SOURCE);
            var modified = Files.getLastModifiedTime(source);
            Files.write(source, new byte[]{(byte) width, 2, 3});
            Files.setLastModifiedTime(source, modified);
          }
          if (loaded) resident.add(OUTPUT);
          if (mode.equals("damaged")) Files.write(dir.resolve(OUTPUT), new byte[]{9});
          try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}) {
            Class<?> textureData() {
              return defineClass(TARGET.replace('/', '.'), target, 0, target.length);
            }
          }) {
            var data = loader.textureData();
            @SuppressWarnings("unchecked")
            var keys = (Map<String, Object>) field(data, "normalKeyToEntry");
            if (mode.equals("manual")) {
              var manual = loader
                  .loadClass("org.dark.shaders.util.TextureEntry").getConstructor(SpriteAPI.class, String.class,
                      float.class, boolean.class, boolean.class, boolean.class, boolean.class)
                  .newInstance(null, "manual.png", 0.5f, false, true, false, false);
              keys.put("shuttlepod$$$ship", manual);
              data.getMethod("autoGenMissingNormalMaps").invoke(null);
              require(keys.get("alias$$$ship") == manual && reads == 0 && loads == 0 && mipmaps == 0, "manual alias");
              continue;
            }
            data.getMethod("autoGenMissingNormalMaps").invoke(null);
            var byName = (Map<?, ?>) field(data, "normalSpriteNameToEntry");
            var entry = byName.get(SOURCE);
            require(keys.size() == 2 && entry != null && keys.values().stream().allMatch(e -> e == entry)
                && field(data, "mnsSpritePathSet").equals(Set.of(OUTPUT)), "key and sprite aliases");
            var type = entry.getClass();
            require(type.getField("spriteName").get(entry).equals(OUTPUT)
                && type.getField("magnitude").getFloat(entry) == 1f
                && type.getField("autoGen").getBoolean(entry) != override
                && type.getField("alwaysPreload").getBoolean(entry) && type.getField("validToLoad").getBoolean(entry)
                && type.getField("loaded").getBoolean(entry) == preload
                && (type.getField("sprite").get(entry) != null) == preload
                && type.getField("vramSize").getLong(entry) == size
                && (long) field(data, "vramUsageBytes") == (preload ? size : loaded ? -size : 0), mode + " entry");
            require(
                reads == (generate || delayed ? 1 : 0) && loads == (ordinary || preload ? 1 : 0)
                    && unloads == (ordinary || loaded ? 1 : 0) && deletes == unloads && mipmaps == (loaded ? 0 : 1),
                mode);
            if (mode.equals("warm")) {
              data.getMethod("unloadAndPreloadTextures", Collection.class).invoke(null, new Object[]{null});
              require(loads == 1 && type.getField("loaded").getBoolean(entry)
                  && (long) field(data, "vramUsageBytes") == size, "forced preload");
              resident.clear();
              var kind = loader.loadClass(data.getName() + "$ObjectType");
              var direct = data.getMethod("autoGenNormalMap", String.class, String.class, kind, int.class);
              var ship = kind.getField("SHIP").get(null);
              var index = dir.resolve("cache/prepatcher-normal-content.bin");
              long bytesBefore = Files.size(index);
              var previous = Files.readAllBytes(dir.resolve(OUTPUT));
              require(direct.invoke(null, SOURCE, "shuttlepod", ship, 0) != null && loads == 2 && reads == 1
                  && Files.size(index) == bytesBefore, "direct generation");
              // Same Texture and GL name, changed content after the traversal but before initMain returns.
              if (!padded) resident.clear();
              pixel += 37;
              require(direct.invoke(null, SOURCE, "shuttlepod", ship, 0) != null && loads == 3 && reads == 2
                  && unloads == (padded ? 1 : 0) && deletes == unloads && Files.size(index) == bytesBefore + 64
                  && !Arrays.equals(previous, Files.readAllBytes(dir.resolve(OUTPUT))), "changed live pixels");
              pixel -= 37;
              resident.clear();
              require(direct.invoke(null, SOURCE, "shuttlepod", ship, 0) != null && loads == 4 && reads == 3
                  && Files.size(index) == bytesBefore + 128
                  && Arrays.equals(previous, Files.readAllBytes(dir.resolve(OUTPUT))), "restored live pixels");
              resident.clear();
              StarsectorPrepatcherDocuments.end();
              require(field(StarsectorPrepatcherDocuments.class, "active") == null, "startup leaked");
              require(field(StarsectorPrepatcherNormalCache.class, "entries") == null, "index retained");
              bytesBefore = Files.size(index);
              int startReads = reads, startLoads = loads;
              require(direct.invoke(null, SOURCE, "shuttlepod", ship, 0) != null && reads == startReads + 1
                  && loads == startLoads + 1 && Files.size(index) == bytesBefore, "post-start hit");
              pixel++;
              resident.clear();
              require(direct.invoke(null, SOURCE, "shuttlepod", ship, 0) != null && reads == startReads + 2
                  && loads == startLoads + 2 && Files.size(index) == bytesBefore + 64, "post-start miss");
              pixel--;
              resident.clear();
              require(direct.invoke(null, SOURCE, "shuttlepod", ship, 0) != null && reads == startReads + 3
                  && loads == startLoads + 3 && Files.size(index) == bytesBefore + 128, "post-start restore");
              failLoad = true;
              resident.clear();
              require(direct.invoke(null, SOURCE, "shuttlepod", ship, 0) != null && reads == startReads + 5
                  && loads == startLoads + 5 && Files.size(index) == bytesBefore + 192, "post-start upload error");
              missingSource = true;
              resident.clear();
              require(
                  direct.invoke(null, SOURCE, "shuttlepod", ship, 0) == null && reads == startReads + 5
                      && loads == startLoads + 5 && Files.size(index) == bytesBefore + 192,
                  "post-start missing source");
              missingSource = false;
              failLoad = false;
              lateTurret(data, kind, dir, padded ? 1 : 0);
            }
          } finally {
            StarsectorPrepatcherDocuments.end();
          }
        }
      }
    } finally {
      textures.remove(SOURCE);
      textures.remove(OUTPUT);
      Global.setSettings(null);
      try (var paths = Files.walk(dir)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
      }
    }
  }
}
