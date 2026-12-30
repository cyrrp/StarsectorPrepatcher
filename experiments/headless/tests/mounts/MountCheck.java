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
    InitPaths.register(inst);
    inst.addTransformer(new MountIndex());
    ScopedLookup.register(inst);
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
    MountIndex.install("/lab/set/starsector-core", Map.of("data/base.txt", "data/Base.txt"));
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
    MountIndex.report();
    ScopedLookup.report();
    System.out.println("RC10 mount order, aliases, overlays, filters, classpath, cwd and errors OK");
  }
}
