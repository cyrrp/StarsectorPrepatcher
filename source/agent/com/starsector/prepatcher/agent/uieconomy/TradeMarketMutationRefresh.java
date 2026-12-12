package com.starsector.prepatcher.agent.uieconomy;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.util.List;

import static com.starsector.prepatcher.agent.bytecode.Allocations.allocationPair;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.calls;
import static com.starsector.prepatcher.agent.bytecode.Queries.instructionIndex;
import static com.starsector.prepatcher.agent.bytecode.Queries.nextMeaningful;
import static com.starsector.prepatcher.agent.bytecode.Queries.previousMeaningful;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;

/**
 * Guards the exact vanilla market-transaction doubleStep call with a runtime
 * fail-open predicate, and installs a pre-twConfirm preparation barrier. The
 * original virtual call remains in bytecode and runs whenever transaction
 * inspection or the targeted refresh cannot be proven safe.
 */
final class TradeMarketMutationRefresh implements StructuredPatch<TradeMarketMutationRefresh.Plan> {
  private static final String METHOD = "confirmTransaction";
  private static final String METHOD_DESC = "()V";
  private static final String MARKET = "com/fs/starfarer/campaign/econ/Market";
  private static final String MARKET_API = "com/fs/starfarer/api/campaign/econ/MarketAPI";
  private static final String ECONOMY_API = "com/fs/starfarer/api/campaign/econ/EconomyAPI";
  private static final String TRANSACTION = "com/fs/starfarer/api/campaign/PlayerMarketTransaction";
  private static final String RUNTIME = "com/fs/starfarer/api/StarsectorPrepatcherUiEconomyRuntime";
  private static final String TRANSACTION_CTOR = "(L" + MARKET_API + ";Lcom/fs/starfarer/api/campaign/econ/SubmarketAPI;"
      + "Lcom/fs/starfarer/api/campaign/CampaignUIAPI$CoreUITradeMode;)V";
  private static final String MARKET_DESC = "L" + MARKET + ";";
  private static final String GUARD = "shouldHandleTradeMarketMutationEconomyStep";
  private static final String GUARD_DESC = "(L" + ECONOMY_API + ";L" + MARKET_API + ";L" + TRANSACTION + ";)Z";
  static final String MARKER = "spp$patched$tradeMarketMutationRefresh";
  private static final String MARKER_VALUE = "StarsectorPrepatcher:trade-market-mutation-refresh-v2";
  private static final String PREPARE = "prepareTradeMarketMutation";
  private static final String PREPARE_DESC = "(L" + MARKET_API + ";)V";
  private static final String TW_CONFIRM = "twConfirm";

  record Plan(MethodNode method, MethodInsnNode twConfirm, MethodInsnNode doubleStep, String marketField,
      VarInsnNode transactionStore, List<FieldNode> classFields) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    boolean patched = field(node, MARKER) != null;
    Plan plan = requireShape(node, patched);
    if (patched) {
      return Match.alreadyApplied("trade market-mutation refresh postcondition matches");
    }
    return Match.plan(plan);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    MethodNode method = plan.method();
    String marketField = plan.marketField();

    InsnList prepare = new InsnList();
    prepare.add(new VarInsnNode(Opcodes.ALOAD, 0));
    prepare.add(new FieldInsnNode(Opcodes.GETFIELD, plan.twConfirm().owner, marketField, MARKET_DESC));
    prepare.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME, PREPARE, PREPARE_DESC, false));
    method.instructions.insertBefore(plan.twConfirm(), prepare);

    int economyLocal = method.maxLocals;
    method.maxLocals = economyLocal + 1;
    LabelNode afterStep = new LabelNode();
    InsnList guard = new InsnList();
    guard.add(new VarInsnNode(Opcodes.ASTORE, economyLocal));
    guard.add(new VarInsnNode(Opcodes.ALOAD, economyLocal));
    guard.add(new VarInsnNode(Opcodes.ALOAD, 0));
    guard.add(new FieldInsnNode(Opcodes.GETFIELD, plan.twConfirm().owner, marketField, MARKET_DESC));
    guard.add(new VarInsnNode(Opcodes.ALOAD, plan.transactionStore().var));
    guard.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RUNTIME, GUARD, GUARD_DESC, false));
    guard.add(new JumpInsnNode(Opcodes.IFNE, afterStep));
    guard.add(new VarInsnNode(Opcodes.ALOAD, economyLocal));
    method.instructions.insertBefore(plan.doubleStep(), guard);
    method.instructions.insert(plan.doubleStep(), afterStep);

    plan.classFields()
        .add(new FieldNode(Opcodes.ASM8,
            Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, MARKER,
            "Ljava/lang/String;", null, MARKER_VALUE));
    PatchReport report = new PatchReport();
    report.add("trade mutation preparation barrier", 1);
    report.add("trade doubleStep guard", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    Plan current = requireShape(node, true);
    if (!plan.twConfirm().owner.equals(node.name) || !plan.marketField().equals(current.marketField())
        || plan.transactionStore().var != current.transactionStore().var) {
      throw mismatch("trade market identity changed during transformation");
    }
  }

  private static Plan requireShape(ClassNode node, boolean patched) {
    MethodNode method = requireMethod(node, METHOD, METHOD_DESC);
    if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
      throw mismatch("confirmTransaction is not concrete instance method");
    }
    if (method.tryCatchBlocks != null && !method.tryCatchBlocks.isEmpty()) {
      throw mismatch("confirmTransaction gained exception regions");
    }
    requireCount("trade preparation hooks", calls(method, -1, RUNTIME, PREPARE, null).size(), patched ? 1 : 0);
    requireCount("trade guard hooks", calls(method, -1, RUNTIME, GUARD, null).size(), patched ? 1 : 0);
    MethodInsnNode constructor = uniqueCall(method, TRANSACTION, "<init>", TRANSACTION_CTOR);
    MethodInsnNode twConfirm = uniqueCall(method, node.name, TW_CONFIRM, "()V");
    MethodInsnNode report = uniqueCall(method, "com/fs/starfarer/campaign/CampaignEngine",
        "reportPlayerMarketTransaction", "(L" + TRANSACTION + ";)V");
    MethodInsnNode doubleStep = uniqueCall(method, ECONOMY_API, "doubleStep", "()V");
    if (doubleStep.getOpcode() != Opcodes.INVOKEINTERFACE || !doubleStep.itf) {
      throw mismatch("doubleStep invocation kind changed");
    }
    MethodInsnNode price = uniqueCall(method, MARKET, "updatePriceMult", "()V");
    if (!(instructionIndex(method, twConfirm) < instructionIndex(method, report)
        && instructionIndex(method, report) < instructionIndex(method, doubleStep)
        && instructionIndex(method, doubleStep) < instructionIndex(method, price))) {
      throw mismatch("twConfirm/report/doubleStep/updatePriceMult order changed");
    }
    // Resolve both vanilla uses from the incoming bytes, including any earlier member name repair.
    Frame<SourceValue>[] frames = sourceFrames(node.name, method);
    String market = requireThisMarket(node, method, frames, argumentSource(method, constructor, frames, 0));
    if (!market.equals(requireThisMarket(node, method, frames, receiverSource(method, price, frames)))) {
      throw mismatch("trade transaction and price update use different market fields");
    }
    requireMarketField(node, market);
    VarInsnNode store = requireTransactionStore(method, frames, constructor);
    requireTransactionArgument(method, frames, report, 0, store);
    if (!soleSource(frameBefore(method, doubleStep, frames).getLocal(store.var), store)) {
      throw mismatch("reported trade transaction changed before doubleStep");
    }
    Plan plan = new Plan(method, twConfirm, doubleStep, market, store, node.fields);
    if (patched) requirePatchedShape(node, plan, frames);
    return plan;
  }

  private static String requireThisMarket(ClassNode node, MethodNode method, Frame<SourceValue>[] frames,
      SourceValue value) {
    FieldInsnNode read = requireSourceField(value, Opcodes.GETFIELD, node.name, MARKET_DESC, "trade market");
    Frame<SourceValue> frame = frameBefore(method, read, frames);
    if (!sourceIsLocal(frame.getStack(frame.getStackSize() - 1), Opcodes.ALOAD, 0)) {
      throw mismatch("trade market receiver is not this");
    }
    return read.name;
  }

  private static VarInsnNode requireTransactionStore(MethodNode method, Frame<SourceValue>[] frames,
      MethodInsnNode constructor) {
    if (constructor.getOpcode() != Opcodes.INVOKESPECIAL
        || !(nextMeaningful(constructor) instanceof VarInsnNode store) || store.getOpcode() != Opcodes.ASTORE) {
      throw mismatch("trade transaction is not stored immediately after construction");
    }
    var allocation = allocationPair(method, constructor, frames, TRANSACTION, "trade transaction");
    // SourceInterpreter attributes both stack copies to DUP. Prove what DUP consumed as well.
    Frame<SourceValue> beforeDup = frameBefore(method, allocation.duplicate(), frames);
    Frame<SourceValue> beforeStore = frameBefore(method, store, frames);
    if (!soleSource(beforeDup.getStack(beforeDup.getStackSize() - 1), allocation.allocation())
        || !soleSource(receiverSource(method, constructor, frames), allocation.duplicate())
        || !soleSource(beforeStore.getStack(beforeStore.getStackSize() - 1), allocation.duplicate())) {
      throw mismatch("trade transaction store does not own the constructed instance");
    }
    return store;
  }

  private static void requireTransactionArgument(MethodNode method, Frame<SourceValue>[] frames,
      MethodInsnNode call, int index, VarInsnNode store) {
    if (!(previousMeaningful(call) instanceof VarInsnNode load) || load.getOpcode() != Opcodes.ALOAD
        || load.var != store.var || !soleSource(argumentSource(method, call, frames, index), load)
        || !soleSource(frameBefore(method, load, frames).getLocal(load.var), store)) {
      throw mismatch(call.name + " does not receive the constructed trade transaction");
    }
  }

  private static boolean soleSource(SourceValue value, AbstractInsnNode instruction) {
    return value.insns.size() == 1 && value.insns.contains(instruction);
  }

  private static void requirePatchedShape(ClassNode node, Plan plan, Frame<SourceValue>[] frames) {
    requireMarker(field(node, MARKER));
    MethodNode method = plan.method();
    String marketField = plan.marketField();
    MethodInsnNode prepare = uniqueCall(method, RUNTIME, PREPARE, PREPARE_DESC);
    if (nextMeaningful(prepare) != plan.twConfirm()) {
      throw mismatch("trade barrier is not immediately before twConfirm");
    }
    AbstractInsnNode marketReadInsn = previousMeaningful(prepare);
    AbstractInsnNode thisLoadInsn = previousMeaningful(marketReadInsn);
    if (!(marketReadInsn instanceof FieldInsnNode marketRead) || marketRead.getOpcode() != Opcodes.GETFIELD
        || !node.name.equals(marketRead.owner) || !marketField.equals(marketRead.name)
        || !MARKET_DESC.equals(marketRead.desc) || !(thisLoadInsn instanceof VarInsnNode thisLoad)
        || thisLoad.getOpcode() != Opcodes.ALOAD || thisLoad.var != 0) {
      throw mismatch("trade barrier market identity arguments changed");
    }

    MethodInsnNode guard = uniqueCall(method, RUNTIME, GUARD, GUARD_DESC);
    requireTransactionArgument(method, frames, guard, 2, plan.transactionStore());
    AbstractInsnNode transactionLoadInsn = previousMeaningful(guard);
    marketReadInsn = previousMeaningful(transactionLoadInsn);
    thisLoadInsn = previousMeaningful(marketReadInsn);
    AbstractInsnNode economyLoadInsn = previousMeaningful(thisLoadInsn);
    if (!(marketReadInsn instanceof FieldInsnNode guardMarketRead)
        || guardMarketRead.getOpcode() != Opcodes.GETFIELD || !node.name.equals(guardMarketRead.owner)
        || !marketField.equals(guardMarketRead.name) || !MARKET_DESC.equals(guardMarketRead.desc)
        || !(thisLoadInsn instanceof VarInsnNode guardThisLoad) || guardThisLoad.getOpcode() != Opcodes.ALOAD
        || guardThisLoad.var != 0 || !(economyLoadInsn instanceof VarInsnNode economyLoad)
        || economyLoad.getOpcode() != Opcodes.ALOAD) {
      throw mismatch("trade guard identity arguments changed");
    }
    AbstractInsnNode branchInsn = nextMeaningful(guard);
    if (!(branchInsn instanceof JumpInsnNode branch) || branch.getOpcode() != Opcodes.IFNE) {
      throw mismatch("trade guard branch changed");
    }
    MethodInsnNode fallback = plan.doubleStep();
    AbstractInsnNode fallbackReceiverInsn = previousMeaningful(fallback);
    if (!(fallbackReceiverInsn instanceof VarInsnNode fallbackReceiver) || fallbackReceiver.getOpcode() != Opcodes.ALOAD
        || fallbackReceiver.var != economyLoad.var
        || nextMeaningful(branch) != fallbackReceiver
        || nextMeaningful(fallback) == null || nextMeaningful(branch.label) != nextMeaningful(fallback)) {
      throw mismatch("trade global fallback receiver/branch changed");
    }
  }

  private static MethodInsnNode uniqueCall(MethodNode method, String owner, String name, String desc) {
    List<MethodInsnNode> result = calls(method, -1, owner, name, desc);
    requireCount(owner + "." + name, result.size(), 1);
    return result.get(0);
  }

  private static FieldNode field(ClassNode node, String name) {
    for (FieldNode field : node.fields) if (name.equals(field.name)) return field;
    return null;
  }

  private static void requireMarketField(ClassNode node, String name) {
    FieldNode match = null;
    for (FieldNode candidate : node.fields) {
      if (!name.equals(candidate.name)) {
        continue;
      }
      if (match != null) { throw mismatch("duplicate market field"); }
      match = candidate;
    }
    if (match == null) { throw mismatch("exact market field changed"); }
    if (!MARKET_DESC.equals(match.desc) || (match.access & Opcodes.ACC_STATIC) != 0) {
      throw mismatch("exact market field changed");
    }
  }

  private static void requireMarker(FieldNode marker) {
    if (marker == null || !"Ljava/lang/String;".equals(marker.desc) || !MARKER_VALUE.equals(marker.value)
        || (marker.access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC)) != (Opcodes.ACC_STATIC
            | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC)) {
      throw mismatch("patch marker changed");
    }
  }
}
