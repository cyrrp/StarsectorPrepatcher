package com.starsector.prepatcher.agent;

import java.io.IOException;
import java.io.File;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.Opcodes;

/** Local discovery, scoped refusal and cache lifecycle on an unmodified game installation. */
public final class BindingCacheTest {
  private static final String STATE = "com/fs/starfarer/campaign/CampaignState.class";

  public static void main(String[] args) throws Exception {
    if (args.length != 3) throw new IllegalArgumentException("Expected game JAR, agent JAR and aggressive config");
    Path jar = Path.of(args[0]);
    Path work = Files.createTempDirectory("spp-bindings-");
    try {
      check(jar, work);
      actualAgent(jar, Path.of(args[1]), Path.of(args[2]), work.resolve("partial"));
    } finally {
      try (Stream<Path> files = Files.walk(work)) {
        for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
      }
    }
    System.out
        .println("OK binding cache, content and resolver changes, shadow order, partial hit, corruption, unwritable");
  }

  private static void actualAgent(Path jar, Path agent, Path config, Path work) throws Exception {
    Path copy = Files.copy(agent, Files.createDirectories(work.resolve("agent")).resolve(agent.getFileName()));
    String fleet = "com/fs/starfarer/campaign/fleet/CampaignFleet.class";
    var node = new ClassNode();
    try (var game = new JarFile(jar.toFile()); var in = game.getInputStream(game.getJarEntry(fleet))) {
      new ClassReader(in).accept(node, 0);
    }
    String type =
        node.fields.stream().filter(f -> f.name.equals("sensorRangeIndicator")).findFirst().orElseThrow().desc;
    for (var m : node.methods) if (m.name.equals("advance") && m.desc.equals("(F)V")) {
      for (var i : m.instructions)
        if (i instanceof MethodInsnNode call && call.desc.equals("(F)V") && type.equals("L" + call.owner + ";"))
          m.instructions.insertBefore(i, new InsnNode(Opcodes.NOP));
    }
    ClassWriter writer = new ClassWriter(0);
    node.accept(writer);
    Path overlay = work.resolve("overlay");
    Files.createDirectories(overlay.resolve(fleet).getParent());
    Files.write(overlay.resolve(fleet), writer.toByteArray());
    // Omit raw build classes so the child sees only the packaged agent and its real payload.
    String tests =
        Path.of(BindingCacheTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    StringJoiner cp = new StringJoiner(File.pathSeparator).add(tests).add(overlay.toString());
    for (String entry : System.getProperty("java.class.path").split(File.pathSeparator))
      if (entry.endsWith(".jar")) cp.add(entry);
    for (String state : List.of("standalone", "COLD", "HIT")) {
      Process child = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
          Runtime.version().feature() < 27 ? "-Xverify:none" : "-Xverify:all",
          "-javaagent:" + copy + "=" + config.toAbsolutePath(), "-cp",
          state.equals("standalone") ? tests : cp.toString(),
          "com.starsector.prepatcher.runtime.NativeRuntimeLinkageSmokeTest", copy.toString(), "--missing-sensor", state)
          .redirectErrorStream(true).start();
      String output = new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
      require(child.waitFor() == 0, "Partial agent " + state + " failed: " + output);
      System.out.println("OK actual agent " + state);
    }
  }

  private static void check(Path jar, Path work) throws Exception {
    Path cache = work.resolve("cache"), file = cache.resolve("bindings.cache");
    var source = BindingSources.read(jar, List.of());
    var cold = BindingCache.load(source, cache);
    require(!cold.hit() && cold.bindings().issues.isEmpty(), cold.diagnostic() + " " + cold.bindings().issues);
    var warm = BindingCache.load(source, cache);
    require(warm.hit() && warm.bindings().rows().equals(cold.bindings().rows()), "changed cached result");
    require(Files.size(file) <= BindingCache.LIMIT, "unbounded cache file");
    var failed = BindingCache.load(source, file);
    require(failed.diagnostic().contains("CACHE_UNWRITABLE") && failed.bindings().rows().equals(warm.bindings().rows()),
        "cache write error discarded discovered roles");
    // Mutate only a local ZIP timestamp, preserving both file length and filesystem modification time.
    Path copy = Files.copy(jar, work.resolve("copy.jar"));
    Path alias = Files.createLink(work.resolve("alias.jar"), copy);
    String cp = String.join(File.pathSeparator, work.toString(), alias.toString(), cache.toString());
    require(BindingSources.preceding(copy, cp).equals(Set.of(work)), "read beyond aliased game JAR");
    var stamp = Files.getLastModifiedTime(copy);
    byte[] changed = Files.readAllBytes(copy);
    changed[10] ^= 1;
    Files.write(copy, changed);
    Files.setLastModifiedTime(copy, stamp);
    require(!BindingCache.load(BindingSources.read(copy, List.of()), cache).hit(), "same-size stale input");
    Files.delete(copy);
    try {
      BindingCache.load(BindingSources.read(copy, List.of()), cache);
      throw new AssertionError("cache used instead of the missing input");
    } catch (NoSuchFileException expected) {}
    // Replacing an installation in place can leave an earlier cache behind.
    require(!BindingCache.load(source, cache).hit(), "wrong installation hit");
    byte[] saved = Files.readAllBytes(file);
    byte[] corrupt = saved.clone();
    corrupt[corrupt.length - 1] ^= 1;
    rejectSnapshot(source, cache, corrupt, "Checksum");
    rejectSnapshot(source, cache, new byte[BindingCache.LIMIT + 1], "size");
    byte[] schema = saved.clone();
    schema[2] ^= 1;
    rejectSnapshot(source, cache, checksum(schema), "Schema changed");
    // Change the implementation digest with a valid checksum and the same game content.
    byte[] stale = saved.clone();
    try (var in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(stale))) {
      in.readUTF();
      in.readUTF();
      stale[stale.length - in.available() + 2] ^= 1;
    }
    rejectSnapshot(source, cache, checksum(stale), "Resolver changed");
    var malformed = new RoleBindings(List.of("M\ta/b\tread\t(V)J\tmethod"), Map.of(), cold.bindings().starfield);
    rejectSnapshot(source, cache, BindingCache.encode(malformed, source.digest()), "descriptor");
    var duplicate = new RoleBindings(List.of("C\ta\tc", "C\tb\tc"), Map.of(), cold.bindings().starfield);
    rejectSnapshot(source, cache, BindingCache.encode(duplicate, source.digest()), "duplicate binding");

    byte[] original;
    try (var jf = new JarFile(jar.toFile()); var in = jf.getInputStream(jf.getJarEntry(STATE))) {
      original = in.readAllBytes();
    }
    ClassNode node = new ClassNode();
    new ClassReader(original).accept(node, 0);
    for (var method : node.methods) if (method.name.equals("advance")) for (var insn : method.instructions)
      if (insn instanceof MethodInsnNode call && call.owner.equals(RoleDiscovery.ENGINE) && call.name.equals("advance"))
        call.name = "differentCall";
    var writer = new ClassWriter(0);
    node.accept(writer);
    Path valid = work.resolve("valid"), invalid = work.resolve("invalid");
    Files.createDirectories(valid.resolve(STATE).getParent());
    Files.createDirectories(invalid.resolve(STATE).getParent());
    Files.write(valid.resolve(STATE), original);
    Files.write(invalid.resolve(STATE), writer.toByteArray());
    var shadow = BindingCache.load(BindingSources.read(jar, List.of(valid, invalid)), cache);
    require(!shadow.hit() && shadow.bindings().issues.isEmpty(), "duplicate shadow changed the winner");
    var missing = BindingSources.read(jar, List.of(invalid, valid));
    var rejected = BindingCache.load(missing, cache);
    require(!rejected.hit(), "order change did not invalidate cache");
    var hit = BindingCache.load(missing, cache);
    require(hit.hit() && hit.bindings().issues.equals(rejected.bindings().issues), "missing partial cache entry");
    require(
        hit.bindings().issues.equals(
            Map.of("campaign.state.advance", "NO_MATCH", "campaign.advance", "DEPENDENCY campaign.state.advance")),
        "wrong scope " + hit.bindings().issues);
    require(!BindingCache.load(source, cache).hit(), "removed shadow was cached");
  }

  private static byte[] checksum(byte[] bytes) throws Exception {
    var md = MessageDigest.getInstance("SHA-256");
    md.update(bytes, 0, bytes.length - 32);
    System.arraycopy(md.digest(), 0, bytes, bytes.length - 32, 32);
    return bytes;
  }

  private static void rejectSnapshot(BindingSources source, Path cache, byte[] bytes, String cause) throws IOException {
    Files.write(cache.resolve("bindings.cache"), bytes);
    var result = BindingCache.load(source, cache);
    require(!result.hit() && result.diagnostic().contains(cause), result.diagnostic());
    require(BindingCache.load(source, cache).hit(), "rebuild not persisted");
  }
  private static void require(boolean ok, String reason) {
    if (!ok) throw new AssertionError(reason);
  }
}
