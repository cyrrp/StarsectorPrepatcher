package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.GraphicsLibPerSpriteNormalCache.TARGET;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Mutations.appendInitializedLocalToExpandedFrames;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import java.util.List;
import org.objectweb.asm.tree.*;

/** Pass a private index from the CSV or autogeneration traversal to the three eligibility loops. */
record GraphicsLibPreload(MethodNode auto, MethodNode csv, MethodNode map, MethodNode flags, MethodInsnNode first,
    MethodInsnNode wings, MethodInsnNode missiles) {
  private static final String API = "com/fs/starfarer/api/";
  private static final String SETTINGS = API + "SettingsAPI";
  static final String INDEX = API + "StarsectorPrepatcherPreload";
  static final String MAP = "mapSpriteToMNSWithAutoGen";
  static final String MAP_DESC = "(Ljava/lang/String;Ljava/lang/String;L" + TARGET + "$ObjectType;IZZ)V";
  static final String FLAG_DESC = "(Ljava/lang/String;Ljava/lang/String;)Z";
  private static final String FLAG = "isAlwaysPreload";
  private static final String CREATE = "()Ljava/lang/Object;";
  private static final String SELECT = "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)Ljava/util/List;";
  static String indexed(String desc) {
    return desc.replace(")", "Ljava/lang/Object;)");
  }

  static GraphicsLibPreload plan(ClassNode owner, MethodNode auto, MethodNode map, boolean installed) {
    var csv = requireMethod(owner, "readTextureDataCSVInner", "(Ljava/lang/String;Z)V");
    var flags = requireMethod(owner, FLAG, installed ? indexed(FLAG_DESC) : FLAG_DESC);
    if (csv.access != (ACC_PRIVATE | ACC_STATIC) || auto.access != csv.access || flags.access != csv.access
        || countCalls(owner, -1, INDEX, null, null) != (installed ? 5 : 0)
        || countCalls(owner, -1, TARGET, FLAG, null) != 9)
      throw mismatch("preload members");
    var api = requireMethod(owner, MAP, MAP_DESC);
    if (api.access != (ACC_PUBLIC | ACC_STATIC)) throw mismatch("preload public map");
    if (installed) {
      var code = meaningfulInstructions(api);
      if (map.access != (ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC) || code.size() != 9 || !api.tryCatchBlocks.isEmpty()
          || code.get(6).getOpcode() != ACONST_NULL || code.get(8).getOpcode() != RETURN
          || countCalls(owner, -1, TARGET, MAP, map.desc) != 25)
        throw mismatch("preload wrapper");
      for (int i = 0; i < 6; i++) requireVar(code.get(i), i < 3 ? ALOAD : ILOAD, i, MAP);
      requireCall(asMethod(code.get(7), MAP), INVOKESTATIC, TARGET, MAP, map.desc, MAP);
    }
    int a = local(auto, -1, 25, installed);
    int f = local(flags, 2, 2, installed);
    links(auto, map, 24, a);
    links(csv, flags, 1, local(csv, -1, 1, installed));
    links(map, flags, 8, local(map, 6, 8, installed));
    return new GraphicsLibPreload(auto, csv, map, flags, loop(auto, true, 7, a), loop(flags, true, 3, f),
        loop(flags, false, 0, f));
  }

  private static int local(MethodNode method, int param, int reads, boolean installed) {
    if (!installed) return -1;
    var start = firstExecutable(method);
    if (param < 0) requireCall(asMethod(start, INDEX), INVOKESTATIC, INDEX, "create", CREATE, INDEX);
    else requireVar(start, ALOAD, param, INDEX);
    var store = requireVar(nextMeaningful(start), ASTORE, INDEX);
    if (store.var != method.maxLocals - 1 || store.var <= param || hasExternalControlFlowEntry(method, start, store))
      throw mismatch("preload index initialization");
    for (var n : method.instructions) if (n instanceof VarInsnNode v && v.var == store.var && v != store) {
      requireVar(n, ALOAD, store.var, INDEX);
      reads--;
    }
    if (reads != 0) throw mismatch("preload index escaped");
    return store.var;
  }

  private static void links(MethodNode caller, MethodNode target, int count, int local) {
    var calls = calls(caller, INVOKESTATIC, TARGET, target.name, target.desc);
    requireCount("preload " + target.name, calls.size(), count);
    for (var call : calls) {
      if (call.itf) throw mismatch(target.name);
      if (local >= 0) requireVar(previousMeaningful(call), ALOAD, local, INDEX);
    }
  }

  private static MethodInsnNode loop(MethodNode method, boolean wing, int id, int local) {
    String name = wing ? "wings" : "missiles";
    var source =
        only(
            local < 0
                ? calls(method, INVOKEINTERFACE, SETTINGS,
                    wing ? "getAllFighterWingSpecs" : "getActuallyAllWeaponSpecs", "()Ljava/util/List;")
                : calls(method, INVOKESTATIC, INDEX, name, SELECT),
            name);
    var start = previousMeaningful(source);
    if (local >= 0) {
      requireVar(start, ALOAD, local, INDEX);
      requireVar(start = previousMeaningful(start), ALOAD, id, name);
      start = previousMeaningful(start);
    }
    requireCall(asMethod(start, name), INVOKESTATIC, API + "Global", "getSettings", "()L" + SETTINGS + ";", name);
    var code = meaningfulInstructions(method);
    int i = code.indexOf(source);
    if (code.size() <= i + 28 || source.itf != (local < 0)) throw mismatch("short preload loop");
    requireCall(asMethod(code.get(i + 1), name), INVOKEINTERFACE, "java/util/List", "iterator",
        "()Ljava/util/Iterator;", name);
    chain(code, i + 2, i + 3, i + 6);
    requireCall(asMethod(code.get(i + 4), name), INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z", name);
    var exit = requireJump(code.get(i + 5), IFEQ, "hasNext");
    type(code.get(i + 8), CHECKCAST, wing ? "FighterWingSpecAPI" : "WeaponSpecAPI");
    chain(code, i + 9, i + 10);
    chain(code, i + 12, i + 13, i + (wing ? 15 : 16));
    if (!wing) {
      type(code.get(i + 14), INSTANCEOF, "MissileSpecAPI");
      type(code.get(i + 17), CHECKCAST, "MissileSpecAPI");
      chain(code, i + 18, i + 19);
    }
    requireCall(asMethod(code.get(i + 7), name), INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;",
        name);
    requireCall(asMethod(code.get(i + 11), name), INVOKEINTERFACE,
        API + (wing ? "loading/FighterWingSpecAPI" : "loading/WeaponSpecAPI"),
        wing ? "getVariant" : "getProjectileSpec",
        wing ? "()L" + API + "combat/ShipVariantAPI;" : "()Ljava/lang/Object;", name);
    int h = i + (wing ? 16 : 20);
    requireCall(asMethod(code.get(h), name), INVOKEINTERFACE,
        API + (wing ? "combat/ShipVariantAPI" : "loading/MissileSpecAPI"), "getHullSpec",
        "()L" + API + "combat/ShipHullSpecAPI;", name);
    requireCall(asMethod(code.get(h + 5), name), INVOKEINTERFACE, API + "combat/ShipHullSpecAPI", "getHullId",
        "()Ljava/lang/String;", name);
    requireVar(code.get(h + 6), ALOAD, id, name);
    requireCall(asMethod(code.get(h + 7), name), INVOKEVIRTUAL, "java/lang/String", "contentEquals",
        "(Ljava/lang/CharSequence;)Z", name);
    var repeat = nextMeaningful(requireJump(code.get(h + 8), IFEQ, name).label);
    chain(code, h + 1, h + 2, h + 4);
    if (nextMeaningful(requireJump(code.get(i + (wing ? 14 : 15)), wing ? IFNULL : IFEQ, name).label) != repeat
        || nextMeaningful(requireJump(code.get(h + 3), IFNULL, name).label) != repeat
        || nextMeaningful(exit.label) != nextMeaningful(repeat)
        || nextMeaningful(requireJump(repeat, GOTO, name).label) != code.get(i + 3)
        || hasExternalControlFlowEntry(method, start, repeat))
      throw mismatch("preload loop flow");
    return source;
  }

  private static void chain(List<AbstractInsnNode> code, int store, int... loads) {
    var local = requireVar(code.get(store), ASTORE, "preload local");
    for (int load : loads) requireVar(code.get(load), ALOAD, local.var, "preload use");
  }

  private static void type(AbstractInsnNode n, int opcode, String name) {
    if (!(n instanceof TypeInsnNode type) || type.getOpcode() != opcode || !type.desc.equals(API + "loading/" + name))
      throw mismatch("preload " + name);
  }

  void install(ClassNode owner) {
    var methods = List.of(auto, csv, map, flags);
    for (var method : methods) {
      int slot = method.maxLocals++;
      var init = new InsnList();
      init.add(method == auto || method == csv ? new MethodInsnNode(INVOKESTATIC, INDEX, "create", CREATE)
          : new VarInsnNode(ALOAD, method == map ? 6 : 2));
      init.add(new VarInsnNode(ASTORE, slot));
      method.instructions.insert(init);
      if (method == auto) filter(auto, first, 7, slot, "wings");
      if (method == flags) {
        filter(flags, wings, 3, slot, "wings");
        filter(flags, missiles, 0, slot, "missiles");
      } else {
        var target = method == auto ? map : flags;
        for (var call : calls(method, INVOKESTATIC, TARGET, target.name, target.desc)) {
          method.instructions.insertBefore(call, new VarInsnNode(ALOAD, slot));
          call.desc = indexed(call.desc);
        }
      }
    }
    // Expand before appending the parameter. All existing local slots retain their meanings.
    var expanded = readClassExpanded(writeClass(owner));
    for (var method : methods) {
      int position = owner.methods.indexOf(method);
      var body = expanded.methods.get(position);
      appendInitializedLocalToExpandedFrames(body, method.maxLocals - 1, "java/lang/Object");
      if (method == map || method == flags) body.desc = indexed(body.desc);
      if (method == map) body.access = ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC;
      owner.methods.set(position, body);
    }
    var api = new MethodNode(map.access, MAP, MAP_DESC, null, null);
    for (int i = 0; i < 6; i++) api.instructions.add(new VarInsnNode(i < 3 ? ALOAD : ILOAD, i));
    api.instructions.add(new InsnNode(ACONST_NULL));
    api.instructions.add(new MethodInsnNode(INVOKESTATIC, TARGET, MAP, indexed(MAP_DESC)));
    api.instructions.add(new InsnNode(RETURN));
    owner.methods.add(api);
  }

  private static void filter(MethodNode method, MethodInsnNode call, int id, int slot, String name) {
    method.instructions.insertBefore(call, new VarInsnNode(ALOAD, id));
    method.instructions.insertBefore(call, new VarInsnNode(ALOAD, slot));
    method.instructions.set(call, new MethodInsnNode(INVOKESTATIC, INDEX, name, SELECT));
  }
}
