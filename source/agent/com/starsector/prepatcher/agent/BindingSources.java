package com.starsector.prepatcher.agent;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Ordered, short-lived input snapshot. Only classpath entries ahead of the game JAR can shadow its classes. */
record BindingSources(byte[] game, Map<String, byte[]> preceding) {
  private static final String PROBE = RoleDiscovery.ENGINE + ".class";
  private static final int CLASS_LIMIT = 2 * 1024 * 1024;

  static BindingSources installed() throws IOException {
    var resources = ClassLoader.getSystemResources(PROBE);
    if (!resources.hasMoreElements()) return null;
    Path game = null;
    while (resources.hasMoreElements()) {
      URL resource = resources.nextElement();
      if (resource.openConnection() instanceof JarURLConnection jar) {
        try {
          Path file = Path.of(jar.getJarFileURL().toURI()).toAbsolutePath().normalize();
          if (file.getFileName().toString().equals(RoleDiscovery.JAR)) {
            game = file;
            break;
          }
        } catch (URISyntaxException e) {
          throw new IOException(e);
        }
      }
    }
    if (game == null) throw new IOException("Missing local " + RoleDiscovery.JAR + " for " + PROBE);
    return read(game, preceding(game, System.getProperty("java.class.path", "")));
  }

  static Set<Path> preceding(Path game, String classPath) throws IOException {
    Set<Path> before = new LinkedHashSet<>();
    for (String entry : classPath.split(Pattern.quote(File.pathSeparator), -1)) {
      Path path = Path.of(entry).toAbsolutePath().normalize();
      if (path.equals(game) || (Files.isRegularFile(path) && Files.isSameFile(path, game))) return before;
      before.add(path);
    }
    throw new IOException("Game JAR missing from system class path: " + game);
  }

  static BindingSources read(Path game, Collection<Path> before) throws IOException {
    Map<String, byte[]> earlier = new LinkedHashMap<>();
    for (Path root : before) {
      if (Files.isDirectory(root)) {
        Path folder = root.resolve(RoleDiscovery.BASE);
        if (!Files.isDirectory(folder)) continue;
        try (var stream = Files.walk(folder)) {
          for (Path file : stream.filter(Files::isRegularFile).sorted().toList()) {
            String name = root.relativize(file).toString().replace(File.separatorChar, '/');
            if (candidate(name) && !earlier.containsKey(name)) try (InputStream in = Files.newInputStream(file)) {
              earlier.put(name, readClass(name, in));
            }
          }
        }
      } else if (Files.isRegularFile(root) && root.getFileName().toString().endsWith(".jar")) {
        try (var jar = new JarFile(root.toFile(), false, JarFile.OPEN_READ, Runtime.version())) {
          for (var entries = jar.entries(); entries.hasMoreElements();) {
            String name = entries.nextElement().getName();
            if (candidate(name) && !earlier.containsKey(name))
              try (var in = jar.getInputStream(jar.getJarEntry(name))) {
                earlier.put(name, readClass(name, in));
              }
          }
        }
      }
    }
    return new BindingSources(Files.readAllBytes(game), earlier);
  }

  private static boolean candidate(String name) {
    return name.startsWith(RoleDiscovery.BASE) && !name.startsWith(RoleDiscovery.BASE + "api/")
        && name.endsWith(".class");
  }
  private static byte[] readClass(String name, InputStream in) throws IOException {
    byte[] data = in.readNBytes(CLASS_LIMIT + 1);
    if (data.length > CLASS_LIMIT) throw new IOException("Oversized game class " + name);
    return data;
  }

  String digest() {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      MessageDigest part = MessageDigest.getInstance("SHA-256");
      preceding.forEach((name, bytes) -> {
        md.update(part.digest(name.getBytes(StandardCharsets.UTF_8)));
        md.update(part.digest(bytes));
      });
      md.update(part.digest(RoleDiscovery.JAR.getBytes(StandardCharsets.UTF_8)));
      md.update(part.digest(game));
      return HexFormat.of().formatHex(md.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }
}
