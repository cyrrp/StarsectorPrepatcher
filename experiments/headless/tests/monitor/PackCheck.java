import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.io.OutputStream;
import java.lang.classfile.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.JarFile;

/** Check physical entries, including duplicate names. A definition uses the first match in its loader. */
public final class PackCheck {
  private static final Monitor monitor = new Monitor();
  private static final ClassLoader loader = PackCheck.class.getClassLoader();
  private static final Map<String, Integer> counts = new TreeMap<>();
  private static final Map<String, Integer> otherViewportMethods = new TreeMap<>();
  private static final Set<String> owners = new HashSet<>();
  private static int classes, selected, failures, upstream;

  private static List<String> jars(Path mods, Path run, Path checkout) throws Exception {
    var list = new ArrayList<String>();
    var loaded = Files.readAllLines(run.resolve("loaded-mods.tsv"));
    var index = run.resolve("loaded-jars.tsv");
    var hashes = Files.exists(index) ? Files.readAllLines(index) : null;
    var digest = MessageDigest.getInstance("SHA-256");
    for (String line : loaded.reversed()) {
      String[] row = line.split("\t", -1);
      if (row.length != 5) throw new IllegalArgumentException(line);
      Path folder = row[0].equals("starsector_prepatcher") ? checkout : mods.resolve(row[1]);
      if (row[4].isEmpty()) continue;
      for (String jar : row[4].split("[|]", -1)) {
        Path file = folder.resolve(jar);
        if (hashes != null) {
          try (var in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
          }
          String expected = hashes.get(list.size());
          if (!expected.startsWith(HexFormat.of().formatHex(digest.digest()) + "\t")
              || !expected.endsWith("/mods/" + row[1] + "/" + jar))
            throw new AssertionError("ScriptStore input changed " + file);
        }
        list.add(file.toString());
      }
    }
    if (loaded.size() != 609 || list.size() != 439 || hashes != null && hashes.size() != list.size())
      throw new AssertionError("Expected RC10 pack: " + loaded.size() + " mods, " + list.size() + " JARs");
    System.out
        .println("Checking " + list.size() + " JARs, SHA-256 manifest " + (hashes == null ? "absent" : "verified"));
    return list;
  }

  private static void test(ClassFile cf, byte[] input) {
    classes++;
    var source = cf.parse(input);
    String owner = source.thisClass().asInternalName();
    int expected = 0;
    for (var m : source.methods()) {
      if (m.code().isPresent() && MonitorCheck.callback(m)) {
        expected++;
        counts.merge(m.methodName().stringValue() + m.methodType().stringValue(), 1, Integer::sum);
      } else if (m.code().isPresent() && m.methodName().stringValue().startsWith("render")
          && m.methodType().stringValue().contains("Lcom/fs/starfarer/api/combat/ViewportAPI;")) {
            otherViewportMethods.merge(m.methodName().stringValue() + m.methodType().stringValue(), 1, Integer::sum);
          }
    }
    byte[] out = monitor.transform(loader, owner, null, null, input);
    if (Monitor.failure != null) throw new AssertionError("Transformation failed", Monitor.failure);
    if (expected == 0 && out == null) return;
    if (expected == 0 || out == null) throw new AssertionError("Unexpected selection, callbacks=" + expected);
    selected++;
    owners.add(owner);
    MonitorCheck.checkGuards(cf, source, out);
    var errors = cf.verify(out);
    if (errors.isEmpty()) return;
    // A missing unrelated dependency can stop whole-class verification at an unchanged
    // method. Require identical diagnostics before transformation and verify each changed
    // method independently. Never invent types or install scripts for this offline scan.
    var raw = cf.verify(source);
    if (!messages(raw).equals(messages(errors))) throw new AssertionError(errors.getFirst());
    var after = cf.parse(out);
    List<String> located = new ArrayList<>();
    for (int i = 0; i < after.methods().size(); i++) {
      var m = after.methods().get(i);
      if (m.code().isEmpty()) continue;
      var issue = verifyMethod(cf, m);
      if (issue.isEmpty()) continue;
      if (MonitorCheck.callback(m) || !issue.equals(verifyMethod(cf, source.methods().get(i))))
        throw new AssertionError(issue);
      located.addAll(issue);
      upstream++;
      System.err.println("Original and transformed class both fail in unchanged " + owner + "." + m.methodName()
          + m.methodType() + " " + issue);
    }
    if (!located.equals(messages(errors))) throw new AssertionError("Unexplained verification error " + errors);
  }

  private static List<String> verifyMethod(ClassFile cf, MethodModel m) {
    var one = cf.transformClass(m.parent().orElseThrow(), (c, e) -> {
      if (!(e instanceof MethodModel other) || other == m) c.with(e);
    });
    if (cf.parse(one).methods().size() != 1) throw new AssertionError("Method disappeared");
    return messages(cf.verify(one));
  }

  private static List<String> messages(List<VerifyError> errors) {
    return errors.stream().map(Throwable::toString).toList();
  }

  public static void main(String[] args) throws Exception {
    var paths = jars(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]));
    ScriptHierarchy.resources(paths);
    ClassFile cf = ScriptHierarchy.reader(loader);
    for (String path : paths) {
      try (var jar = new JarFile(path)) {
        for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
          try (var in = jar.getInputStream(entry)) {
            test(cf, in.readAllBytes());
          } catch (RuntimeException | AssertionError | LinkageError error) {
            System.err.println(path + "!" + entry.getName() + ": " + error);
            if (++failures <= 5) error.printStackTrace();
            if (Monitor.failure != null) throw error;
          }
        }
      }
    }
    counts.forEach((sig, n) -> System.out.println(n + " x " + sig));
    // Auxiliary drawing methods often have a different contract. Do not equate them to callbacks.
    System.out.println("Outside guard: " + otherViewportMethods.size() + " other render* signatures with ViewportAPI");
    otherViewportMethods.forEach((sig, n) -> {
      if (sig.startsWith("renderInUICoords") || sig.startsWith("render("))
        System.out.println("outside " + n + " x " + sig);
    });
    System.out.printf("Raw classes=%d selected=%d distinct=%d monitorFailures=%d upstreamErrors=%d%n", classes,
        selected, owners.size(), failures, upstream);
    if (counts.size() != 7 || !owners.contains(MonitorCheck.CLOUD) || failures != 0 || Monitor.failure != null)
      throw new AssertionError("Incomplete pack check");
  }
}
