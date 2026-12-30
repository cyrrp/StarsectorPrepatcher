import java.io.OutputStream;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.reflect.AccessFlag;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Offline candidate search. No mods loaded. Field references are examined in the declaring class only. */
public final class StaticScan {
  private static final Pattern TYPE = Pattern
      .compile("Lcom/fs/starfarer/api/combat/(CombatEngine|Ship|Weapon|Missile|DamagingProjectile|CombatEntity)API;");
  private static final Set<String> STRONG = Set.of("java/util/HashMap", "java/util/IdentityHashMap",
      "java/util/HashSet", "java/util/LinkedHashMap", "java/util/ArrayList");
  private static int classes, engines, caches;

  private static void inspect(String id, ClassModel owner) {
    classes++;
    String name = owner.thisClass().asInternalName();
    if (name.startsWith("com/fs/starfarer/api/")) return;
    var fields = new TreeMap<String, String>();
    for (var field : owner.fields()) {
      if (!field.flags().has(AccessFlag.STATIC)) continue;
      String sig = field.findAttribute(Attributes.signature()).map(s -> s.signature().stringValue())
          .orElse(field.fieldType().stringValue());
      if (TYPE.matcher(sig).find()) fields.put(field.fieldName().stringValue(), sig);
    }
    if (fields.isEmpty()) return;
    var sources = new HashMap<String, String>();
    var replaced = new HashSet<String>();
    var reads = new HashMap<String, Set<String>>();
    var cleanup = new TreeSet<String>();
    for (var method : owner.methods()) {
      if (method.code().isEmpty()) continue;
      String caller = method.methodName().stringValue();
      Instruction previous = null;
      for (var element : method.code().get()) {
        if (!(element instanceof Instruction insn)) continue;
        if (insn instanceof FieldInstruction field && field.owner().asInternalName().equals(name)) {
          String key = field.name().stringValue();
          if (field.opcode() == Opcode.GETSTATIC) reads.computeIfAbsent(key, k -> new TreeSet<>()).add(caller);
          if (field.opcode() == Opcode.PUTSTATIC) {
            if (!caller.equals("<clinit>")) replaced.add(key);
            else if (previous instanceof InvokeInstruction call) {
              String type = call.owner().asInternalName();
              if (type.equals("com/fs/starfarer/api/Global") && call.name().equalsString("getCombatEngine"))
                sources.put(key, "Global");
              if (STRONG.contains(type) && call.name().equalsString("<init>"))
                sources.put(key, type.substring(type.lastIndexOf('/') + 1));
            }
          }
        }
        // Owner-level hints only. These calls may clean up an unrelated collection.
        if (insn instanceof InvokeInstruction call && call.owner().asInternalName().startsWith("java/util/")
            && (call.name().equalsString("clear") || call.name().equalsString("remove")))
          cleanup.add(caller);
        previous = insn;
      }
    }
    for (String key : fields.keySet()) {
      String source = sources.get(key);
      if (source == null || replaced.contains(key)) continue;
      if (source.equals("Global")) engines++;
      else caches++;
      System.out.printf("%s\t%s\t%s\t%s\t%s\t%s%n", source, id, name, key, reads.getOrDefault(key, Set.of()), cleanup);
    }
  }

  public static void main(String[] args) throws Exception {
    var mods = Path.of(args[0]);
    var run = Path.of(args[1]);
    var manifest = run.resolve("loaded-jars.tsv");
    var hashes = Files.exists(manifest) ? Files.readAllLines(manifest) : null;
    var digest = MessageDigest.getInstance("SHA-256");
    var cf = ClassFile.of();
    int jars = 0;
    System.out.println("initializer\tmod\towner\tfield\treaders\townerClearOrRemove");
    for (var row : Files.readAllLines(run.resolve("loaded-mods.tsv")).reversed()) {
      var f = row.split("\t", -1);
      if (f.length != 5) throw new IllegalArgumentException(row);
      var folder = f[0].equals("starsector_prepatcher") ? Path.of(args[2]) : mods.resolve(f[1]);
      if (f[4].isEmpty()) continue;
      for (var jar : f[4].split("[|]")) {
        var path = folder.resolve(jar);
        if (hashes != null) {
          try (var in = new DigestInputStream(Files.newInputStream(path), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
          }
          String expected = hashes.get(jars);
          if (!expected.startsWith(HexFormat.of().formatHex(digest.digest()) + "\t")
              || !expected.endsWith("/mods/" + f[1] + "/" + jar))
            throw new IllegalStateException("Changed JAR " + path);
        }
        jars++;
        try (var file = new JarFile(path.toFile(), false)) {
          for (var entry : Collections.list(file.entries())) {
            if (!entry.getName().endsWith(".class") || entry.getName().startsWith("META-INF/")) continue;
            try (var in = file.getInputStream(entry)) {
              inspect(f[0], cf.parse(in.readAllBytes()));
            }
          }
        }
      }
    }
    if (hashes != null && hashes.size() != jars) throw new IllegalStateException("JAR count differs");
    System.err.printf("Candidates only, including duplicates. jars=%d classes=%d SHA-256=%s engines=%d caches=%d%n",
        jars, classes, hashes == null ? "absent" : "verified", engines, caches);
  }
}
