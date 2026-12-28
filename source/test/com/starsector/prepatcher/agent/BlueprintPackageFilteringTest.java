package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.startup.BlueprintPackageFiltering;
import static com.starsector.prepatcher.agent.startup.BlueprintPackageFiltering.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.starsector.prepatcher.agent.bytecode.Markers;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.*;
import java.util.jar.JarFile;
import org.objectweb.asm.tree.*;

public final class BlueprintPackageFilteringTest {
  private static final String STATUS = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;
  private static final List<String> METHODS = List.of("getShipIds", "getWeaponIds", "getWingIds");
  private static final String DESC = "(Ljava/util/Set;)Ljava/util/List;";
  private static PrepatcherTransformer transformer;

  public static void main(String[] args) throws Throwable {
    var config = Files.createTempFile("blueprint-filter", ".properties");
    try (var api = new JarFile(args[0]); var game = new JarFile(args[1])) {
      freshLists(readClass(read(game, "com/fs/starfarer/settings/StarfarerSettings$1")));
      var original = read(api, TARGET);
      Files.writeString(config, "patch." + ID + "=false\n");
      var off = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
      check(!off.isTargetEnabled(TARGET) && off.transform(null, TARGET, null, null, original) == null, "kill switch");
      Files.writeString(config, "patch." + ID + "=true\n");
      transformer = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
      var before = readClass(original);
      byte[] clean = writeClass(before);
      var patch = new BlueprintPackageFiltering();
      check(patch.match(before).plan != null && Arrays.equals(clean, writeClass(before)), "read-only match");
      var result = transform(original, "APPLIED");
      verifyClass(result);
      var after = readClass(result);
      check(publicApi(before).equals(publicApi(after)) && Markers.hasPatchMarker(after, ID)
          && patch.match(after).alreadyApplied, "postcondition");
      transform(result, "ALREADY_APPLIED");
      mutations(api, original, result);
      var vanilla = define(api, original);
      var patched = define(api, result);
      var old = Global.getSettings();
      try {
        for (String name : METHODS) check(trace(vanilla, name).equals(trace(patched, name)), name);
      } finally {
        Global.setSettings(old);
      }
    } finally {
      Files.deleteIfExists(config);
    }
    System.out
        .println("OK blueprint package filtering, providers, ordering, live calls, repeated matches and mutations");
  }

  private static byte[] read(JarFile jar, String name) throws Exception {
    try (var in = jar.getInputStream(jar.getJarEntry(name + ".class"))) {
      return in.readAllBytes();
    }
  }

  // Verify the actual providers in each distribution. A mod returning a shared list violates this premise.
  private static void freshLists(ClassNode settings) {
    for (String getter : List.of("getAllShipHullSpecs", "getAllWeaponSpecs", "getAllFighterWingSpecs")) {
      var m = requireMethod(settings, getter, "()Ljava/util/List;");
      var start = firstExecutable(m);
      check(start instanceof TypeInsnNode n && n.getOpcode() == NEW && n.desc.equals("java/util/ArrayList"), getter);
      var dup = nextMeaningful(start);
      check(dup.getOpcode() == DUP, getter);
      var init = asMethod(nextMeaningful(dup), getter);
      requireCall(init, INVOKESPECIAL, "java/util/ArrayList", "<init>", "()V", getter);
      var store = requireVar(nextMeaningful(init), ASTORE, getter);
      var exit = only(opcodeReturns(m, ARETURN, getter), getter);
      requireVar(previousMeaningful(exit), ALOAD, store.var, getter);
      for (var ins : m.instructions) {
        if (!(ins instanceof VarInsnNode v) || v.var != store.var || v == store || v == previousMeaningful(exit))
          continue;
        var item = nextMeaningful(v);
        check(v.getOpcode() == ALOAD && item instanceof VarInsnNode local && local.getOpcode() == ALOAD
            && local.var != store.var, getter);
        var add = asMethod(nextMeaningful(item), getter);
        requireCall(add, INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z", getter);
      }
    }
  }

  private static byte[] transform(byte[] data, String status) {
    System.clearProperty(STATUS);
    var result = transformer.transform(null, TARGET, null, null, data);
    check(status.equals(System.getProperty(STATUS)) && (result != null) == "APPLIED".equals(status), status);
    return result;
  }

  private static void mutations(JarFile api, byte[] original, byte[] result) throws Exception {
    // The extra frame is legal until the load of the iterator and remove() disappear.
    var framed = readClassExpanded(original);
    var ship = requireMethod(framed, "getShipIds", DESC);
    var remove = only(calls(ship, INVOKEINTERFACE, "java/util/Iterator", "remove", "()V"), "rejection");
    var debug = new LabelNode();
    ship.instructions.insertBefore(remove, debug);
    ship.instructions.insertBefore(remove, new LineNumberNode(123, debug));
    define(api, transform(writeClass(framed), "APPLIED")).getDeclaredMethods();
    ship.instructions.insertBefore(remove, new FrameNode(F_NEW, 3,
        new Object[]{"java/util/Set", "java/util/List", "java/util/Iterator"}, 1, new Object[]{"java/util/Iterator"}));
    byte[] valid = writeClass(framed);
    define(api, valid).getDeclaredMethods();
    transform(valid, "SKIPPED_STRUCTURAL");

    for (String name : METHODS) {
      var mixed = readClass(result);
      var method = requireMethod(mixed, name, DESC);
      mixed.methods.set(mixed.methods.indexOf(method), requireMethod(readClass(original), name, DESC));
      reject(mixed);
      for (byte[] bytes : List.of(original, result)) {
        var changed = readClass(bytes);
        var m = requireMethod(changed, name, DESC);
        only(calls(m, INVOKEINTERFACE, null, "hasTag", null), name).name = "other";
        reject(changed);

        changed = readClass(bytes);
        m = requireMethod(changed, name, DESC);
        var stop = only(opcodeReturns(m, IF_ICMPNE, name), name);
        ((JumpInsnNode) stop).label = ((JumpInsnNode) opcodeReturns(m, IFNE, name).get(0)).label;
        reject(changed);

        changed = readClass(bytes);
        m = requireMethod(changed, name, DESC);
        var iter = calls(m, INVOKEINTERFACE, "java/util/List", "iterator", null).get(1);
        m.instructions.insertBefore(iter, new InsnNode(DUP));
        m.instructions.insertBefore(iter,
            new MethodInsnNode(INVOKESTATIC, "other/Mod", "publish", "(Ljava/util/List;)V"));
        reject(changed);
      }
      var changed = readClass(result);
      var keep = calls(requireMethod(changed, name, DESC), INVOKEINTERFACE, "java/util/List", "add", null).get(0);
      ((VarInsnNode) previousMeaningful(keep)).var = 0;
      reject(changed);
    }
    var marker = readClass(result);
    marker.fields.removeIf(f -> f.name.equals(Markers.PATCH_MARKER_PREFIX + ID));
    reject(marker);
    var forged = readClass(original);
    Markers.addPatchMarker(forged, ID);
    reject(forged);
  }

  private static void reject(ClassNode node) {
    transform(writeClass(node), "SKIPPED_STRUCTURAL");
  }

  private static Class<?> define(JarFile api, byte[] bytes) throws Exception {
    return new ClassLoader(BlueprintPackageFilteringTest.class.getClassLoader()) {
      Class<?> load() throws Exception {
        var plugin = defineClass(null, bytes, 0, bytes.length);
        for (String suffix : List.of("$1", "$2")) {
          byte[] nested = read(api, TARGET + suffix);
          defineClass(null, nested, 0, nested.length);
        }
        return plugin;
      }
    }.load();
  }

  private static List<Object> trace(Class<?> plugin, String method) throws Throwable {
    var call = MethodHandles.publicLookup().findStatic(plugin, method, MethodType.methodType(List.class, Set.class));
    var trace = new ArrayList<Object>();
    var rows = new ArrayList<Object>();
    Global.setSettings((SettingsAPI) Proxy.newProxyInstance(plugin.getClassLoader(), new Class<?>[]{SettingsAPI.class},
        (proxy, m, args) -> {
          trace.add(m.getName());
          return new ArrayList<>(rows);
        }));
    Class<?> kind = switch (method) {
      case "getShipIds" -> ShipHullSpecAPI.class;
      case "getWingIds" -> FighterWingSpecAPI.class;
      default -> WeaponSpecAPI.class;
    };
    for (String id : List.of("z", "b", "c", "a", "z", "b")) {
      rows.add(Proxy.newProxyInstance(plugin.getClassLoader(), new Class<?>[]{kind}, (self, m, args) -> {
        trace.add(id + "." + m.getName() + Arrays.toString(args));
        return switch (m.getName()) {
          case "getSize" -> WeaponAPI.WeaponSize.values()[id.charAt(0) % 2];
          case "getHullSize" -> ShipAPI.HullSize.values()[id.charAt(0) % 2];
          case "hasTag" -> {
            if ("failure".equals(args[0])) throw new IllegalStateException(id);
            yield Set.of(id, "all").contains(args[0]);
          }
          case "getHullId", "getWeaponId", "getId" -> id;
          default -> throw new AssertionError(m);
        };
      }));
    }
    for (String query : List.of("", "all", "a", "!a", "all,!b", "!z,!b", "!!a", "absent", "a,failure", "failure",
        "all")) {
      Set<String> tags = new LinkedHashSet<>();
      if (!query.isEmpty()) Collections.addAll(tags, query.split(","));
      try {
        @SuppressWarnings("unchecked")
        var ids = (List<String>) call.invokeExact(tags);
        trace.add(List.copyOf(ids));
        ids.add("changed");
      } catch (IllegalStateException e) {
        trace.add("failure " + e.getMessage());
      }
      Collections.rotate(rows, 1);
    }
    return trace;
  }

  private static void check(boolean ok, String detail) {
    if (!ok) throw new AssertionError(detail);
  }
}
