package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.compat.ScopedLookup;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.loading.LoadingUtils;
import com.fs.util.C;
import java.io.*;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

final class MountAgent {
  public static void premain(String mode, Instrumentation inst) {
    InitPaths.register(inst, ScopedLookup.class.describeConstable().orElseThrow(),
        Boolean.getBoolean("controlMounts"), Boolean.getBoolean("mountOwners"), true);
    ScopedLookup.register(inst, Boolean.getBoolean("suffixMisses"));
  }
}

final class MountCheck {
  private static final C vfs = C.Object();
  private static final String SAME = "testdata/same.txt";

  private static String contents(InputStream in) throws IOException {
    try (in) {
      if (in.getClass() != BufferedInputStream.class) throw new AssertionError(in.getClass());
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static void one(String name, String expected) throws IOException {
    var actual = contents(vfs.Ô00000(name));
    if (!expected.equals(actual)) throw new AssertionError(actual);
    System.out.println("ONE " + name + " " + actual);
  }

  private static void all(String name, String... expected) throws IOException {
    var texts = new ArrayList<String>();
    for (var pair : vfs.Ò00000(name)) {
      if (!vfs.Ô00000().contains(pair.one)) throw new AssertionError("Wrong provenance");
      String text = contents(pair.two);
      System.out.printf("ALL %s %s %s %s %s%n", name, pair.one.o00000, pair.one.Object, pair.one.Ò00000, text);
      texts.add(text);
    }
    if (!List.of(expected).equals(texts)) throw new AssertionError(texts);
  }

  private static void absent(String name) throws IOException {
    for (boolean merged : new boolean[]{true, false}) {
      try {
        if (merged) vfs.Ò00000(name);
        else vfs.Ô00000(name);
        throw new AssertionError(name);
      } catch (RuntimeException error) {
        System.out.println("MISS " + merged + " " + error);
      }
    }
  }

  private static void mount(String root, boolean collision) throws IOException {
    var path = Files.createDirectories(Path.of(root, "testdata"));
    Files.writeString(path.resolve("Same.txt"), root);
    if (collision) Files.writeString(path.resolve("same.txt"), root + "-lower");
    // Test the arena index on a private immutable directory.
    MountIndex.install(root, MountIndex.scan(Path.of(root), false));
    vfs.o00000(root, true, "mod-" + root);
  }

  private static void common() throws Exception {
    var ctor = Class.forName("com.fs.starfarer.settings.StarfarerSettings$1").getDeclaredConstructor();
    ctor.setAccessible(true);
    var settings = (SettingsAPI) ctor.newInstance();
    String root = System.getProperty("com.fs.starfarer.settings.paths.saves") + "/common";
    vfs.o00000(root, false, "save");
    String path = "new-mod-file.data";
    absent(path);
    for (String value : List.of("first", "новый текст")) {
      settings.writeTextFileToCommon("new-mod-file", value);
      if (!settings.readTextFileFromCommon("new-mod-file").equals(value)) throw new AssertionError();
      one(path, value);
      all(path, value);
    }
  }

  private static void repeatedNames() {
    String path = new String("/data/Example.txt");
    String key = "data/example.txt";
    MountIndex.install("first", Map.of(key, "data/EXAMPLE.txt"));
    MountIndex.install("second", Map.of("other", "other"));
    MountIndex.install("unindexed", Map.of());
    for (int i = 0; i < 2; i++) {
      if (!"data/EXAMPLE.txt".equals(MountIndex.find("first", path)) || MountIndex.find("second", path) != null
          || MountIndex.find("unindexed", path) != path || MountIndex.find(null, path) != path
          || MountIndex.find("first", null) != null || MountIndex.lookup("first", path, null) != path
          || MountIndex.lookup("first", path, C.o.o00000) != path)
        throw new AssertionError("Reused a result across mounts");
    }
    MountIndex.install("second", Map.of(key, "data/Example.txt"));
    if (!"data/Example.txt".equals(MountIndex.find("second", path)))
      throw new AssertionError("Miss survived registration of another provider");
    MountIndex.install("second", Map.of(key, "data/example.TXT"));
    if (!"data/example.TXT".equals(MountIndex.find("second", path))) throw new AssertionError("Stale spelling");
    for (String bypass : List.of("", "../data/Example.txt", "/other/Example.txt"))
      for (int i = 0; i < 2; i++) if (MountIndex.find("first", bypass) != bypass) throw new AssertionError(bypass);
    String invalid = "./data/invalid\0name";
    for (int i = 0; i < 2; i++) {
      try {
        MountIndex.find("first", invalid);
        throw new AssertionError("Invalid path accepted");
      } catch (InvalidPathException expected) {
        if (MountIndex.find("unindexed", invalid) != invalid) throw new AssertionError();
      }
    }
    if (!"data/EXAMPLE.txt".equals(MountIndex.find("first", path)))
      throw new AssertionError("Failed normalization changed the previous key");
  }

  private static void provenance(String name, C.Oo... expected) throws IOException {
    var roots = vfs.Ô00000();
    var before = List.copyOf(roots);
    int i = 0;
    for (var pair : vfs.Ò00000(name)) {
      var text = contents(pair.two);
      if (pair.one != expected[i++]) throw new AssertionError("Wrong root or order");
      System.out.println("LIVE " + pair.one.Ò00000 + " " + text);
    }
    if (i != expected.length || !roots.equals(before)) throw new AssertionError("Changed roots");
  }

  private static void liveRoots() throws Exception {
    var roots = vfs.Ô00000();
    roots.clear();
    String key = "graphics/unique.txt";
    for (var base : List.of("provider", "unindexed")) {
      Files.createDirectories(Path.of(base, "graphics"));
      Files.writeString(Path.of(base, key), base);
    }
    MountIndex.install("provider", Map.of(key, key));
    var first = new C.Oo(C.o.Ô00000, "first");
    var second = new C.Oo(C.o.Ô00000, "second");
    var provider = new C.Oo(C.o.Ô00000, "provider");
    Collections.addAll(roots, first, second, provider);
    one(key, "provider");
    provenance(key, provider);
    second.Object = "unindexed";
    second.Ò00000 = "changed";
    one(key, "unindexed");
    provenance(key, second, provider);
    second.Ô00000 = true;
    C.o00000 = true;
    one(key, "provider");
    one(key, "unindexed");
    Collections.swap(roots, 1, 2);
    provenance(key, provider, second);
    roots.set(1, new C.Oo(C.o.Ô00000, new String("provider")));
    roots.add(provider);
    roots.add(provider);
    provenance(key, roots.get(1), second, provider, provider);
    roots.remove(1);
    second.Object = "second";
    second.o00000 = C.o.o00000;
    one("testdata/classpath-only.txt", "unique");
    second.o00000 = C.o.Ô00000;
    provenance(key, provider, provider);
    Files.createDirectories(Path.of("second", "graphics"));
    Files.writeString(Path.of("second", key), "late");
    MountIndex.install(new String("second"), Map.of());
    one(key, "late");
    MountIndex.install("second", Map.of(key, key));
    provenance(key, second, provider, provider);

    // A complete miss must reflect the strings seen in this traversal, even if a callback
    // starts another search or replaces a name between visits to the same mutable root.
    var nested = new C() {
      @Override
      public InputStream Ô00000(String path, C.Oo root) {
        if (root.Object.equals("первый")) {
          try {
            absent("nested.txt");
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
          root.Object = "second";
        }
        return null;
      }
    };
    var repeated = new C.Oo(C.o.Ô00000, "первый");
    Collections.addAll(nested.Ô00000(), repeated, repeated);
    try {
      nested.Ô00000("outer.txt");
      throw new AssertionError("Unexpected hit");
    } catch (RuntimeException error) {
      if (!error.getMessage().endsWith("[первый,second]")) throw error;
    }
    absent("miss.txt");
    absent("miss.txt");
    Collections.reverse(roots);
    absent("miss.txt");
    roots.removeFirst();
    absent("miss.txt");
    roots.clear();
    absent("miss.txt");

    // A mod-provided implementation can supply a file outside the directory index.
    var custom = new C() {
      @Override
      public InputStream Ô00000(String path, C.Oo root) {
        return new BufferedInputStream(new ByteArrayInputStream(new byte[]{42}));
      }
    };
    custom.Ô00000().add(first);
    String missing = "graphics/virtual.png";
    if (MountIndex.find("first", missing) != null) throw new AssertionError();
    try (var in = custom.Ô00000(missing)) {
      if (in.read() != 42) throw new AssertionError("Bypassed override");
    }
  }

  private static void installedTree() throws Exception {
    var mod = Path.of(System.getProperty("com.fs.starfarer.settings.paths.mods"), "Ship Pack 1.0");
    var mission = Files.createDirectories(mod.resolve("data/missions/ARSWP_tester"));
    Files.writeString(mission.resolve("descriptor.json"), "mission");
    var requested = mod.resolve("data/missions/arswp_tester").toString();
    if (!Path.of(MountIndex.directory(requested)).equals(mission)) throw new AssertionError(requested);
    vfs.o00000(mod.toString(), true, "ship-pack");
    one("data/missions/arswp_tester/descriptor.json", "mission");
    var linked = Files.createDirectories(mod.resolveSibling("Linked"));
    Files.writeString(linked.resolve("other.txt"), "other");
    Files.createSymbolicLink(linked.resolve("assets"), mission.toAbsolutePath());
    vfs.o00000(linked.toString(), true, "linked");
    one("assets/descriptor.json", "mission");
  }

  public static void main(String[] args) throws Exception {
    if (args.length > 0) {
      common();
      MountIndex.report();
      ScopedLookup.report();
      System.out.println("RC10 common save created and overwritten");
      return;
    }
    repeatedNames();
    absent("nothing");
    Files.createDirectory(Path.of("data"));
    Files.writeString(Path.of("data/Base.txt"), "core");
    vfs.Ò00000(); // classpath
    vfs.Õ00000(); // cwd
    one("testdata/classpath-only.txt", "unique");
    one("data/base.txt", "core");
    all(SAME, "classpath");
    Files.createDirectory(Path.of("testdata"));
    Files.writeString(Path.of(SAME), "cwd");
    one(SAME, "classpath");
    all(SAME, "classpath");
    Collections.reverse(vfs.Ô00000());
    one(SAME, "cwd");
    all(SAME, "cwd");
    mount("tail", false);
    one(SAME, "tail");
    all(SAME, "tail", "cwd");
    mount("other-tail", false);
    all(SAME, "other-tail", "tail", "cwd");
    mount("мод", true);
    one(SAME, "мод-lower");
    one("testdata/Same.txt", "мод");
    one("testdata/SAME.txt", "other-tail");
    all(SAME, "мод-lower", "other-tail", "tail", "cwd");
    all("testdata/SAME.txt", "other-tail", "tail");
    one("./testdata//Same.txt", "мод");
    if (!vfs.o00000(SAME, true).toPath().equals(Path.of("мод", SAME)) || vfs.Ò00000(SAME, true) <= 0)
      throw new AssertionError("File or timestamp");
    LoadingUtils.õ00000("tail");
    one(SAME, "other-tail");
    one(SAME, "мод-lower");
    C.o00000 = true;
    one(SAME, "cwd");
    absent("testdata/absent.txt");
    installedTree();
    liveRoots();
    MountIndex.report();
    ScopedLookup.report();
    System.out.println("RC10 mount order, aliases, overlays, filters, classpath, cwd and errors OK");
  }
}
