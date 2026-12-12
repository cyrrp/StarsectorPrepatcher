package com.starsector.prepatcher.agent;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import static java.nio.file.StandardCopyOption.*;

/** One replaceable metadata snapshot in the installation's cache directory. */
final class BindingCache {
  private static final String FORMAT = "SPP-DISCOVERY-1", REVISION = "resolver-2";
  static final int LIMIT = 65536;
  private static final String FILE = "bindings.cache";
  private static volatile String implementation;
  private BindingCache() {}

  record Result(RoleBindings bindings, boolean hit, String diagnostic) {
  }
  private static MessageDigest sha() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }
  private static String implementation() throws IOException {
    if (implementation != null) return implementation;
    Set<Class<?>> all = new TreeSet<>(Comparator.comparing(Class::getName));
    for (Class<?> type : List.of(RoleBindings.class, RoleDiscovery.class, OtherBindings.class, UiBindings.class,
        BindingSources.class, BindingCache.class, StarfieldBinding.class))
      Collections.addAll(all, type.getNestMembers());
    var md = sha();
    for (Class<?> type : all) {
      String path = "/" + type.getName().replace('.', '/') + ".class";
      try (var in = type.getResourceAsStream(path)) {
        if (in == null) throw new IOException("Missing implementation resource " + path);
        md.update(sha().digest(in.readAllBytes()));
      }
    }
    return implementation = HexFormat.of().formatHex(md.digest());
  }
  static byte[] encode(RoleBindings bindings, String digest) throws IOException {
    var buf = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(buf)) {
      out.writeUTF(FORMAT);
      out.writeUTF(REVISION);
      out.writeUTF(implementation());
      out.writeUTF(RoleDiscovery.JAR);
      out.writeUTF(digest);
      out.writeUTF(Objects.toString(bindings.starfield, ""));
      out.writeInt(bindings.rows().size());
      for (String row : bindings.rows()) out.writeUTF(row);
      out.writeInt(bindings.issues.size());
      for (var problem : bindings.issues.entrySet()) {
        out.writeUTF(problem.getKey());
        out.writeUTF(problem.getValue());
      }
      out.write(sha().digest(buf.toByteArray()));
    }
    check(buf.size() <= LIMIT, "Snapshot too large");
    return buf.toByteArray();
  }
  private static void check(boolean ok, String reason) throws IOException {
    if (!ok) throw new IOException(reason);
  }
  private static boolean internal(String name) {
    return !name.isEmpty() && !name.startsWith("/") && !name.endsWith("/") && !name.contains("//")
        && name.codePoints().noneMatch(c -> Character.isISOControl(c) || ".;[<>()".indexOf(c) >= 0);
  }
  private static void validateRow(String row, Set<String> keys, Set<String> targets) throws IOException {
    String[] parts = row.split("\t", -1);
    check(parts.length == 3 || parts.length == 5, "Wrong binding shape");
    String key = row.substring(0, row.lastIndexOf('\t'));
    check(internal(parts[1]) && keys.add(key) && targets.add(RoleBindings.inverseKey(key, parts[parts.length - 1])),
        "Invalid or duplicate binding");
    if (parts.length == 3) {
      check(parts[0].equals("C") && internal(parts[2]), "Invalid class binding");
      return;
    }
    for (String name : List.of(parts[2], parts[4]))
      check(!name.isEmpty() && name.codePoints().noneMatch(c -> Character.isISOControl(c) || "/;[<>()".indexOf(c) >= 0),
          "Invalid member name");
    if (parts[0].equals("M")) java.lang.constant.MethodTypeDesc.ofDescriptor(parts[3]);
    else {
      check(parts[0].equals("F") && !parts[3].equals("V"), "Invalid field");
      java.lang.constant.ClassDesc.ofDescriptor(parts[3]);
    }
  }
  private static synchronized RoleBindings read(Path file, String digest) throws IOException {
    byte[] raw;
    try (var stream = Files.newInputStream(file)) {
      raw = stream.readNBytes(LIMIT + 1);
    }
    int n = raw.length - 32;
    check(n > 0 && raw.length <= LIMIT, "Invalid snapshot size");
    var md = sha();
    md.update(raw, 0, n);
    check(MessageDigest.isEqual(md.digest(), Arrays.copyOfRange(raw, n, raw.length)), "Checksum mismatch");
    List<String> rows = new ArrayList<>();
    String starfield;
    var issues = new TreeMap<String, String>();
    try (var in = new DataInputStream(new ByteArrayInputStream(raw, 0, n))) {
      check(in.readUTF().equals(FORMAT) && in.readUTF().equals(REVISION), "Schema changed");
      check(in.readUTF().equals(implementation()), "Resolver changed");
      check(in.readUTF().equals(RoleDiscovery.JAR) && in.readUTF().equals(digest), "Input changed");
      starfield = in.readUTF();
      check(starfield.isEmpty() || internal(starfield), "Invalid starfield owner");
      Set<String> keys = new HashSet<>(), targets = new HashSet<>();
      int count = in.readInt();
      check(count >= 0 && count <= LIMIT / 4, "Invalid binding count");
      for (int i = 0; i < count; i++) {
        String row = in.readUTF();
        validateRow(row, keys, targets);
        rows.add(row);
      }
      int failures = in.readInt();
      check(failures >= 0 && failures <= LIMIT / 4, "Invalid issue count");
      for (int i = 0; i < failures; i++) {
        String id = in.readUTF(), reason = in.readUTF();
        check(!id.isBlank() && !reason.isBlank() && issues.putIfAbsent(id, reason) == null, "Invalid issue");
      }
      check(in.available() == 0, "Trailing snapshot data");
    } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) {
      throw new IOException("Malformed descriptor", invalid);
    }
    check(starfield.isEmpty() == issues.containsKey("starfield"), "Inconsistent starfield result");
    return new RoleBindings(rows, issues, starfield.isEmpty() ? null : starfield);
  }
  private static synchronized void publish(Path file, byte[] bytes) throws IOException {
    var dir = Files.createDirectories(file.getParent());
    Path tmp = Files.createTempFile(dir, ".bindings-", ".tmp");
    try {
      Files.write(tmp, bytes);
      Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }
  static Result load(BindingSources input, Path cacheDir) throws IOException {
    // Hash and parse the exact same bytes. Failure to read the game must never use stale data.
    String digest = input.digest();
    Path file = cacheDir.resolve(FILE);
    String diagnostic;
    try {
      var saved = read(file, digest);
      return new Result(saved, true, "HIT");
    } catch (NoSuchFileException e) {
      diagnostic = "COLD";
    } catch (IOException | SecurityException e) {
      diagnostic = "REBUILD " + e;
    }
    var current = RoleBindings.discover(input);
    try {
      publish(file, encode(current, digest));
    } catch (IOException | SecurityException e) {
      diagnostic += "; CACHE_UNWRITABLE " + e;
    }
    return new Result(current, false, diagnostic);
  }
}
