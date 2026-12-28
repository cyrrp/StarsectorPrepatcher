package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.startup.AshLibShipVariants.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.starsector.prepatcher.agent.startup.AshLibShipVariants;
import java.io.*;
import java.lang.invoke.*;
import java.lang.reflect.Proxy;
import java.net.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BiFunction;
import org.json.JSONObject;
import org.objectweb.asm.tree.*;

/** Actual AshLib jar, original and transformed, loaded in separate mod loaders. */
public final class AshLibShipVariantsTest {
  private static final String MISC = "ashlib/data/plugins/misc/AshMisc";
  private static final ClassLoader RUNTIME = AshLibShipVariantsTest.class.getClassLoader();
  private static PrepatcherTransformer transformer;
  private static final String STATUS = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;

  public static void main(String[] args) throws Throwable {
    var jar = Path.of(args[0]).toUri().toURL();
    var config = Files.createTempFile("ashlib-ship-variants", ".properties");
    var old = Global.getSettings();
    try (var loader = new URLClassLoader(new URL[]{jar}, RUNTIME)) {
      check(visible(loader, RUNTIME) && !visible(new ClassLoader(null) {}, RUNTIME), "runtime loader");
      check(!visible(new ClassLoader(loader) {
        @Override
        public Class<?> loadClass(String name) throws ClassNotFoundException {
          if (name.endsWith(".ShipHullSpecAPI")) throw new ClassNotFoundException(name);
          return super.loadClass(name);
        }
      }, RUNTIME), "hidden hull type");
      byte[] before = resource(loader, TARGET);
      var node = readClass(before);
      var clean = writeClass(node);
      var patch = new AshLibShipVariants(loader);
      check(patch.match(node).plan != null && Arrays.equals(clean, writeClass(node)), "matcher purity");
      Files.writeString(config, "patch." + ID + "=false\n");
      var disabled = new PrepatcherTransformer(PrepatcherConfig.load(config), RUNTIME, null);
      check(!disabled.isTargetEnabled(TARGET) && disabled.transform(loader, TARGET, null, null, before) == null, "off");
      Files.writeString(config, "patch." + ID + "=true\n");
      transformer = new PrepatcherTransformer(PrepatcherConfig.load(config), RUNTIME, null);
      transform(new ClassLoader(null) {}, before, "SKIPPED_LOADER");
      byte[] after = transform(loader, before, "APPLIED");
      verifyClass(after);
      check(publicApi(node).equals(publicApi(readClass(after))) && patch.match(readClass(after)).alreadyApplied,
          "postcondition");
      transform(loader, after, "ALREADY_APPLIED");
      transform(loader, StartupIndexesTest.withoutIndex(after, "populateRenderInfoRepo"), "SKIPPED_STRUCTURAL");
      var annotated = readClass(before);
      StartupIndexesTest
          .annotate(annotated.methods.stream().filter(m -> m.name.equals("populateShip")).findFirst().orElseThrow(), 1);
      StartupIndexesTest.checkHelper(transform(loader, writeClass(annotated), "APPLIED"), "spp$populateShip", 2);
      mutations(loader, before, after);
      List<Object> reference = replay(jar, before);
      check(reference.equals(replay(jar, after)), "ordered file choices or published ship data");
      compare(loader);
    } finally {
      Global.setSettings(old);
      Files.deleteIfExists(config);
    }
    System.out.println("OK AshLib ship render variants, loader, mutations, direct calls, errors and rebuilds");
  }

  private static byte[] resource(ClassLoader loader, String name) throws IOException {
    try (var in = loader.getResourceAsStream(name + ".class")) {
      return in.readAllBytes();
    }
  }

  private static byte[] transform(ClassLoader loader, byte[] input, String status) {
    System.clearProperty(STATUS);
    var result = transformer.transform(loader, TARGET, null, null, input);
    check(status.equals(System.getProperty(STATUS)) && (result != null) == "APPLIED".equals(status),
        status + " got " + System.getProperty(STATUS));
    return result;
  }

  private static void mutations(ClassLoader loader, byte[] original, byte[] output) throws IOException {
    for (byte[] bytes : List.of(original, output)) {
      for (String name : List.of("getAllShipHullSpecs", "getBaseHull", "getVaraint")) {
        var node = readClass(bytes);
        var call =
            node.methods.stream().flatMap(m -> calls(m, -1, null, name, null).stream()).findFirst().orElseThrow();
        call.name += "Changed";
        transform(loader, writeClass(node), "SKIPPED_STRUCTURAL");
      }
      var node = readClass(bytes);
      var m = methods(node, "populateRenderInfoRepo", "()V").get(0);
      var loop = calls(m, INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z").get(0);
      ((JumpInsnNode) nextMeaningful(loop)).setOpcode(IFNE);
      transform(loader, writeClass(node), "SKIPPED_STRUCTURAL");
      for (String name : List.of("getVariantFilePath", "getHullId", "equalsIgnoreCase", "suffix", "null-path")) {
        var misc = readClass(resource(loader, MISC));
        var lookup = misc.methods.stream().filter(x -> x.name.equals("getVaraint")).findFirst().orElseThrow();
        if (name.equals("suffix")) {
          for (var n : lookup.instructions)
            if (n instanceof InvokeDynamicInsnNode concat) concat.bsmArgs[0] = "\u0001_X";
        } else if (name.equals("null-path")) {
          var path = calls(lookup, INVOKEINTERFACE, null, "getVariantFilePath", null).get(0);
          ((JumpInsnNode) nextMeaningful(path)).setOpcode(IFNULL);
        } else calls(lookup, -1, null, name, null).get(0).name += "Changed";
        transform(new ClassLoader(loader) {
          @Override
          public InputStream getResourceAsStream(String resource) {
            return resource.equals(MISC + ".class") ? new ByteArrayInputStream(writeClass(misc))
                : super.getResourceAsStream(resource);
          }
        }, bytes, "SKIPPED_STRUCTURAL");
      }
    }
    for (int i = 0; i < 3; i++) {
      var node = readClass(output);
      var helper = node.methods.stream().filter(m -> m.name.equals("spp$populateShip")).findFirst().orElseThrow();
      var call = calls(helper, INVOKESTATIC, null, "find", null).get(i);
      ((VarInsnNode) previousMeaningful(previousMeaningful(call))).var = 0;
      transform(loader, writeClass(node), "SKIPPED_STRUCTURAL");
    }
  }

  private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> call) {
    return type.cast(
        Proxy.newProxyInstance(RUNTIME, new Class<?>[]{type}, (p, method, args) -> call.apply(method.getName(), args)));
  }

  private static ShipHullSpecAPI hull(String id) {
    return stub(ShipHullSpecAPI.class, (method, args) -> switch (method) {
      case "getHullId", "getBaseHullId" -> id;
      case "getBaseHull" -> "broken".equals(id) ? null : hull("base");
      case "getShipFilePath" -> "data/hulls/" + id + ".ship";
      case "getHints" -> EnumSet.of(ShipHullSpecAPI.ShipTypeHints.STATION);
      default -> throw new AssertionError(method);
    });
  }

  private static final class Registry {
    final List<ShipHullSpecAPI> queries = new ArrayList<>();
    final Map<String, ShipVariantAPI> variants = new LinkedHashMap<>();
    final List<Object> reads = new ArrayList<>();
    int lists, visits;
    final SettingsAPI settings = stub(SettingsAPI.class, (method, args) -> switch (method) {
      case "getAllShipHullSpecs" -> new ArrayList<>(queries);
      case "getAllVariantIds" -> {
        lists++;
        yield new ArrayList<>(variants.keySet());
      }
      case "getHullSpec" -> hull((String) args[0]);
      case "getVariant" -> {
        visits++;
        if ("fault".equals(args[0])) throw new IllegalStateException("variant");
        yield variants.get(args[0]);
      }
      case "getAllFighterWingSpecs" -> List.of();
      case "loadJSON" -> {
        reads.add(args[0]);
        try {
          yield new JSONObject("{width:128,height:128,center:[0,0],weaponSlots:[],builtInWeapons:{},modules:[]}");
        } catch (Exception failure) {
          throw new AssertionError(failure);
        }
      }
      default -> throw new AssertionError(method);
    });

    void put(String id, String hull, boolean file) {
      var spec = hull(hull);
      variants.put(id, stub(ShipVariantAPI.class, (method, args) -> switch (method) {
        case "getVariantFilePath" -> file ? "data/variants/" + id + ".variant" : null;
        case "getHullSpec" -> spec;
        default -> throw new AssertionError(method);
      }));
    }
  }

  private static List<Object> replay(URL jar, byte[] bytes) throws Exception {
    try (var loader = new URLClassLoader(new URL[]{jar}, RUNTIME) {
      Class<?> repo() {
        return defineClass(null, bytes, 0, bytes.length);
      }
    }) {
      var registry = new Registry();
      Global.setSettings(registry.settings);
      var repo = loader.repo();
      var pass = repo.getMethod("populateRenderInfoRepo");
      var map = (Map<?, ?>) repo.getField("renderInfoRepo").get(null);
      for (String id : List.of("base", "a", "A", "b", "broken", "c", "a", "ignored", "I"))
        registry.queries.add(hull(id));
      registry.put("base1", "base", true);
      registry.put("a0", "a", false);
      registry.put("a1", "a", true);
      registry.put("a2", "a", true);
      registry.put("B_huLL", "ignored", false);
      registry.put("b_Hull", "ignored", true);
      registry.put("İ_HuLL", "other", true);
      registry.put("c_Hull", "other", true);
      registry.put("c1", "c", true);
      for (int i = 0; i < 3; i++) {
        map.clear();
        pass.invoke(null);
        check(map.containsKey("a") && !map.containsKey("broken"), "ship publish or missing base");
        registry.reads.add(new ArrayList<>(map.keySet()));
        if (i == 0) {
          registry.put("a1", "a", false);
          repo.getMethod("populateShip", ShipHullSpecAPI.class).invoke(null, hull("a"));
          check(registry.reads.contains("data/variants/a2.variant"), "direct public call");
          registry.put("base1", "other", true);
          registry.put("base2", "base", true);
        }
        if (i == 1) registry.put("fault", "invalid", false);
      }
      return registry.reads;
    }
  }

  private static void compare(ClassLoader loader) throws Throwable {
    var misc = Class.forName(MISC.replace('/', '.'), true, loader);
    var original = MethodHandles.publicLookup().findStatic(misc, "getVaraint",
        MethodType.methodType(String.class, ShipHullSpecAPI.class));
    var r = new Registry();
    Global.setSettings(r.settings);
    var index = new StarsectorPrepatcherShipVariants();
    r.put("one", "a", true);
    r.put("fault", "b", true);
    check("one".equals(StarsectorPrepatcherShipVariants.find(hull("a"), index, original)) && r.visits == 1
        && r.lists == 1, "read past first match");
    for (int i = 0; i < 2; i++) {
      try {
        StarsectorPrepatcherShipVariants.find(hull("b"), index, original);
        throw new AssertionError("fault skipped");
      } catch (IllegalStateException expected) {
        check("variant".equals(expected.getMessage()), "wrong failure");
      }
    }
    r.variants.remove("fault");
    r.put("fixed", "b", true);
    check("fixed".equals(StarsectorPrepatcherShipVariants.find(hull("b"), index, original)), "recovery");
    var second = new Registry();
    Global.setSettings(second.settings);
    second.put("I_HULL", "other", false);
    second.put("i_hull", "other", true);
    second.put("changed", "b", true);
    second.put("İ_hull", "third", true);
    second.put("ß_hull", "ß", false);
    second.put("Г_Hull", "Г", false);
    for (String id : List.of("I", "i", "İ", "ı", "ß", "ẞ", "г", "abc", "b", "other", "third", "b")) {
      var spec = hull(id);
      String wanted = (String) original.invokeExact(spec);
      check(Objects.equals(wanted, StarsectorPrepatcherShipVariants.find(spec, index, original)), "id " + id);
    }
  }

  private static void check(boolean ok, String label) {
    if (!ok) throw new AssertionError(label);
  }
}
