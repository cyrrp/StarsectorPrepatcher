import com.fs.util.C;
import java.io.*;
import java.util.*;
import java.nio.file.*;

/**
 * Linux RC10 read-only mounts only. Keep the existing root order, classpath,
 * cwd, filtering, single/merged reads and returned stream types. Only a
 * single directory lookup is accelerated. Index names, never file contents.
 */
public final class MountIndex {
  private static final Map<String, Map<String, String>> indexes = new HashMap<>();
  private static final boolean CONTROL = Boolean.getBoolean("controlMounts");
  static final boolean PRUNE = !CONTROL && Boolean.getBoolean("mountOwners");
  // Only immutable, nonempty indexes qualify. Colliding hashes or a different
  // String instance always go through the ordinary per-directory lookup.
  private static final String[] known = PRUNE ? new String[16384] : null;
  private static long pruned;
  private static int slot(String base) {
    int hash = base.hashCode();
    return (hash ^ (hash >>> 16)) & (known.length - 1);
  }
  // A name present in several roots must always go through each root's own index.
  private static final Map<String, String> owners = new HashMap<>();
  private static final String AMBIGUOUS = "";
  private static long aliases, missing, conflict, entries;
  private static final Set<String> examples = new LinkedHashSet<>();
  private static String lastInput, lastKey, lastOwner;
  static Map<String, String> index(String base) {
    Path dir = Path.of(base).toAbsolutePath().normalize();
    boolean core = dir.equals(Path.of("/lab/set/starsector-core"));
    if (!core && (!Path.of("/lab/set/mods").equals(dir.getParent()) || dir.endsWith("StarsectorPrepatcher")))
      return Map.of();
    roots.put(dir, base);
    return scan(dir, core);
  }
  static Map<String, String> scan(Path dir, boolean core) {
    var result = new HashMap<String, String>();
    try (var names = Files.walk(dir)) {
      names.forEach(p -> {
        String relative = dir.relativize(p).toString();
        if (relative.isEmpty()) return;
        if (core
            && !(relative.startsWith("graphics/") || relative.startsWith("sounds/") || relative.startsWith("data/")))
          return;
        var prev = result.putIfAbsent(relative.toLowerCase(Locale.ROOT), relative);
        if (prev != null) {
          result.put(relative.toLowerCase(Locale.ROOT), AMBIGUOUS);
          conflict++;
        }
        entries++;
      });
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
    return result;
  }
  static void install(String base, Map<String, String> index) {
    indexes.put(base, index);
    if (CONTROL) return;
    if (PRUNE) known[slot(base)] = index.isEmpty() ? null : base;
    for (String key : index.keySet()) owners.merge(key, base, (old, added) -> AMBIGUOUS);
    // The next root may introduce a second spelling or provider for the current request.
    lastInput = null;
  }
  // Both callers hold the RC10 monitor. Keep the actual iterator, filters, diagnostics,
  // provenance and calls into overrides. Never reuse a previous root or its fields.
  public static InputStream open(C vfs, String name, C.Oo root) throws FileNotFoundException {
    if (PRUNE && vfs.getClass() == C.class && name != null && name == lastInput && lastOwner != AMBIGUOUS
        && root.o00000 == C.o.Ô00000) {
      String base = root.Object;
      if (base != null && known[slot(base)] == base && !base.equals(lastOwner)) {
        pruned++;
        missing++;
        return null;
      }
    }
    return vfs.Ô00000(name, root);
  }
  // Called only inside synchronized methods of the single RC10 VFS in this process.
  public static String lookup(String base, String name, Enum<?> mount) {
    if (mount == null || mount.name().equals("CLASSPATH")) return name;
    if (mount.name().equals("ABSOLUTE_AND_CWD")) {
      String actual = find("/lab/set/starsector-core", name);
      return actual == null ? name : actual;
    }
    return find(base, name);
  }
  public static String find(String base, String name) {
    if (base == null || name == null) return name;
    // RC10 passes the same immutable name through hundreds of mounts. lastInput is
    // assigned only after validation and normalization. Each root still gets its own lookup.
    if (CONTROL || name != lastInput) {
      if (name.isEmpty() || name.contains("..")) return name;
      if (name.startsWith("/") && !name.startsWith("/graphics/") && !name.startsWith("/data/")
          && !name.startsWith("/sounds/"))
        return name;
    }
    var index = indexes.get(base);
    if (index == null) {
      index = index(base);
      install(base, index);
    }
    if (index.isEmpty()) return name;
    if (name != lastInput) {
      String key = name.strip().replace('\\', '/');
      int lo = 0, hi = key.length();
      while (lo < hi && key.charAt(lo) == '/') lo++;
      if (hi > lo && key.charAt(hi - 1) == '.') hi--;
      if (hi > lo && key.charAt(hi - 1) == '/') hi--;
      key = key.substring(lo, hi);
      if (key.startsWith("./") || key.contains("//") || key.contains("/./")) key = Path.of(key).normalize().toString();
      lastKey = key.toLowerCase(Locale.ROOT);
      if (!CONTROL) lastOwner = owners.get(lastKey);
      lastInput = name;
    }
    if (!CONTROL && lastOwner != AMBIGUOUS && !base.equals(lastOwner)) {
      missing++;
      return null;
    }
    var actual = index.get(lastKey);
    if (actual == null) {
      missing++;
      return null;
    }
    // Case-colliding originals use the native exact spelling rule.
    if (actual == AMBIGUOUS) return name;
    if (!name.equals(actual)) {
      aliases++;
      if (examples.size() < 12) examples.add(name + " -> " + actual);
    }
    return actual;
  }
  private static final Path MODS = Path.of("/lab/set/mods");
  private static final Map<Path, String> roots = new HashMap<>();
  public static String directory(String path) {
    if (path == null || path.isEmpty()) return path;
    Path abs = Path.of(path).toAbsolutePath().normalize();
    if (!abs.startsWith(MODS) || abs.getNameCount() <= 4) return path;
    Path root = abs.getRoot().resolve(abs.subpath(0, 4));
    String base = roots.get(root);
    if (base == null) return path;
    String rel = root.relativize(abs).toString();
    String actual = find(base, rel);
    if (actual == null || rel.equals(actual)) return path;
    return path.endsWith(rel) ? path.substring(0, path.length() - rel.length()) + actual : base + "/" + actual;
  }
  static void report() {
    InitPaths.requireInstalled();
    System.err.printf("[Index] mounted=%d entries=%d duplicateNames=%d aliasLookups=%d miss=%d installed=true%n",
        indexes.size(), entries, conflict, aliases, missing);
    if (PRUNE) System.err.println("[Index] skipped directory probes=" + pruned);
    for (String line : examples) System.err.println("[Index] " + line);
  }
}
