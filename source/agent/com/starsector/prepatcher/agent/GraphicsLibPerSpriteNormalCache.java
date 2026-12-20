package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** One plan for the normal traversal, disk-hit branch and successful PNG writer. */
final class GraphicsLibPerSpriteNormalCache implements StructuredPatch<GraphicsLibPerSpriteNormalCache.Plan> {
  static final String ID = "graphicsLibPerSpriteNormalCache";
  static final String TARGET = "org/dark/shaders/util/TextureData";
  private static final String API = "com/fs/starfarer/api/";
  private static final String HOOK = API + "StarsectorPrepatcherNormalCache";
  private static final String SETTINGS = API + "SettingsAPI";
  private static final String OPTIONS = "org/dark/shaders/util/GraphicsLibSettings";
  private static final String SPRITE = "L" + API + "graphics/SpriteAPI;";
  private static final String OBJECT = "L" + TARGET + "$ObjectType;";
  private static final String STRING = "Ljava/lang/String;";
  private static final String HANDLE = "java/lang/invoke/MethodHandle";
  private static final String WRITE = "(Ljava/awt/image/RenderedImage;Ljava/lang/String;Ljava/lang/Object;)";
  private static final String CHECK = "(" + STRING + STRING + "Ljava/lang/Enum;ILjava/lang/Class;[D)Z";
  private static final String WRITTEN = "(ZLjava/lang/Object;)V";

  record Plan(MethodNode outer, MethodInsnNode traversal, MethodNode generate, AbstractInsnNode flag,
      int path, MethodInsnNode write, int file) {}

  // JDK-only hook descriptors. Reject a child that hides or shadows either game-loader class.
  static boolean visible(ClassLoader loader, ClassLoader runtime) {
    try {
      return ReadOnlyUiEconomyStepTransformer.isSameOrChildLoader(loader, runtime)
          && Class.forName(HOOK.replace('/', '.'), false, loader).getClassLoader() == runtime
          && Class.forName("com.fs.starfarer.api.Global", false, loader).getClassLoader() == runtime;
    } catch (ClassNotFoundException | LinkageError | SecurityException failure) {
      return false;
    }
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!TARGET.equals(node.name)) return Match.incompatible("unexpected TextureData owner");
    var outer = requireMethod(node, "autoGenMissingNormalMaps", "()V");
    var inner = requireMethod(node, "autoGenMissingNormalMapsInner", "(Z)V");
    var generate = requireMethod(node, "autoGenNormalMap", "(" + STRING + STRING + OBJECT + "I)" + SPRITE);
    String pathDesc = "(" + STRING + OBJECT + "I)" + STRING;
    var pathMethod = requireMethod(node, "filePathForCache", pathDesc);
    var flag = uniqueField(node, "invalidateCache");
    var kernel = uniqueField(node, "BLUR_KERNEL");
    if ((outer.access & inner.access & generate.access & pathMethod.access & ACC_STATIC) == 0
        || flag == null || !flag.desc.equals("Z") || flag.access != (ACC_PRIVATE | ACC_STATIC)
        || kernel == null || !kernel.desc.equals("[D") || kernel.access != (ACC_PRIVATE | ACC_STATIC | ACC_FINAL))
      return Match.incompatible("unexpected normal cache members");

    int hooks = countCalls(node, -1, HOOK, null, null);
    boolean patched = hooks != 0;
    var writes = fields(outer, PUTSTATIC, TARGET, flag.name, flag.desc);
    if (writes.size() != 3 || !opcode(previousMeaningful(writes.get(0)), ICONST_1)
        || !opcode(previousMeaningful(writes.get(1)), ICONST_0)
        || !opcode(previousMeaningful(writes.get(2)), ICONST_0)
        || countCalls(generate, INVOKESTATIC, OPTIONS, "autoGenNormals", "()Z") != 1
        || countCalls(generate, INVOKESTATIC, TARGET, "heightMapToNormalMap", "([[D[B)V") != 1)
      return Match.incompatible("changed invalidation or normal generation");
    var passes = calls(outer, INVOKESTATIC, TARGET, inner.name, inner.desc);
    if ((patched && hooks != 4) || passes.size() != 2 || !opcode(previousMeaningful(passes.get(0)), ICONST_0)
        || countCalls(outer, INVOKEINTERFACE, API + "ModManagerAPI", "getEnabledModsCopy", "()Ljava/util/List;") != 1
        || countCalls(outer, INVOKEINTERFACE, SETTINGS, "readTextFileFromCommon", "(" + STRING + ")" + STRING) != 1)
      return Match.incompatible("unexpected GraphicsLib traversal");
    var traversal = passes.get(1);
    var before = previousMeaningful(traversal);
    var after = nextMeaningful(traversal);
    if (patched) {
      expectCall(before, INVOKESTATIC, HOOK, "begin", "()V");
      expectCall(after, INVOKESTATIC, HOOK, "finish", "()V");
      before = previousMeaningful(before);
      after = nextMeaningful(after);
    }
    var publish = only(calls(outer, INVOKEINTERFACE, SETTINGS, "writeTextFileToCommon",
        "(" + STRING + STRING + ")V"), "publish mod hash");
    if (!opcode(before, ICONST_1) || hasExternalControlFlowEntry(outer, before, publish))
      return Match.incompatible("unexpected generation pass or hash publication");
    if (!opcode(settings(after), LDC) || outer.instructions.indexOf(publish) >= outer.instructions.indexOf(writes.get(2))
        || outer.instructions.indexOf(writes.get(1)) >= outer.instructions.indexOf(passes.get(0)))
      return Match.incompatible("unexpected mod hash order");
    var frames = sourceFrames(TARGET, outer);
    if (!sourceIsOpcode(argumentSource(outer, traversal, frames, 0), ICONST_1))
      return Match.incompatible("ambiguous traversal mode");

    var path = only(calls(generate, INVOKESTATIC, TARGET, pathMethod.name, pathDesc), "normal path");
    var flow = sourceFrames(TARGET, generate);
    for (int i = 0; i < 3; i++)
      if (!sourceIsLocal(argumentSource(generate, path, flow, i), i == 2 ? ILOAD : ALOAD, i + 1))
        return Match.incompatible("unexpected cache path argument");
    var store = requireVar(nextMeaningful(path), ASTORE, "cache path");
    var start = nextMeaningful(store);
    var branch = start;
    if (patched) {
      branch = load(branch, ALOAD, 0);
      branch = load(branch, ALOAD, store.var);
      branch = load(branch, ALOAD, 2);
      branch = load(branch, ILOAD, 3);
      if (!(branch instanceof LdcInsnNode ldc) || !Type.getObjectType(OPTIONS).equals(ldc.cst)
          || !(nextMeaningful(branch) instanceof FieldInsnNode field) || field.getOpcode() != GETSTATIC
          || !TARGET.equals(field.owner) || !kernel.name.equals(field.name) || !kernel.desc.equals(field.desc))
        return Match.incompatible("wrong normal generation settings");
      branch = expectCall(nextMeaningful(field), INVOKESTATIC, HOOK, "invalidate", CHECK);
    } else {
      if (start != onlyField(generate, GETSTATIC, TARGET, flag.name, "Z", "normal cache flag"))
        return Match.incompatible("displaced cache flag");
      branch = nextMeaningful(start);
    }
    var miss = requireJump(branch, IFNE, "normal cache miss");
    var sprites = calls(generate, INVOKEINTERFACE, SETTINGS, "getSprite", "(" + STRING + ")" + SPRITE);
    var loads = calls(generate, INVOKEINTERFACE, SETTINGS, "loadTexture", "(" + STRING + ")V");
    if (sprites.size() != 5 || loads.size() != 2 || countStores(generate, store.var) != 1
        || hasExternalControlFlowEntry(generate, path, sprites.get(0))
        || load(settings(nextMeaningful(miss)), ALOAD, store.var) != sprites.get(0)
        || load(settings(nextMeaningful(miss.label)), ALOAD, 0) != sprites.get(2)
        || !opcode(previousMeaningful(nextMeaningful(miss.label)), ARETURN))
      return Match.incompatible("changed hit or source branch");
    for (var call : sprites)
      if (!sourceIsLocal(argumentSource(generate, call, flow, 0), ALOAD, call == sprites.get(2) ? 0 : store.var))
        return Match.incompatible("unexpected sprite lookup");
    for (var call : loads)
      if (!sourceIsLocal(argumentSource(generate, call, flow, 0), ALOAD, store.var))
        return Match.incompatible("unexpected texture load");
    for (var insn : generate.instructions) {
      if (insn instanceof VarInsnNode var && var.var <= 3 && var.getOpcode() >= ISTORE && var.getOpcode() <= ASTORE)
        return Match.incompatible("reassigned generation input");
      if (insn instanceof FieldInsnNode f && TARGET.equals(f.owner) && f.name.equals(flag.name) && f != start)
        return Match.incompatible("extra normal cache decision");
    }

    var write = only(calls(generate, INVOKEVIRTUAL, HANDLE, "invoke", WRITE + (patched ? "Z" : "V")), "PNG writer");
    var lookup = only(calls(generate, INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findStatic",
        "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;"),
        "ImageIO writer lookup");
    var writer = requireVar(nextMeaningful(lookup), ASTORE, "writer");
    if (!sourceIsLocal(receiverSource(generate, write, flow), ALOAD, writer.var)
        || !frameBefore(generate, write, flow).getLocal(writer.var).insns.equals(java.util.Set.of(writer))
        || !sourceIsOpcode(argumentSource(generate, lookup, flow, 1), LDC)
        || !sourceIsMethod(argumentSource(generate, lookup, flow, 2), INVOKESTATIC, "java/lang/invoke/MethodType",
            "methodType", "(Ljava/lang/Class;Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/invoke/MethodType;"))
      return Match.incompatible("ambiguous ImageIO writer");
    var signature = asMethod(argumentSource(generate, lookup, flow, 2).insns.iterator().next(), "PNG signature");
    var resultType = optionalSourceField(argumentSource(generate, signature, flow, 0), GETSTATIC,
        "java/lang/Boolean", "Ljava/lang/Class;");
    if (resultType == null || !resultType.name.equals("TYPE"))
      return Match.incompatible("PNG writer does not return boolean");
    var constructors = calls(generate, INVOKEVIRTUAL, HANDLE, "invoke", "(" + STRING + STRING + ")Ljava/lang/Object;");
    var root = only(calls(generate, INVOKEINTERFACE, API + "ModSpecAPI", "getPath", "()" + STRING), "GraphicsLib root");
    if (!sourceIsMethod(receiverSource(generate, root, flow), INVOKEINTERFACE, API + "ModManagerAPI", "getModSpec",
        "(Ljava/lang/String;)Lcom/fs/starfarer/api/ModSpecAPI;"))
      return Match.incompatible("unknown cache root");
    int directory = requireVar(nextMeaningful(root), ASTORE, "GraphicsLib root").var;
    if (constructors.size() != 2 || !sourceIsLocal(argumentSource(generate, constructors.get(1), flow, 0), ALOAD, directory)
        || !sourceIsLocal(argumentSource(generate, constructors.get(1), flow, 1), ALOAD, store.var)
        || !sourceIsOpcode(argumentSource(generate, write, flow, 1), LDC)
        || generate.instructions.indexOf(loads.get(0)) >= generate.instructions.indexOf(sprites.get(2))
        || generate.instructions.indexOf(sprites.get(2)) >= generate.instructions.indexOf(root)
        || generate.instructions.indexOf(write) >= generate.instructions.indexOf(loads.get(1)))
      return Match.incompatible("unexpected normal writer path or order");
    var destination = requireVar(nextMeaningful(constructors.get(1)), ASTORE, "normal file");
    var exit = nextMeaningful(write);
    if (patched) exit = expectCall(load(exit, ALOAD, destination.var), INVOKESTATIC, HOOK, "written", WRITTEN);
    if (!opcode(exit, GOTO) || hasExternalControlFlowEntry(generate, destination, exit)
        || !sourceIsLocal(argumentSource(generate, write, flow, 2), ALOAD, destination.var)
        || !frameBefore(generate, write, flow).getLocal(destination.var).insns.equals(java.util.Set.of(destination)))
      return Match.incompatible("unexpected PNG destination or completion");
    return patched ? Match.alreadyApplied("normal traversal, cache decision and PNG completion verified")
        : Match.plan(new Plan(outer, traversal, generate, start, store.var, write, destination.var));
  }

  private static boolean opcode(AbstractInsnNode insn, int opcode) {
    return insn != null && insn.getOpcode() == opcode;
  }

  private static AbstractInsnNode settings(AbstractInsnNode insn) {
    return expectCall(insn, INVOKESTATIC, API + "Global", "getSettings", "()L" + SETTINGS + ";");
  }

  private static AbstractInsnNode expectCall(AbstractInsnNode insn, int opcode, String owner, String name, String desc) {
    requireCall(asMethod(insn, name), opcode, owner, name, desc, name);
    return nextMeaningful(insn);
  }

  private static AbstractInsnNode load(AbstractInsnNode insn, int opcode, int local) {
    if (requireVar(insn, opcode, "normal cache input").var != local) throw mismatch("wrong normal cache input");
    return nextMeaningful(insn);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.outer.instructions.insertBefore(plan.traversal, new MethodInsnNode(INVOKESTATIC, HOOK, "begin", "()V"));
    plan.outer.instructions.insert(plan.traversal, new MethodInsnNode(INVOKESTATIC, HOOK, "finish", "()V"));
    var check = new InsnList();
    check.add(new VarInsnNode(ALOAD, 0));
    check.add(new VarInsnNode(ALOAD, plan.path));
    check.add(new VarInsnNode(ALOAD, 2));
    check.add(new VarInsnNode(ILOAD, 3));
    check.add(new LdcInsnNode(Type.getObjectType(OPTIONS)));
    check.add(new FieldInsnNode(GETSTATIC, TARGET, "BLUR_KERNEL", "[D"));
    check.add(new MethodInsnNode(INVOKESTATIC, HOOK, "invalidate", CHECK));
    plan.generate.instructions.insertBefore(plan.flag, check);
    plan.generate.instructions.remove(plan.flag);
    plan.write.desc = WRITE + "Z";
    var result = new InsnList();
    result.add(new VarInsnNode(ALOAD, plan.file));
    result.add(new MethodInsnNode(INVOKESTATIC, HOOK, "written", WRITTEN));
    plan.generate.instructions.insert(plan.write, result);
    var report = new PatchReport();
    report.add("normal cache hooks", 4);
    return report;
  }
}
