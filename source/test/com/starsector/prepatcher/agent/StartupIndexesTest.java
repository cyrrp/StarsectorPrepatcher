package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.StarsectorPrepatcherFactionTagIndex;
import com.fs.starfarer.api.StarsectorPrepatcherRuleIdIndex;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.rules.RuleAPI;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.objectweb.asm.tree.*;

public final class StartupIndexesTest {
  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    rules();
    factions();
    var config = Files.createTempFile("startup-indexes", ".properties");
    try {
      for (String file : args) {
        try (var jar = new JarFile(file)) {
          for (String target : List.of(SPEC_STORE, RULES)) {
            var name = target.equals(SPEC_STORE) ? "factionTagIndex" : "ruleIdIndex";
            var input = jar.getInputStream(jar.getJarEntry(target + ".class")).readAllBytes();
            String alone = "patch.startupLogAggregation=false\npatch.rulesLiteralParser=false\n";
            Files.writeString(config, alone + "patch." + name + "=false\n");
            var off = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
            require(off.transform(null, target, null, null, input) == null, "disabled patch " + name);
            for (boolean logs : List.of(false, true)) {
              Files.writeString(config,
                  logs ? "patch.startupLogAggregation=true\npatch.rulesLiteralParser=true\n" : alone);
              var on = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
              var output = apply(on, target, name, input, "APPLIED");
              require(publicApi(readClass(input)).equals(publicApi(readClass(output))), "public members changed");
              verifyClass(output);
              apply(on, target, name, output, "ALREADY_APPLIED");
              VerifiedGameLoader.verify(target, output);
              if (!logs) {
                mutations(on, target, name, input, false);
                mutations(on, target, name, output, true);
                var method = target.equals(SPEC_STORE) ? population(readClass(output)) : fileLoader(readClass(output));
                apply(on, target, name, withoutIndex(output, method.name), "SKIPPED_STRUCTURAL");
                if (target.equals(SPEC_STORE)) {
                  var node = readClass(input);
                  var clause = node.methods.stream()
                      .filter(m -> m.desc.startsWith(
                          "(Lorg/json/JSONObject;Ljava/lang/String;Ljava/lang/String;ZL" + SPEC_STORE + "$"))
                      .findFirst().orElseThrow();
                  annotate(clause, 5);
                  checkHelper(apply(on, target, name, writeClass(node), "APPLIED"), "spp$addFactionSpecs", 6);
                }
              }
            }
          }
        }
      }
    } finally {
      Files.deleteIfExists(config);
    }
    System.out.println("OK rule and faction indexes with logging enabled and disabled");
  }

  private static byte[] apply(PrepatcherTransformer transformer, String target, String name, byte[] input,
      String expected) {
    var status = "starsector.prepatcher.patchStatus." + target.replace('/', '.') + "." + name;
    System.clearProperty(status);
    byte[] result = transformer.transform(null, target, null, null, input);
    require(expected.equals(System.getProperty(status)),
        name + " expected " + expected + ", got " + System.getProperty(status));
    require((result != null) == expected.equals("APPLIED"), "unexpected output for " + expected);
    return result;
  }

  // The verifier used by the agent computes its own frames. The JVM reads the stored frames.
  static byte[] withoutIndex(byte[] bytes, String method) {
    var node = readClassExpanded(bytes);
    for (var m : node.methods) {
      if (!m.name.equals(method)) continue;
      FrameNode frame = null;
      for (var insn : m.instructions) {
        if (insn instanceof FrameNode f) frame = f;
        if (insn instanceof VarInsnNode v && v.getOpcode() == ALOAD && v.var == m.maxLocals - 1 && frame != null
            && !frame.local.isEmpty()) {
          int end = frame.local.size() - 1;
          if (!(frame.local.get(end) instanceof String type)
              || !type.startsWith("com/fs/starfarer/api/StarsectorPrepatcher")
                  && !type.equals("java/util/IdentityHashMap"))
            continue;
          frame.local.set(end, TOP);
          return writeClass(node);
        }
      }
    }
    throw new AssertionError("no index frame in " + method);
  }

  static void annotate(MethodNode method, int count) {
    method.visitParameterAnnotation(0, "Ljava/lang/Deprecated;", true).visitEnd();
    method.visitParameterAnnotation(0, "Ltest/Invisible;", false).visitEnd();
    if (method.parameters == null) for (int i = 0; i < count; i++) method.visitParameter("p" + i, 0);
  }

  static void checkHelper(byte[] bytes, String name, int count) {
    var helper = readClass(bytes).methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
    require(helper.parameters.size() == count && helper.parameters.get(count - 1).access == ACC_SYNTHETIC,
        "index must be the last parameter");
    require(
        helper.visibleAnnotableParameterCount == count && helper.invisibleAnnotableParameterCount == count
            && helper.visibleParameterAnnotations[0].get(0).desc.equals("Ljava/lang/Deprecated;")
            && helper.invisibleParameterAnnotations[0].get(0).desc.equals("Ltest/Invisible;"),
        "helper parameter annotations");
  }

  private static RuleAPI rule(String id) {
    return (RuleAPI) Proxy.newProxyInstance(RuleAPI.class.getClassLoader(), new Class<?>[]{RuleAPI.class},
        (self, m, args) -> switch (m.getName()) {
          case "getId" -> id;
          case "equals" -> self == args[0];
          case "hashCode" -> System.identityHashCode(self);
          default -> throw new AssertionError(m);
        });
  }

  private static void rules() {
    var index = new StarsectorPrepatcherRuleIdIndex();
    var trigger = new LinkedHashSet<RuleAPI>();
    var old = rule("old");
    trigger.add(old);
    for (String id : List.of("Aa", "BB", "aA", "other")) {
      var candidate = rule(id);
      require(!StarsectorPrepatcherRuleIdIndex.previous(trigger, candidate, index).hasNext(), "new id " + id);
      trigger.add(candidate);
      index.published();
    }
    require(StarsectorPrepatcherRuleIdIndex.previous(trigger, rule("Aa"), index).next() == old,
        "original duplicate loop must still run in bucket order");
    // A nested reload replaces one rule between rows without changing the set's size.
    trigger.remove(old);
    trigger.add(rule("replacement"));
    require(StarsectorPrepatcherRuleIdIndex.previous(trigger, rule("replacement"), index).hasNext(),
        "same-size reload hid a duplicate");
    var other = new LinkedHashSet<RuleAPI>();
    other.add(rule("another"));
    require(!StarsectorPrepatcherRuleIdIndex.previous(other, rule("replacement"), index).hasNext(),
        "different trigger");
    var malformed = new LinkedHashSet<RuleAPI>();
    malformed.add(rule(null));
    require(StarsectorPrepatcherRuleIdIndex.previous(malformed, rule("ok"), index).hasNext(), "missing null ID error");
  }

  private static void factions() {
    var settings = Global.getSettings();
    try {
      Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
          new Class<?>[]{SettingsAPI.class}, (ignored, method, args) -> {
            String id = (String) args[0];
            Class<?> type = method.getReturnType();
            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, m, values) -> switch (m.getName()) {
                  case "isAlwaysUnlocked" -> id.equals("free");
                  case "getTags" -> switch (id) {
                    case "a" -> Set.of("one", "two");
                    case "b" -> Set.of("two");
                    default -> Set.of();
                  };
                  default -> throw new AssertionError(m);
                });
          }));
      var index = new StarsectorPrepatcherFactionTagIndex();
      var ids = new ArrayList<>(List.of("b", "a", "free", "a", "none"));
      var tags = List.of("two", "one", "two");
      for (String kind : List.of("hulls", "fighters", "weapons", "hullMods")) {
        var selected = StarsectorPrepatcherFactionTagIndex.select(ids, tags, kind, index);
        require(selected.equals(kind.equals("hullMods") ? ids.subList(0, 4) : List.of("b", "a", "a")),
            "tag order, duplicate id or unlocked " + kind);
        require(StarsectorPrepatcherFactionTagIndex.select(ids, List.of(), kind, index).isEmpty(), "empty tags");
      }
      require(StarsectorPrepatcherFactionTagIndex.frequency(ids, "one", index).equals(List.of("a", "a")), "frequency");
      java.util.Collections.reverse(ids);
      require(StarsectorPrepatcherFactionTagIndex.select(ids, tags, "hulls", index).equals(List.of("a", "a", "b")),
          "same list in a different order");
    } finally {
      Global.setSettings(settings);
    }
  }

  private static void mutations(PrepatcherTransformer on, String owner, String name, byte[] input, boolean patched) {
    Consumer<Consumer<ClassNode>> reject = change -> {
      var type = readClass(input);
      change.accept(type);
      apply(on, owner, name, writeClass(type), "SKIPPED_STRUCTURAL");
    };
    if (patched) reject.accept(c -> {
      var method = owner.equals(SPEC_STORE) ? population(c) : fileLoader(c);
      var index = (TypeInsnNode) firstExecutable(method);
      calls(method, INVOKESPECIAL, index.desc, "<init>", "()V").get(0).itf = true;
    });
    if (owner.equals(SPEC_STORE)) {
      if (patched) reject
          .accept(c -> calls(population(c), INVOKESTATIC, SPEC_STORE, "spp$addFactionSpecs", null).get(0).itf = true);
      reject.accept(c -> {
        var method = c.methods.stream()
            .filter(m -> m.desc.startsWith("(Lorg/json/JSONObject;Ljava/lang/String;Ljava/lang/String;ZL")
                && (patched == m.name.equals("spp$addFactionSpecs")))
            .findFirst().orElseThrow();
        var test = calls(method, INVOKEINTERFACE, null, null, "(Ljava/lang/String;Ljava/lang/String;)Z").get(0);
        ((JumpInsnNode) nextMeaningful(test)).setOpcode(IFNE);
      });
      reject.accept(c -> {
        var m = population(c);
        var tag = calls(m, INVOKEVIRTUAL, null, "hasTag", "(Ljava/lang/String;)Z").get(0);
        ((JumpInsnNode) nextMeaningful(tag)).setOpcode(IFNE);
      });
      reject.accept(
          c -> calls(population(c), INVOKESTATIC, null, null, "()Ljava/util/Collection;").get(0).name += "$other");
      reject.accept(c -> {
        for (var n : population(c).instructions) {
          if (n instanceof TypeInsnNode t && t.desc.equals(SPEC_STORE + "$18")) t.desc = SPEC_STORE + "$25";
          if (n instanceof MethodInsnNode t && t.owner.equals(SPEC_STORE + "$18")) t.owner = SPEC_STORE + "$25";
        }
      });
      return;
    }
    reject.accept(c -> {
      var m = fileLoader(c);
      var add = calls(m, INVOKEVIRTUAL, "java/util/LinkedHashSet", "add", null).get(0);
      var previous = calls(m, INVOKEVIRTUAL, null, "getId", "()Ljava/lang/String;").get(0);
      int candidate = ((VarInsnNode) previousMeaningful(add)).var;
      var load = (VarInsnNode) previousMeaningful(previous);
      load.var = candidate;
      ((VarInsnNode) previousMeaningful(load)).var = candidate;
    });
    reject.accept(c -> {
      var m = fileLoader(c);
      var previous = calls(m, INVOKEVIRTUAL, null, "getId", "()Ljava/lang/String;").get(1);
      ((JumpInsnNode) nextMeaningful(nextMeaningful(previous))).setOpcode(IFNE);
    });
    if (patched)
      reject.accept(c -> calls(fileLoader(c), INVOKEVIRTUAL, null, "published", "()V").get(0).name = "other");
  }

  private static MethodNode population(ClassNode c) {
    return c.methods.stream().filter(m -> countCalls(m, INVOKEVIRTUAL, null, "getTagFrequency", null) != 0).findFirst()
        .orElseThrow();
  }

  private static MethodNode fileLoader(ClassNode c) {
    return c.methods.stream()
        .filter(m -> m.desc.equals("(Ljava/lang/String;Lcom/fs/starfarer/loading/ResourceLoaderState;)V")).findFirst()
        .orElseThrow();
  }

  private static void require(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }
}
