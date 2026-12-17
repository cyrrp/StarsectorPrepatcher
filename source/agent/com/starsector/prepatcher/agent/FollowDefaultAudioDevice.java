package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.tree.*;

/** One atomic plan for the LWJGL 2 library search and the lifetime of its current context. */
final class FollowDefaultAudioDevice implements StructuredPatch<FollowDefaultAudioDevice.Plan> {
  static final String TARGET = "org/lwjgl/openal/AL";
  private static final String HOOK = "com/fs/starfarer/api/StarsectorPrepatcherAudio";
  private static final String PATHS = "([Ljava/lang/String;)[Ljava/lang/String;";

  record Plan(MethodNode create, MethodInsnNode paths, AbstractInsnNode exit, MethodNode destroy) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!TARGET.equals(node.name)) return Match.incompatible("unexpected AL owner");
    MethodNode create = requireMethod(node, "create", "(Ljava/lang/String;IIZZ)V");
    MethodNode destroy = requireMethod(node, "destroy", "()V");
    var paths = calls(create, INVOKESTATIC, "org/lwjgl/LWJGLUtil", "getLibraryPaths",
        "(Ljava/lang/String;[Ljava/lang/String;Ljava/lang/ClassLoader;)[Ljava/lang/String;");
    var loads = calls(create, INVOKESTATIC, TARGET, "nCreate", "(Ljava/lang/String;)V");
    if (paths.size() != 1 || loads.size() != 1 || (create.access & destroy.access & ACC_STATIC) == 0
        || countCalls(destroy, INVOKESTATIC, "org/lwjgl/openal/ALC10", "alcCloseDevice",
            "(Lorg/lwjgl/openal/ALCdevice;)Z") != 1)
      return Match.incompatible("unexpected OpenAL loader or teardown");
    var path = paths.get(0);
    var exit = requireSingleReturn(create, "AL.create");
    var first = firstMeaningful(destroy);
    var store = nextMeaningful(path);
    int hooks = countCalls(node, -1, HOOK, null, null);
    if (hooks != 0) {
      if (hooks != 3 || !hook(store, "prefer", PATHS) || !hook(previousMeaningful(exit), "start", "()V")
          || !hook(first, "stop", "()V"))
        return Match.incompatible("partial or displaced OpenAL hooks");
      store = nextMeaningful(store);
      first = nextMeaningful(first);
    }
    if (!(store instanceof VarInsnNode local) || local.getOpcode() != ASTORE
        || !(first instanceof FieldInsnNode field) || field.getOpcode() != GETSTATIC
        || !field.owner.equals(TARGET) || !field.name.equals("context")
        || !field.desc.equals("Lorg/lwjgl/openal/ALCcontext;"))
      return Match.incompatible("unexpected path storage or context lifetime");
    var load = loads.get(0);
    var init = calls(create, INVOKESTATIC, TARGET, "init", create.desc);
    if (init.isEmpty() || !loadsFromPaths(create, local, load)
        || create.instructions.indexOf(store) >= create.instructions.indexOf(load)
        || create.instructions.indexOf(load) >= create.instructions.indexOf(init.get(0))
        || create.instructions.indexOf(init.get(0)) >= create.instructions.indexOf(exit))
      return Match.incompatible("unexpected AL.create order");
    return hooks == 0 ? Match.plan(new Plan(create, path, exit, destroy))
        : Match.alreadyApplied("OpenAL search, start and stop verified");
  }

  // The enhanced for loop copies the path array, then passes one element to nCreate.
  private static boolean loadsFromPaths(MethodNode method, VarInsnNode paths, MethodInsnNode load) {
    if (!(previousMeaningful(load) instanceof VarInsnNode argument) || argument.getOpcode() != ALOAD
        || !(previousMeaningful(argument) instanceof VarInsnNode element) || element.getOpcode() != ASTORE
        || element.var != argument.var) return false;
    var read = previousMeaningful(element);
    var index = previousMeaningful(read);
    if (read == null || read.getOpcode() != AALOAD || index == null || index.getOpcode() != ILOAD
        || !(previousMeaningful(index) instanceof VarInsnNode array) || array.getOpcode() != ALOAD
        || countStores(method, array.var) != 1 || countStores(method, paths.var) != 1) return false;
    for (var insn = paths.getNext(); insn != null && insn != array; insn = insn.getNext()) {
      if (insn instanceof VarInsnNode copy && copy.getOpcode() == ASTORE && copy.var == array.var)
        return previousMeaningful(copy) instanceof VarInsnNode source
            && source.getOpcode() == ALOAD && source.var == paths.var;
    }
    return false;
  }

  private static boolean hook(AbstractInsnNode insn, String name, String desc) {
    return insn instanceof MethodInsnNode call && callMatches(call, INVOKESTATIC, HOOK, name, desc);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.create.instructions.insert(plan.paths, new MethodInsnNode(INVOKESTATIC, HOOK, "prefer", PATHS));
    plan.create.instructions.insertBefore(plan.exit, new MethodInsnNode(INVOKESTATIC, HOOK, "start", "()V"));
    plan.destroy.instructions.insert(new MethodInsnNode(INVOKESTATIC, HOOK, "stop", "()V"));
    PatchReport report = new PatchReport();
    report.add("OpenAL lifecycle hooks", 3);
    return report;
  }
}
