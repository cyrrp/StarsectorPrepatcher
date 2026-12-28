package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.startup.AoTDProductionVariants.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.util.ListMap;
import com.starsector.prepatcher.agent.startup.AoTDProductionVariants;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BiFunction;
import java.util.jar.JarFile;
import org.json.JSONArray;
import org.objectweb.asm.tree.*;

public final class AoTDProductionVariantsTest {
  private static final String NAME = TARGET.replace('/', '.');
  private static final String STATUS = "starsector.prepatcher.patchStatus." + NAME + "." + ID;
  private static final ClassLoader PARENT = AoTDProductionVariantsTest.class.getClassLoader();
  private static final String METHOD = "generateSpecsForAllStuff";
  private static PrepatcherTransformer transformer;
  private static List<String> all;
  private static int reads;

  public static void main(String[] args) throws Exception {
    var jar = Path.of(args[0]);
    var config = Files.createTempFile("production-variants", ".properties");
    var previous = Global.getSettings();
    try (var source = new JarFile(jar.toFile())) {
      var input = source.getInputStream(source.getJarEntry(TARGET + ".class")).readAllBytes();
      Files.writeString(config, "patch." + ID + "=false\n");
      var disabled = new PrepatcherTransformer(PrepatcherConfig.load(config), PARENT, null);
      check(!disabled.isTargetEnabled(TARGET) && disabled.transform(PARENT, TARGET, null, null, input) == null, "off");
      Files.writeString(config, "patch." + ID + "=true\n");
      transformer = new PrepatcherTransformer(PrepatcherConfig.load(config), PARENT, null);
      transform(input, new ClassLoader(null) {}, "SKIPPED_LOADER");
      var before = readClass(input);
      var clean = writeClass(before);
      var patch = new AoTDProductionVariants();
      check(patch.match(before).plan != null && Arrays.equals(clean, writeClass(before)), "read-only match");
      var bytes = transform(input, new ClassLoader(PARENT) {}, "APPLIED");
      verifyClass(bytes);
      var after = readClass(bytes);
      check(publicApi(before).equals(publicApi(after)) && patch.match(after).alreadyApplied, "postcondition");
      transform(bytes, PARENT, "ALREADY_APPLIED");
      transform(StartupIndexesTest.withoutIndex(bytes, METHOD), PARENT, "SKIPPED_STRUCTURAL");
      mutations(input, false);
      mutations(bytes, true);
      var reference = replay(jar, input, false);
      var actual = replay(jar, bytes, true);
      check(reference.equals(actual), "ordered production specs changed");
      var framed = framedFallback(input);
      check(reference.equals(replay(jar, framed, false)), "invalid framed input");
      var changed = transform(framed, PARENT, "APPLIED");
      check(reference.equals(replay(jar, changed, true)), "framed fallback changed");
      transform(changed, PARENT, "ALREADY_APPLIED");
      System.out.println("OK production variants, original and indexed, two registries, child loader, mutations");
    } finally {
      Global.setSettings(previous);
      Files.deleteIfExists(config);
    }
  }

  // A valid explicit frame on the direct-miss path omits any patch-specific scratch locals.
  // Run the fixture through the JVM. BasicVerifier alone does not enforce the StackMapTable.
  private static byte[] framedFallback(byte[] input) {
    var node = readClassExpanded(input);
    var m = methods(node, METHOD, "()V").get(0);
    var call = calls(m, INVOKEINTERFACE, null, "getAllVariantIds", null).get(0);
    var global = previousMeaningful(call);
    m.instructions.insertBefore(global, new LabelNode());
    m.instructions.insertBefore(global, new FrameNode(F_NEW, 3,
        new Object[]{"java/util/Iterator", "com/fs/starfarer/api/combat/ShipHullSpecAPI", INTEGER}, 0, null));
    return writeClass(node);
  }

  private static byte[] transform(byte[] input, ClassLoader owner, String status) {
    System.clearProperty(STATUS);
    var result = transformer.transform(owner, TARGET, null, null, input);
    check(status.equals(System.getProperty(STATUS)) && (result != null) == "APPLIED".equals(status),
        status + " got " + System.getProperty(STATUS));
    return result;
  }

  private static void mutations(byte[] input, boolean patched) {
    for (String call : List.of("contains", "getHullIdToVariantListMap", "isEmpty",
        patched ? "spp$variantCandidates" : "getAllVariantIds")) {
      var node = readClass(input);
      var method = methods(node, METHOD, "()V").get(0);
      var target = Arrays.stream(method.instructions.toArray())
          .filter(n -> n instanceof MethodInsnNode m && m.name.equals(call)
              && (!call.equals("contains") || m.owner.equals("java/lang/String"))
              && (!call.equals("isEmpty") || m.owner.equals("java/util/List")))
          .findFirst().orElseThrow();
      ((MethodInsnNode) target).name += "Changed";
      transform(writeClass(node), PARENT, "SKIPPED_STRUCTURAL");
    }
    var node = readClass(input);
    var m = methods(node, METHOD, "()V").get(0);
    var test = calls(m, INVOKEVIRTUAL, "java/lang/String", "contains", "(Ljava/lang/CharSequence;)Z").get(0);
    ((JumpInsnNode) nextMeaningful(test)).setOpcode(IFNE);
    transform(writeClass(node), PARENT, "SKIPPED_STRUCTURAL");
    if (patched) {
      node = readClass(input);
      var query =
          calls(methods(node, METHOD, "()V").get(0), INVOKESTATIC, TARGET, "spp$variantCandidates", null).get(0);
      ((VarInsnNode) previousMeaningful(previousMeaningful(query))).var = 0;
      transform(writeClass(node), PARENT, "SKIPPED_STRUCTURAL");
      node = readClass(input);
      var helper = node.methods.stream().filter(h -> h.name.equals("spp$variantCandidates")).findFirst().orElseThrow();
      for (var n : helper.instructions) {
        if (n instanceof IntInsnNode literal && literal.operand == 31) {
          literal.operand++;
          transform(writeClass(node), PARENT, "SKIPPED_STRUCTURAL");
          return;
        }
      }
      throw new AssertionError("missing candidate calculation");
    }
  }

  private static List<List<?>> replay(Path jar, byte[] bytes, boolean indexed) throws Exception {
    var results = new ArrayList<List<?>>();
    try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, PARENT) {
      Class<?> manager() {
        return defineClass(NAME, bytes, 0, bytes.length);
      }
    }) {
      var manager = loader.manager();
      all = new ArrayList<>(List.of("prefixfooBarSuffix", "alpha", "АбВг", "Aa1", "fighter", "tag", "module", "needle",
          "foobar2", "xxxfoo", "foo", "xy", "😀abc🦉", "", "aaaaaaa", "foo"));
      var hulls = new ArrayList<>(List.of("absent", "directOnly", "alpha", "fooBar", "obar", "foobar", "foo", "Bar",
          "e", "ee", "", "Вг", "АбВ", "Aa1", "BB1", "fighter", "tag", "module", "😀", "😀a", "bc🦉", "x", "E", "alpha",
          "ooB", "BarSu", "xxxfooz", "aaaaaaa", "aaaaaaaa"));
      var random = new Random(124);
      for (int i = 0; i < 1000; i++) {
        String id = Long.toUnsignedString(random.nextLong(), 36);
        all.add(id);
        hulls.add(id.substring(i % 3, id.length() - i % 4));
        hulls.add("Z" + id);
      }
      Global.setSettings(settings(hulls));
      for (int pass = 0; pass < 2; pass++) {
        if (pass == 1) all = List.of("absent", "E", "foo", "qx");
        reads = 0;
        manager.getField("loaded").setBoolean(null, false);
        manager.getMethod(METHOD).invoke(null);
        var actual = new ArrayList<>(((Map<?, ?>) manager.getField("shipProdSpecs").get(null)).keySet());
        check(actual.contains("directOnly") && !actual.contains("BB1"), "direct match or collision");
        check(indexed ? reads == 1 : reads > 1000, "unexpected registry reads " + reads);
        results.add(actual);
      }
      check(!results.get(0).equals(results.get(1)), "fixture did not change");
    }
    return results;
  }

  @SuppressWarnings("unchecked")
  private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> callback) {
    return (T) Proxy.newProxyInstance(PARENT, new Class<?>[]{type}, (p, m, a) -> callback.apply(m.getName(), a));
  }

  private static SettingsAPI settings(List<String> hulls) {
    var mods = stub(ModManagerAPI.class, (m, a) -> {
      if (m.equals("isModEnabled")) return false;
      throw new AssertionError(m);
    });
    var specs = new ArrayList<ShipHullSpecAPI>();
    var registry = new HashMap<String, ShipHullSpecAPI>();
    var associations = new ListMap<String>();
    associations.add("directOnly", "exact");
    for (String id : hulls) {
      var ship = stub(ShipHullSpecAPI.class, (m, a) -> switch (m) {
        case "getHullId" -> id;
        case "getBaseValue" -> 12000f;
        case "getHullSize" -> id.equals("fighter") ? ShipAPI.HullSize.FIGHTER : ShipAPI.HullSize.FRIGATE;
        case "hasTag" -> id.equals("tag");
        case "getHints" -> id.equals("module") ? EnumSet.of(ShipHullSpecAPI.ShipTypeHints.MODULE)
            : EnumSet.noneOf(ShipHullSpecAPI.ShipTypeHints.class);
        case "getManufacturer" -> "test";
        default -> throw new AssertionError(m);
      });
      specs.add(ship);
      registry.put(id, ship);
    }
    return stub(SettingsAPI.class, (m, a) -> switch (m) {
      case "getModManager" -> mods;
      case "getHullIdToVariantListMap" -> associations;
      case "getAllShipHullSpecs" -> new ArrayList<>(specs);
      case "getAllVariantIds" -> {
        reads++;
        yield new ArrayList<>(all);
      }
      case "getHullSpec" -> registry.get(a[0]);
      case "getAllWeaponSpecs", "getAllFighterWingSpecs", "getAllCommoditySpecs", "getAllSpecialItemSpecs" -> List.of();
      case "getJSONArray" -> new JSONArray();
      default -> throw new AssertionError(m);
    });
  }

  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }
}
