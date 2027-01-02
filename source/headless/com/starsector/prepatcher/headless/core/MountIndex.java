package com.starsector.prepatcher.headless.core;

import com.fs.util.C;
import java.io.*;
import java.util.*;
import java.nio.file.*;

/**
 * RC10 read-only mounts only. Keep the existing root order, classpath,
 * cwd, filtering, single/merged reads and returned stream types. Only a
 * single directory lookup is accelerated. Index names, never file contents.
 */
public final class MountIndex {
  private static final Map<String, Map<String, String>> indexes = new HashMap<>();
  private static final boolean CONTROL = InitPaths.adapter().control;
  private static final boolean PRUNE = InitPaths.adapter().prune;
  private static final boolean COUNT = InitPaths.adapter().diagnostics;
  private static final Path CORE = Path.of("").toAbsolutePath().normalize();
  private static final Path MODS =
      Path.of(System.getProperty("com.fs.starfarer.settings.paths.mods", "../mods")).toAbsolutePath().normalize();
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
    boolean core = dir.equals(CORE);
    if (!core && (!MODS.equals(dir.getParent()) || dir.endsWith("StarsectorPrepatcher")))
      return Map.of();
    String previous = roots.get(dir);
    if (previous != null) return indexes.get(previous);
    var names = scan(dir, core);
    roots.put(dir, base);
    return names;
  }
  static Map<String, String> scan(Path dir, boolean core) {
    var result = new HashMap<String, String>();
    // Files.find does not follow directory links. A symlink or a Windows junction has unvisited
    // children, so that root cannot prove absence and keeps RC10's ordinary lookups.
    boolean[] incomplete = {false};
    try (var names = Files.find(dir, Integer.MAX_VALUE, (path, attrs) -> {
      if ((attrs.isSymbolicLink() || attrs.isOther()) && Files.isDirectory(path)) incomplete[0] = true;
      return true;
    })) {
      names.forEach(p -> {
        String relative = dir.relativize(p).toString().replace(File.separatorChar, '/');
        if (relative.isEmpty()) return;
        if (core
            && !(relative.startsWith("graphics/") || relative.startsWith("sounds/") || relative.startsWith("data/")))
          return;
        var prev = result.putIfAbsent(relative.toLowerCase(Locale.ROOT), relative);
        if (prev != null) {
          result.put(relative.toLowerCase(Locale.ROOT), AMBIGUOUS);
          if (COUNT) conflict++;
        }
        if (COUNT) entries++;
      });
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
    return incomplete[0] ? Map.of() : result;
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
        if (COUNT) pruned++;
        if (COUNT) missing++;
        return null;
      }
    }
    return vfs.Ô00000(name, root);
  }
  // Called only inside synchronized methods of the single RC10 VFS in this process.
  public static String lookup(String base, String name, Enum<?> mount) {
    if (mount == null || mount.name().equals("CLASSPATH")) return name;
    if (mount.name().equals("ABSOLUTE_AND_CWD")) {
      String actual = find(CORE.toString(), name);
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
      if (key.startsWith("./") || key.contains("//") || key.contains("/./"))
        key = Path.of(key).normalize().toString().replace(File.separatorChar, '/');
      lastKey = key.toLowerCase(Locale.ROOT);
      // The launcher creates the writable cache directory before indexing.
      // Its owner is stable, the names generated in it during loading are not.
      if (!CONTROL) lastOwner = owners.get(lastKey.startsWith("cache/") ? "cache" : lastKey);
      lastInput = name;
    }
    if (!CONTROL && lastOwner != AMBIGUOUS && !base.equals(lastOwner)) {
      if (COUNT) missing++;
      return null;
    }
    if (lastKey.startsWith("cache/") && index.containsKey("cache")) return name;
    var actual = index.get(lastKey);
    if (actual == null) {
      if (COUNT) missing++;
      return null;
    }
    // Case-colliding originals use the native exact spelling rule.
    if (actual == AMBIGUOUS) return name;
    if (COUNT && !name.equals(actual)) {
      aliases++;
      if (examples.size() < 12) examples.add(name + " -> " + actual);
    }
    return actual;
  }
  private static final Map<Path, String> roots = new HashMap<>();
  public static String directory(String path) {
    if (path == null || path.isEmpty()) return path;
    Path abs;
    try {
      abs = Path.of(path).toAbsolutePath().normalize();
    } catch (InvalidPathException ex) {
      // RC10 also probes <mod>/<absolute saves>/missions. File.listFiles treats a
      // second Win32 drive letter as a miss, while Path rejects it on construction.
      return path;
    }
    int depth = MODS.getNameCount() + 1;
    if (!abs.startsWith(MODS) || abs.getNameCount() <= depth) return path;
    Path root = MODS.resolve(abs.getName(depth - 1));
    String base = roots.get(root);
    if (base == null) {
      if (!Files.isDirectory(root)) return path;
      base = root.toString();
    }
    String rel = root.relativize(abs).toString().replace(File.separatorChar, '/');
    String actual = find(base, rel);
    if (actual == null || rel.equals(actual)) return path;
    return path.endsWith(rel) ? path.substring(0, path.length() - rel.length()) + actual : base + "/" + actual;
  }
  public static void report() {
    InitPaths.requireInstalled();
    System.err.printf("[Index] mounted=%d entries=%d duplicateNames=%d aliasLookups=%d miss=%d installed=true%n",
        indexes.size(), entries, conflict, aliases, missing);
    if (PRUNE) System.err.println("[Index] skipped directory probes=" + pruned);
    for (String line : examples) System.err.println("[Index] " + line);
  }
}
