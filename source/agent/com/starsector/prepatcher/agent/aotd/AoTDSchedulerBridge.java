package com.starsector.prepatcher.agent.aotd;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.function.Supplier;
import java.util.List;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;

/** Rewrites the fork-owned no-op bridge to direct target-loader ABI calls. */
final class AoTDSchedulerBridge implements StructuredPatch<AoTDSchedulerBridge.Plan> {
  static final String TARGET = "data/kaysaar/aotd/tot/compat/SchedulerBridge";
  private static final String STATE_DESC = "Ldata/kaysaar/aotd/tot/compat/SchedulerBridge$State;";
  private static final String INITIALIZE_DESC = "()" + STATE_DESC;
  private static final String ACTIVATE_DESC = "(J)" + STATE_DESC;
  private static final String RUNTIME_CONTRACT = "com/fs/starfarer/api/StarsectorPrepatcherAotdContract";
  private static final String RUNTIME_STATE = "com/fs/starfarer/api/StarsectorPrepatcherAotdRuntimeState";
  private static final String RUNTIME_BRIDGE = "com/fs/starfarer/api/StarsectorPrepatcherRuntimeBridge";
  static final String PATCH_FIELD = "smo$patched$aotdSchedulerBridge";
  static final String PATCH_VALUE = "StarsectorPrepatcher:aotd-bridge-v11";

  record Rewritten(MethodNode method, Supplier<InsnList> body) {}

  record Plan(List<FieldNode> classFields, List<Rewritten> rewritten) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    requireStatic(node, "activateFromPrepatcher", ACTIVATE_DESC);
    requireStatic(node, "deliverySignalConsumer", "()Ljava/util/function/Consumer;");
    requireStatic(node, "economyRestoreCompleteSignal", "()Ljava/lang/Runnable;");
    requireStatic(node, "acceptMarketMutation", "(Ljava/lang/Object;IJJ)V");
    return Match.plan(new Plan(node.fields, List.of(
        new Rewritten(requireStatic(node, "initialize", INITIALIZE_DESC), AoTDSchedulerBridge::buildInitializeBody),
        new Rewritten(requireStatic(node, "getDeliveredMarketGeneration", "(Ljava/lang/Object;)J"),
            () -> directObjectLong(RUNTIME_STATE, "getAoTDMarketDeliveredGeneration")),
        new Rewritten(requireStatic(node, "getLastMarketDeliverySequence", "(Ljava/lang/Object;)J"),
            () -> directObjectLong(RUNTIME_STATE, "getAoTDMarketLastDeliverySequence")),
        new Rewritten(requireStatic(node, "getLastMarketDeliveredAmount", "(Ljava/lang/Object;)F"),
            () -> directObjectFloat(RUNTIME_STATE, "getAoTDMarketLastDeliveredAmount")),
        new Rewritten(requireStatic(node, "getMarketStructuralGeneration", "(Ljava/lang/Object;)J"),
            () -> directObjectLong(RUNTIME_STATE, "getAoTDMarketStructuralGeneration")),
        new Rewritten(requireStatic(node, "beforeMarketMutation", "(Ljava/lang/Object;I)J"),
            AoTDSchedulerBridge::directBeforeMutation),
        new Rewritten(requireStatic(node, "afterMarketMutation", "(JLjava/lang/Object;IJ)V"),
            AoTDSchedulerBridge::directAfterMutation),
        new Rewritten(requireStatic(node, "publishRuntimeEpoch", "(JJ)V"), AoTDSchedulerBridge::directPublishRuntimeEpoch),
        new Rewritten(requireStatic(node, "getRuntimeCapabilities", "()J"),
            () -> directNoArgLong(RUNTIME_CONTRACT, "getAoTDNegotiatedCapabilities")),
        new Rewritten(requireStatic(node, "beforeGlobalBoundary", "(IZ)J"), AoTDSchedulerBridge::directBeforeGlobalBoundary),
        new Rewritten(requireStatic(node, "afterGlobalBoundary", "(JJ)V"), AoTDSchedulerBridge::directAfterGlobalBoundary),
        new Rewritten(requireStatic(node, "setCommodityTemporalWorkActive", "(Ljava/lang/Object;Z)V"),
            AoTDSchedulerBridge::directTemporalWork))));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    for (Rewritten entry : plan.rewritten()) rewrite(entry.method(), entry.body().get());
    plan.classFields()
        .add(new FieldNode(Opcodes.ASM8,
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, PATCH_FIELD,
            "Ljava/lang/String;", null, PATCH_VALUE));
    PatchReport report = new PatchReport();
    report.add("scheduler bridge ABI rewrites", plan.rewritten().size());
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!AoTDForkClassOwnership.constant(node, PATCH_FIELD, "Ljava/lang/String;", PATCH_VALUE))
      throw new IllegalStateException("bridge patch marker missing after rewrite");
    for (Rewritten entry : plan.rewritten()) {
      MethodNode method = entry.method();
      AbstractInsnNode expected = entry.body().get().getFirst();
      for (AbstractInsnNode actual : method.instructions) {
        if (actual.getOpcode() < 0) continue;
        if (expected == null || !sameInstruction(expected, actual))
          throw new IllegalStateException("bridge ABI body changed: " + method.name);
        expected = expected.getNext();
      }
      if (expected != null || !method.tryCatchBlocks.isEmpty())
        throw new IllegalStateException("incomplete or guarded bridge ABI body: " + method.name);
    }
  }

  private static boolean sameInstruction(AbstractInsnNode expected, AbstractInsnNode actual) {
    if (expected.getOpcode() != actual.getOpcode()) return false;
    if (expected instanceof VarInsnNode var && actual instanceof VarInsnNode other) return var.var == other.var;
    if (expected instanceof FieldInsnNode field && actual instanceof FieldInsnNode other)
      return field.owner.equals(other.owner) && field.name.equals(other.name) && field.desc.equals(other.desc);
    if (expected instanceof MethodInsnNode call && actual instanceof MethodInsnNode other)
      return call.owner.equals(other.owner) && call.name.equals(other.name) && call.desc.equals(other.desc)
          && call.itf == other.itf;
    return expected instanceof InsnNode && actual instanceof InsnNode;
  }

  private static InsnList directTemporalWork() {
    InsnList body = new InsnList();
    body.add(new VarInsnNode(Opcodes.ALOAD, 0));
    body.add(new VarInsnNode(Opcodes.ILOAD, 1));
    body.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME_BRIDGE, "setCommodityTemporalWorkActive",
        "(Ljava/lang/Object;Z)V", false));
    body.add(new InsnNode(Opcodes.RETURN));
    return body;
  }

  private static InsnList buildInitializeBody() {
    InsnList code = new InsnList();
    String contract = "data/kaysaar/aotd/tot/compat/PrepatcherContract";
    code.add(new FieldInsnNode(Opcodes.GETSTATIC, contract, "MOD_ID", "Ljava/lang/String;"));
    code.add(new FieldInsnNode(Opcodes.GETSTATIC, contract, "FORK_VERSION", "Ljava/lang/String;"));
    code.add(new FieldInsnNode(Opcodes.GETSTATIC, contract, "DECLARED_CAPABILITIES", "J"));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TARGET, "deliverySignalConsumer",
        "()Ljava/util/function/Consumer;", false));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TARGET, "economyRestoreCompleteSignal", "()Ljava/lang/Runnable;",
        false));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME_CONTRACT, "registerAoTDForkContract",
        "(Ljava/lang/String;Ljava/lang/String;JLjava/util/function/Consumer;"
            + "Ljava/lang/Runnable;)J",
        false));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TARGET, "activateFromPrepatcher", ACTIVATE_DESC, false));
    code.add(new InsnNode(Opcodes.ARETURN));
    return code;
  }

  private static InsnList directNoArgLong(String owner, String name) {
    InsnList code = new InsnList();
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, owner, name, "()J", false));
    code.add(new InsnNode(Opcodes.LRETURN));
    return code;
  }

  private static InsnList directObjectLong(String owner, String name) {
    InsnList code = new InsnList();
    code.add(new VarInsnNode(Opcodes.ALOAD, 0));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, owner, name, "(Ljava/lang/Object;)J", false));
    code.add(new InsnNode(Opcodes.LRETURN));
    return code;
  }

  private static InsnList directObjectFloat(String owner, String name) {
    InsnList code = new InsnList();
    code.add(new VarInsnNode(Opcodes.ALOAD, 0));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, owner, name, "(Ljava/lang/Object;)F", false));
    code.add(new InsnNode(Opcodes.FRETURN));
    return code;
  }

  private static InsnList directBeforeMutation() {
    InsnList code = new InsnList();
    code.add(new VarInsnNode(Opcodes.ALOAD, 0));
    code.add(new VarInsnNode(Opcodes.ILOAD, 1));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME_STATE, "beforeAoTDMarketMutation",
        "(Ljava/lang/Object;I)J", false));
    code.add(new InsnNode(Opcodes.LRETURN));
    return code;
  }

  private static InsnList directAfterMutation() {
    InsnList code = new InsnList();
    code.add(new VarInsnNode(Opcodes.LLOAD, 0));
    code.add(new VarInsnNode(Opcodes.ALOAD, 2));
    code.add(new VarInsnNode(Opcodes.ILOAD, 3));
    code.add(new VarInsnNode(Opcodes.LLOAD, 4));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME_STATE, "afterAoTDMarketMutation",
        "(JLjava/lang/Object;IJ)V", false));
    // Preserve the fork-local dirty queue update after the runtime committed
    // structural generation. This is a direct same-loader call, not reflection.
    code.add(new VarInsnNode(Opcodes.ALOAD, 2));
    code.add(new VarInsnNode(Opcodes.ILOAD, 3));
    code.add(new VarInsnNode(Opcodes.LLOAD, 4));
    code.add(new VarInsnNode(Opcodes.ALOAD, 2));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME_STATE, "getAoTDMarketStructuralGeneration",
        "(Ljava/lang/Object;)J", false));
    code.add(
        new MethodInsnNode(Opcodes.INVOKESTATIC, TARGET, "acceptMarketMutation", "(Ljava/lang/Object;IJJ)V", false));
    code.add(new InsnNode(Opcodes.RETURN));
    return code;
  }


  private static InsnList directPublishRuntimeEpoch() {
    InsnList code = new InsnList();
    code.add(new VarInsnNode(Opcodes.LLOAD, 0));
    code.add(new VarInsnNode(Opcodes.LLOAD, 2));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME_STATE, "publishAoTDRuntimeEpoch", "(JJ)V", false));
    code.add(new InsnNode(Opcodes.RETURN));
    return code;
  }

  private static InsnList directBeforeGlobalBoundary() {
    InsnList code = new InsnList();
    code.add(new VarInsnNode(Opcodes.ILOAD, 0));
    code.add(new VarInsnNode(Opcodes.ILOAD, 1));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME_STATE, "beforeAoTDGlobalBoundary", "(IZ)J", false));
    code.add(new InsnNode(Opcodes.LRETURN));
    return code;
  }

  private static InsnList directAfterGlobalBoundary() {
    InsnList code = new InsnList();
    code.add(new VarInsnNode(Opcodes.LLOAD, 0));
    code.add(new VarInsnNode(Opcodes.LLOAD, 2));
    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME_STATE, "afterAoTDGlobalBoundary", "(JJ)V", false));
    code.add(new InsnNode(Opcodes.RETURN));
    return code;
  }

  private static void rewrite(MethodNode method, InsnList body) {
    if ((method.access & Opcodes.ACC_STATIC) == 0)
      throw new IllegalStateException("Bridge ABI method is not static: " + method.name);
    method.instructions = body;
    method.tryCatchBlocks.clear();
    if (method.localVariables != null) method.localVariables.clear();
    method.visibleLocalVariableAnnotations = null;
    method.invisibleLocalVariableAnnotations = null;
  }

  private static MethodNode find(ClassNode node, String name, String desc) {
    for (MethodNode method : node.methods) if (name.equals(method.name) && desc.equals(method.desc)) return method;
    return null;
  }

  private static MethodNode require(ClassNode node, String name, String desc) {
    MethodNode method = find(node, name, desc);
    if (method != null) return method;
    throw new IllegalStateException("Missing bridge ABI method " + name + desc);
  }

  private static MethodNode requireStatic(ClassNode node, String name, String desc) {
    return requireStatic(require(node, name, desc));
  }

  private static MethodNode requireStatic(MethodNode method) {
    if ((method.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC)) != (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC)
        || (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
      throw new IllegalStateException("Bridge ABI method is not public static concrete: " + method.name);
    }
    return method;
  }
}
