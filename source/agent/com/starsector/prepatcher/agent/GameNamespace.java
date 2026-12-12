package com.starsector.prepatcher.agent;

import java.nio.file.*;
import java.io.*;
import org.objectweb.asm.tree.ClassNode;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;

/** Reversible namespace transport around the ENTIRE atomic patch pipeline. */
final class GameNamespace {
  private static final GameNamespace IDENTITY = new GameNamespace();
  private static volatile GameNamespace active;
  private final Map<String, String> forward = new HashMap<>(), reverse = new HashMap<>();
  private final Map<String, String> nativeMembers = new HashMap<>(), canonicalMembers = new HashMap<>();
  private final boolean translated;
  private final Map<String, String> issues;
  private final String starfield;
  private static volatile Path cacheDirectory;
  private GameNamespace() {
    translated = false;
    issues = Map.of();
    starfield = null;
  }
  private GameNamespace(RoleBindings bindings) {
    translated = true;
    starfield = bindings.starfield;
    issues = Map.copyOf(bindings.issues);
    var rows = bindings.rows().stream().map(s -> s.split("\t", -1)).toList();
    for (String[] p : rows) if (p[0].equals("C")) {
      putUnique(forward, p[1], p[2]);
      putUnique(reverse, p[2], p[1]);
    }
    Remapper f = remapper(false, false, null);
    for (String[] p : rows) if (p[0].equals("M") || p[0].equals("F")) {
      String nativeDesc = p[0].equals("M") ? f.mapMethodDesc(p[3]) : f.mapDesc(p[3]);
      addMember(nativeMembers, p[0], p[1], p[2], p[3], p[4]);
      addMember(canonicalMembers, p[0], f.map(p[1]), p[4], nativeDesc, p[2]);
    }
  }
  private static void putUnique(Map<String, String> map, String key, String value) {
    String old = map.putIfAbsent(key, value);
    if (old != null && !old.equals(value)) throw new IllegalArgumentException("Non-bijective role mapping: " + key);
  }
  private static void addMember(Map<String, String> map, String kind, String owner, String name, String desc,
      String target) {
    putUnique(map, kind + '\t' + owner + '\t' + name + '\t' + desc, target);
    // FR/Java27 repair illegal dotted names before this pipeline.
    if (name.contains("."))
      putUnique(map, kind + '\t' + owner + '\t' + name.replace('.', '_') + '\t' + desc, target.replace('.', '_'));
  }
  static GameNamespace from(RoleBindings bindings) {
    return new GameNamespace(bindings);
  }
  static void initialize(Path directory) {
    cacheDirectory = directory;
    current(false);
  }
  boolean available(String id) {
    return !issues.containsKey(id);
  }
  String starfieldTarget() {
    return starfield == null ? null : canonicalName(starfield);
  }
  static GameNamespace current() {
    return current(false);
  }
  static GameNamespace forRuntimeInstallation() {
    return current(true);
  }

  private static GameNamespace current(boolean gamePresent) {
    GameNamespace result = active;
    if (result != null) return result;
    synchronized (GameNamespace.class) {
      if (active != null) return active;
      try {
        var source = BindingSources.installed();
        if (source == null) {
          if (gamePresent) throw new IllegalStateException("Missing campaign engine resource");
          return IDENTITY;
        }
        RoleBindings bindings;
        if (cacheDirectory == null) bindings = RoleBindings.discover(source);
        else {
          var cache = BindingCache.load(source, cacheDirectory);
          bindings = cache.bindings();
          System.setProperty("starsector.prepatcher.bindingCache", cache.diagnostic());
          PrepatcherLog.info("Native binding cache " + cache.diagnostic());
        }
        result = from(bindings);
        bindings.publish();
        System.setProperty("starsector.prepatcher.gameNamespace", "structural");
        for (var issue : bindings.issues.entrySet()) {
          System.setProperty("starsector.prepatcher.binding." + issue.getKey(), issue.getValue());
          PrepatcherLog.warn("Unavailable native role " + issue.getKey() + " " + issue.getValue());
        }
        active = result;
        return result;
      } catch (IOException e) {
        throw new IllegalStateException("Cannot read Starsector bindings: " + e.getMessage(), e);
      }
    }
  }
  String nativeMethodName(String owner, String name, String desc) {
    return nativeMembers.getOrDefault("M\t" + owner + '\t' + name + '\t' + desc, name);
  }
  String canonicalName(String nativeName) {
    return reverse.getOrDefault(nativeName, nativeName);
  }
  String nativeName(String canonicalName) {
    return forward.getOrDefault(canonicalName, canonicalName);
  }
  byte[] toCanonical(byte[] bytes) {
    return translated ? remap(bytes, true, false) : bytes;
  }
  byte[] toNative(byte[] bytes) {
    return translated ? remap(bytes, false, false) : bytes;
  }
  byte[] toNativeRuntime(byte[] bytes, boolean repairNames, byte[] nativeInput) {
    byte[] nativeBytes = toNative(bytes);
    if (translated && repairNames)
      return IllegalObfuscatedMemberNameRepair.repair(new ClassReader(nativeBytes).getClassName(), nativeBytes);
    return translated && Runtime.version().feature() < 27 ? preserveIncomingMemberNames(nativeInput, nativeBytes)
        : repairNative(nativeBytes);
  }
  private static byte[] preserveIncomingMemberNames(byte[] input, byte[] output) {
    Set<String> incoming = new HashSet<>();
    Remapper collect = new Remapper(Opcodes.ASM9) {
      private String member(String kind, String owner, String name, String desc) {
        if (name.indexOf('.') >= 0 || name.indexOf('_') >= 0)
          incoming.add(kind + '\t' + owner + '\t' + name + '\t' + desc);
        return name;
      }
      @Override
      public String mapMethodName(String o, String n, String d) {
        return member("M", o, n, d);
      }
      @Override
      public String mapFieldName(String o, String n, String d) {
        return member("F", o, n, d);
      }
    };
    // Collect declarations and references, including handles in bootstrap arguments.
    new ClassReader(input).accept(new ClassRemapper(new ClassWriter(0), collect), 0);
    boolean[] changed = {false};
    Remapper preserve = new Remapper(Opcodes.ASM9) {
      private String member(String kind, String owner, String name, String desc) {
        if (name.indexOf('.') < 0) return name;
        String key = kind + '\t' + owner + '\t';
        String repaired = name.replace('.', '_');
        // An actually present dotted symbol wins over a similarly named repaired one.
        if (!incoming.contains(key + name + '\t' + desc) && incoming.contains(key + repaired + '\t' + desc)) {
          changed[0] = true;
          return repaired;
        }
        return name;
      }
      @Override
      public String mapMethodName(String o, String n, String d) {
        return member("M", o, n, d);
      }
      @Override
      public String mapFieldName(String o, String n, String d) {
        return member("F", o, n, d);
      }
    };
    ClassWriter writer = new ClassWriter(0);
    new ClassReader(output).accept(new ClassRemapper(writer, preserve), 0);
    return changed[0] ? writer.toByteArray() : output;
  }
  byte[] runtimePayload(byte[] bytes) {
    if (!translated) return bytes;
    if (!available("sensor.advance")) {
      ClassReader reader = new ClassReader(bytes);
      if (reader.getClassName().equals("com/fs/starfarer/api/StarsectorPrepatcherPresentationHooks")) {
        // A missing receiver must not make unrelated helpers fail method resolution.
        var node = new ClassNode();
        reader.accept(node, 0);
        node.methods.removeIf(m -> m.name.equals("advanceSensorRangeIndicator"));
        var writer = new ClassWriter(0);
        node.accept(writer);
        bytes = writer.toByteArray();
      }
    }
    return repairNative(remap(bytes, false, true));
  }
  private byte[] repairNative(byte[] bytes) {
    // A canonical legal name may map to a dotted native name. FR already ran
    // before us, so do not reintroduce illegal names after its repair pass.
    return translated && Runtime.version().feature() >= 27
        ? IllegalObfuscatedMemberNameRepair.repair(new ClassReader(bytes).getClassName(), bytes) : bytes;
  }
  private byte[] remap(byte[] bytes, boolean canonical, boolean strings) {
    ClassReader reader = new ClassReader(bytes);
    ClassWriter writer = new ClassWriter(0);
    reader.accept(new ClassRemapper(writer, remapper(canonical, strings, reader.getClassName())), 0);
    return writer.toByteArray();
  }
  private Remapper remapper(boolean canonical, boolean strings, String payloadName) {
    Map<String, String> names = canonical ? reverse : forward, members = canonical ? canonicalMembers : nativeMembers;
    return new Remapper(Opcodes.ASM9) {
      @Override
      public String map(String n) {
        return names.getOrDefault(n, n);
      }
      @Override
      public String mapMethodName(String o, String n, String d) {
        return members.getOrDefault("M\t" + o + '\t' + n + '\t' + d, n);
      }
      @Override
      public String mapFieldName(String o, String n, String d) {
        return members.getOrDefault("F\t" + o + '\t' + n + '\t' + d, n);
      }
      @Override
      public Object mapValue(Object value) {
        if (strings && value instanceof String text) {
          if (text.equals("new")
              && "com/fs/starfarer/api/StarsectorPrepatcherPresentationHooks$SelectionIndicatorBridge"
                  .equals(payloadName))
            return mapMethodName("com/fs/starfarer/campaign/ui/k", "new", "(F)V");
          String internal = text.replace('.', '/');
          if (names.containsKey(internal)) return text.contains("/") ? map(internal) : map(internal).replace('/', '.');
        }
        return super.mapValue(value);
      }
    };
  }
}
