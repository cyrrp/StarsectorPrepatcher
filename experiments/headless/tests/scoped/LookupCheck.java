package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.compat.ScopedLookup;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.loading.LoadingUtils;
import com.fs.util.C;
import data.scripts.SCVE_Utils;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.*;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.magiclib.util.api.OtherUtils;
import org.magiclib.util.internal.AssignHullSkinSourceMod;

final class LookupAgent {
  public static void premain(String mode, Instrumentation inst) {
    boolean indexed = mode.equals("indexed");
    InitPaths.register(inst, indexed ? ScopedLookup.class.describeConstable().orElseThrow() : null,
        Boolean.getBoolean("controlMounts"), Boolean.getBoolean("mountOwners"), true);
    if (indexed) ScopedLookup.register(inst, Boolean.getBoolean("suffixMisses"));
  }
}

final class LookupCheck {
  private static final List<ModSpecAPI> mods = new ArrayList<>();
  private static final List<ShipHullSpecAPI> hulls = new ArrayList<>();
  private static final Map<String, String> suffix = new HashMap<>();
  private static final C vfs = C.Object();
  private static MethodHandle text;
  private static int attempts, digest, valid;
  private static final String SKINS = "data/hulls/skins/";

  interface Body {
    Object call(String method, Object[] args) throws Throwable;
  }
  private static <T> T mock(Class<T> type, Body body) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (p, method, args) -> body.call(method.getName(), args)));
  }

  private static Object read(String method, String path, String id) throws Throwable {
    attempts++;
    digest = 31 * digest + Objects.hash(path, id);
    synchronized (vfs) {
      LoadingUtils.õ00000(suffix.get(id));
      try {
        Object result = method.equals("loadJSON") ? LoadingUtils.ô00000(path) : (String) text.invokeExact(path);
        valid++;
        digest = 31 * digest + result.toString().hashCode();
        return result;
      } finally {
        LoadingUtils.õ00000(null);
      }
    }
  }

  private static SettingsAPI settings() {
    var manager = mock(ModManagerAPI.class, (method, args) -> {
      if (method.equals("getEnabledModsCopy")) return List.copyOf(mods);
      throw new AssertionError(method);
    });
    var variant = mock(ShipVariantAPI.class, (method, args) -> {
      if (method.equals("isStation")) return false;
      throw new AssertionError(method);
    });
    return mock(SettingsAPI.class, (method, args) -> switch (method) {
      case "getModManager" -> manager;
      case "getMergedSpreadsheetDataForMod" -> new JSONArray();
      case "getAllShipHullSpecs" -> hulls;
      case "getVariant" -> variant;
      case "getString" -> "Common";
      case "loadText", "loadJSON" -> read(method, (String) args[0], (String) args[1]);
      default -> throw new AssertionError(method);
    });
  }

  private static ShipHullSpecAPI hull(String id) {
    return mock(ShipHullSpecAPI.class, (method, args) -> switch (method) {
      case "getHullId" -> id;
      case "getBaseHullId" -> "base";
      case "getManufacturer" -> "Different";
      case "getShipFilePath" -> SKINS + id + ".skin";
      case "getHints" -> EnumSet.noneOf(ShipHullSpecAPI.ShipTypeHints.class);
      case "getHullSize" -> ShipAPI.HullSize.CRUISER;
      case "isBaseHull", "isDefaultDHull" -> false;
      default -> throw new AssertionError(method);
    });
  }

  // Only the disposable lab mounts are normally indexed. Supply the same case rules
  // for the small subset under test without modifying or remounting any real mod.
  private static void mount(String id, Path root, Collection<String> names) throws Exception {
    String base = root.toString();
    suffix.put(id, root.getFileName().toString());
    mods.add(mock(ModSpecAPI.class, (method, args) -> switch (method) {
      case "getId" -> id;
      case "isUtility" -> false;
      default -> throw new AssertionError(method);
    }));
    vfs.o00000(base, true, null);
    var entries = new HashMap<String, String>();
    entries.put("data", "data");
    Path dir = root.resolve(SKINS);
    if (Files.isDirectory(dir)) try (var files = Files.list(dir)) {
      for (var file : files.toList()) {
        String filename = file.getFileName().toString();
        if (!filename.endsWith(".skin")) continue;
        String path = SKINS + filename;
        entries.merge(path.toLowerCase(Locale.ROOT), path, (a, b) -> "");
        names.add(filename.substring(0, filename.length() - 5));
      }
    }
    MountIndex.install(base, entries);
  }

  private static String source(String name) {
    var result = AssignHullSkinSourceMod.INSTANCE.getSourceModFromSkin(name);
    return result == null ? "-" : result.getId();
  }

  private static void suffix(boolean expected) {
    var before = List.copyOf(vfs.Ô00000());
    if (OtherUtils.doesFileExist(Global.getSettings(), SKINS + "suffix.skin", "id-tail") != expected
        || !before.equals(vfs.Ô00000()) || C.o00000)
      throw new AssertionError("Wrong live suffix selection");
  }

  private static void liveSuffixes() {
    var roots = vfs.Ô00000();
    var provider = roots.get(1);
    for (int i = 0; i < 20; i++) roots.add(new C.Oo(C.o.Ô00000, "extra-" + i));
    var changed = roots.getLast();
    provider.Object = "gone";
    suffix(false);
    suffix(false);
    changed.Object = "other-tail";
    suffix(true);
    changed.Ô00000 = true;
    C.o00000 = true;
    suffix(false);
    suffix(true);
    changed.o00000 = C.o.o00000;
    suffix(false);
    changed.o00000 = C.o.Ô00000;
    Collections.swap(roots, 0, roots.size() - 1);
    suffix(true);
    roots.set(0, new C.Oo(C.o.Ô00000, "extra-0"));
    suffix(false);
    roots.add(changed);
    roots.add(changed);
    suffix(true);
    roots.removeLast();
    suffix(true);
  }

  private static void fixture() throws Exception {
    for (String root : List.of("tail", "other-tail", "last")) {
      Path dir = Files.createDirectories(Path.of(root, SKINS));
      Files.writeString(dir.resolve("Mixed.skin"), "{source:'" + root + "'}");
      if (!root.equals("last")) Files.writeString(dir.resolve("broken.skin"), "{");
      if (root.equals("other-tail")) Files.writeString(dir.resolve("suffix.skin"), "{}");
      mount("id-" + root, Path.of(root), new HashSet<>());
    }
    // RC10 uses endsWith, so looking up id-tail sees other-tail before tail.
    if (!source("mixed").equals("id-tail") || !source("suffix").equals("id-tail") || !source("absent").equals("-")
        || !source("broken").equals("id-tail"))
      throw new AssertionError("Wrong MagicLib selection");
    for (String id : List.of("mixed", "absent", "suffix", "broken")) hulls.add(hull(id));
    var loaded = SCVE_Utils.getModToHullListMap(Set.of());
    if (!loaded.getList("id-tail").equals(List.of("mixed", "suffix"))
        || !loaded.getList("id-other-tail").equals(List.of("mixed", "suffix"))
        || !loaded.getList("id-last").equals(List.of("mixed")))
      throw new AssertionError(loaded);
    C.o00000 = true;
    if (OtherUtils.doesFileExist(Global.getSettings(), SKINS + "mixed.skin", "id-tail") || C.o00000)
      throw new AssertionError("Lost include-mods filter");
    if (!OtherUtils.doesFileExist(Global.getSettings(), SKINS + "mixed.skin", "id-tail"))
      throw new AssertionError("Leaked previous request");
    try {
      Global.getSettings().loadText(SKINS + "absent.skin", "id-tail");
      throw new AssertionError("Expected ordinary miss");
    } catch (RuntimeException error) {
      if (!error.getMessage().contains("last,other-tail,tail")) throw error;
    }
    liveSuffixes();
    System.out.println("RESULT fixture " + attempts + " " + valid + " " + digest);
    vfs.Ô00000().clear();
    mods.clear();
    suffix.clear();
  }

  public static void main(String[] args) throws Exception {
    text = MethodHandles.publicLookup().findStatic(LoadingUtils.class, "super",
        MethodType.methodType(String.class, String.class));
    Global.setSettings(settings());
    fixture();
    var names = new TreeSet<String>();
    for (var line : Files.readAllLines(Path.of("mods.tsv"))) {
      var fields = line.split("\t");
      mount(fields[0], Path.of(fields[1]), names);
    }
    var sample = new ArrayList<>(names);
    Collections.shuffle(sample, new Random(20));
    for (var name : sample.subList(0, 20)) System.out.println("RESULT " + name + " " + source(name));
    System.out.printf("RESULT mods=%d names=%d lookups=%d reads=%d digest=%d%n", mods.size(), names.size(), attempts,
        valid, digest);
    InitPaths.requireInstalled();
    ScopedLookup.finishLoading();
    if (args[0].equals("indexed")) ScopedLookup.report();
    for (var name : sample.subList(0, 3)) System.out.println("RESULT after load " + name + " " + source(name));
    ScopedLookup.check();
  }
}
