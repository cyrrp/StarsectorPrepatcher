package com.fs.starfarer.api;

import com.starsector.prepatcher.agent.PrepatcherLog;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;

/** GraphicsLib owns both images. Only the index is written here. No mod objects survive a call. */
public final class StarsectorPrepatcherNormalCache {
  private static final String INDEX = "prepatcher-normal-index.bin";
  private static final int RECORD = 64; // SHA-256(cache path), SHA-256(inputs and PNG digest)
  private static final Map<String, byte[]> entries = new HashMap<>();
  private static final Map<Path, List<Path>> directories = new HashMap<>();
  private static final Map<Path, Map<Path, List<Path>>> files = new HashMap<>();
  private static final ThreadLocal<Pending> pending = new ThreadLocal<>();
  private record Pending(Path file, String key, byte[] inputs) {}
  private static Path cache;
  private static String version;
  private static boolean batch, dirty, warned;

  private StarsectorPrepatcherNormalCache() {}

  public static synchronized void begin() {
    pending.remove();
    cache = null;
    entries.clear();
    directories.clear();
    files.clear();
    batch = true;
    dirty = false;
  }

  private static void open(SettingsAPI settings) throws IOException {
    ModManagerAPI manager = settings.getModManager();
    ModSpecAPI lib = manager.getModSpec("shaderLib");
    version = settings.getGameVersion() + "\0" + lib.getVersion();
    Set<Path> roots = new LinkedHashSet<>();
    roots.add(Path.of("").toAbsolutePath());
    for (ModSpecAPI mod : manager.getEnabledModsCopy())
      roots.add(Path.of(mod.getPath()).toAbsolutePath().normalize());
    directories.put(Path.of(""), List.copyOf(roots));
    cache = Path.of(lib.getPath(), "cache").toAbsolutePath().normalize();
    Path file = cache.resolve(INDEX);
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
    long size = Files.size(file);
    if (size % RECORD != 0 || size > 64L * 1024 * 1024) return;
    try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
      byte[] key = new byte[32];
      for (long offset = 0; offset < size; offset += RECORD) {
        in.readFully(key);
        byte[] value = new byte[32];
        in.readFully(value);
        entries.put(HexFormat.of().formatHex(key), value);
      }
    }
  }

  // Resolve each directory component once per pass instead of probing every mod for every sprite.
  private static List<Path> directories(Path relative) {
    if (relative == null) relative = Path.of("");
    List<Path> matches = directories.get(relative);
    if (matches == null) {
      matches = new ArrayList<>();
      for (Path parent : directories(relative.getParent())) {
        Path dir = parent.resolve(relative.getFileName());
        if (Files.isDirectory(dir)) matches.add(dir);
      }
      directories.put(relative, matches);
    }
    return matches;
  }

  // Many mods share graphics/ships. List each such directory once during startup.
  private static List<Path> candidates(Path relative) throws IOException {
    Path parent = relative.getParent();
    List<Path> dirs = directories(parent);
    if (!batch || dirs.size() <= 1) {
      List<Path> found = new ArrayList<>();
      for (Path dir : dirs) {
        Path file = dir.resolve(relative.getFileName());
        if (Files.isRegularFile(file)) found.add(file);
      }
      return found;
    }
    var byName = files.get(parent);
    if (byName == null) {
      byName = new HashMap<>();
      for (Path dir : dirs) {
        try (var contents = Files.newDirectoryStream(dir)) {
          for (Path file : contents)
            byName.computeIfAbsent(file.getFileName(), unused -> new ArrayList<>()).add(file);
        }
      }
      files.put(parent, byName);
    }
    return byName.getOrDefault(relative.getFileName(), List.of());
  }

  private static byte[] hash(InputStream input) throws IOException, NoSuchAlgorithmException {
    try (input) {
      var sha = MessageDigest.getInstance("SHA-256");
      input.transferTo(new DigestOutputStream(OutputStream.nullOutputStream(), sha));
      return sha.digest();
    }
  }

  private static byte[] inputs(SettingsAPI settings, String source, String type, int frame,
      Class<?> options, double[] kernel) throws Exception {
    Path relative = Path.of(source).normalize();
    if (relative.isAbsolute() || relative.startsWith("..")) return null;
    List<Path> candidates = candidates(relative);
    if (candidates.isEmpty()) return null;
    // The game's stream decides overrides. Never infer precedence from enabled-mod order.
    byte[] selected = candidates.size() > 1 ? hash(settings.openStream(source)) : null;
    MessageDigest sha = MessageDigest.getInstance("SHA-256");
    try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), sha))) {
      out.writeUTF(version);
      out.writeUTF(source);
      out.writeUTF(type);
      out.writeInt(frame);
      out.writeFloat((Float) options.getMethod("normalFlatness").invoke(null));
      out.writeBoolean((Boolean) options.getMethod("optimizeNormals").invoke(null));
      for (double coefficient : kernel) out.writeDouble(coefficient);
      boolean found = false;
      for (Path candidate : candidates) {
        Path path = candidate.toRealPath();
        var attributes = Files.readAttributes(path, BasicFileAttributes.class);
        byte[] bytes = hash(Files.newInputStream(path));
        if (selected != null && !Arrays.equals(selected, bytes)) continue;
        // Include all indistinguishable providers, even when their bytes are identical.
        out.writeUTF(path.toString());
        out.writeLong(attributes.size());
        out.writeUTF(attributes.lastModifiedTime().toString());
        out.write(bytes);
        found = true;
      }
      return found ? sha.digest() : null;
    }
  }

  private static byte[] fingerprint(Pending item) throws Exception {
    MessageDigest sha = MessageDigest.getInstance("SHA-256");
    sha.update(item.inputs);
    return sha.digest(hash(Files.newInputStream(item.file)));
  }

  public static synchronized boolean invalidate(String source, String output, Enum<?> type, int frame,
      Class<?> options, double[] kernel) {
    pending.remove();
    try {
      SettingsAPI settings = Global.getSettings();
      if (cache == null) open(settings);
      Path file = cache.getParent().resolve(output).normalize();
      if (!cache.equals(file.getParent()) || !output.endsWith("_normal.png")) return true;
      byte[] inputs = inputs(settings, source, type.name(), frame, options, kernel);
      if (inputs == null) return true;
      String key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(output.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      Pending item = new Pending(file, key, inputs);
      byte[] recorded = entries.get(key);
      if (recorded != null && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
          && Arrays.equals(recorded, fingerprint(item))) return false;
      pending.set(item);
    } catch (Exception | LinkageError failure) {
      warn(failure);
    }
    return true;
  }

  /** Called with ImageIO.write's actual result and destination, before GraphicsLib reloads the PNG. */
  public static synchronized void written(boolean success, Object destination) {
    Pending item = pending.get();
    pending.remove();
    if (!success || item == null || !(destination instanceof File file)) return;
    try {
      if (!item.file.equals(file.toPath().toAbsolutePath().normalize())
          || !Files.isRegularFile(item.file, LinkOption.NOFOLLOW_LINKS)) return;
      byte[] value = fingerprint(item);
      entries.put(item.key, value);
      dirty = true;
      if (!batch) {
        // Direct autoGenNormalMap calls outside the startup traversal have no completion callback.
        try (var out = Files.newOutputStream(cache.resolve(INDEX), StandardOpenOption.CREATE,
            StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS)) {
          write(out, item.key, value);
        }
      }
    } catch (Exception | LinkageError failure) {
      warn(failure);
    }
  }

  private static void write(OutputStream out, String key, byte[] value) throws IOException {
    out.write(HexFormat.of().parseHex(key));
    out.write(value);
  }

  public static synchronized void finish() {
    batch = false;
    pending.remove();
    files.clear();
    if (!dirty) return;
    try {
      Path temp = Files.createTempFile(cache, INDEX, ".tmp");
      try {
        try (var out = new BufferedOutputStream(Files.newOutputStream(temp))) {
          for (var entry : entries.entrySet()) write(out, entry.getKey(), entry.getValue());
        }
        Files.move(temp, cache.resolve(INDEX), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        dirty = false;
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch (IOException | RuntimeException failure) {
      warn(failure);
    }
  }

  private static void warn(Throwable failure) {
    if (warned) return;
    warned = true;
    PrepatcherLog.warn("graphicsLibPerSpriteNormalCache: cannot validate or record a normal map: " + failure);
  }
}
