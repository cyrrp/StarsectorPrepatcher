package com.starsector.prepatcher.agent.economy;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.tree.*;

import java.util.List;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.COMMODITY_MARKET_DATA;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Compare the two already computed remainders in adjustMarketShare's stable sorts. */
public final class MarketShareAdjustment implements StructuredPatch<MarketShareAdjustment.Plan> {
  public static final String PRODUCERS = COMMODITY_MARKET_DATA + "$1";
  public static final String CONSUMERS = COMMODITY_MARKET_DATA + "$2";
  private static final String SHARE = "com/fs/starfarer/api/campaign/econ/MarketShareDataAPI";
  private static final String DESC = "(L" + SHARE + ";L" + SHARE + ";)I";

  record Plan(String owner, MethodNode method, List<AbstractInsnNode> tail) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    String getter = switch (node.name) {
      case PRODUCERS -> "getExportMarketShare";
      case CONSUMERS -> "getMarketValueFraction";
      default -> throw mismatch("unexpected market-share comparator " + node.name);
    };
    if (!COMMODITY_MARKET_DATA.equals(node.outerClass) || !"adjustMarketShare".equals(node.outerMethod)
        || !"(Ljava/util/List;)V".equals(node.outerMethodDesc) || !node.interfaces.contains("java/util/Comparator")) {
      throw mismatch("market-share comparator ownership changed");
    }
    MethodNode method = only(node.methods.stream().filter(m -> DESC.equals(m.desc)).toList(), "typed comparison");
    MethodNode bridge = requireMethod(node, "compare", "(Ljava/lang/Object;Ljava/lang/Object;)I");
    MethodInsnNode target = only(calls(bridge, INVOKEVIRTUAL, node.name, method.name, DESC), "comparison bridge");
    if (method.access != ACC_PUBLIC || !method.tryCatchBlocks.isEmpty() || target.itf
        || !sourceIsLocal(receiverSource(bridge, target, sourceFrames(node.name, bridge)), ALOAD, 0)
        || nextMeaningful(target) == null || nextMeaningful(target).getOpcode() != IRETURN) {
      throw mismatch("market-share comparison dispatch changed");
    }

    var code = meaningfulInstructions(method);
    if (code.size() != 30 && code.size() != 38) throw mismatch("unexpected market-share comparison length");
    var frames = sourceFrames(node.name, method);
    for (int operand = 1; operand <= 2; operand++) {
      int start = (operand - 1) * 12;
      for (int i = start; i < start + 8; i += 4) {
        requireVar(code.get(i), ALOAD, operand, getter);
        MethodInsnNode call = asMethod(code.get(i + 1), getter);
        requireCall(call, INVOKEINTERFACE, SHARE, getter, "()F", getter);
        if (!call.itf || !sourceIsLocal(receiverSource(method, call, frames), ALOAD, operand)
            || !(code.get(i + 2) instanceof LdcInsnNode scale) || !isFloat(scale, 100f)) {
          throw mismatch(getter + " receiver or percentage scale changed");
        }
        opcodes(code, i + 3, FMUL);
      }
      opcodes(code, start + 8, F2I, I2F, FSUB);
      requireVar(code.get(start + 11), FSTORE, operand + 2, "remainder");
    }
    requireVar(code.get(24), FLOAD, 4, "right remainder");
    requireVar(code.get(25), FLOAD, 3, "left remainder");
    var tail = code.subList(26, code.size());
    requireTailFrames(node.name, code.get(25), tail);
    if (tail.size() == 4) {
      opcodes(tail, 0, FSUB);
      MethodInsnNode sign = asMethod(tail.get(1), "remainder sign");
      requireCall(sign, INVOKESTATIC, "java/lang/Math", "signum", "(F)F", "remainder sign");
      if (sign.itf) throw mismatch("unexpected signum interface call");
      opcodes(tail, 2, F2I, IRETURN);
      return Match.plan(new Plan(node.name, method, tail));
    }
    opcodes(tail, 0, FCMPL, IFLE, ICONST_1, IRETURN);
    requireVar(tail.get(4), FLOAD, 4, "right remainder");
    requireVar(tail.get(5), FLOAD, 3, "left remainder");
    opcodes(tail, 6, FCMPG, IFGE, ICONST_M1, IRETURN, ICONST_0, IRETURN);
    if (nextMeaningful(requireJump(tail.get(1), IFLE, "positive").label) != tail.get(4)
        || nextMeaningful(requireJump(tail.get(7), IFGE, "negative").label) != tail.get(10)) {
      throw mismatch("market-share comparison branch target changed");
    }
    return Match.alreadyApplied("direct market-share remainder comparison");
  }

  // A frame between removed instructions would survive at a different stack depth.
  // Only the two branch destinations in the direct comparison may carry frames.
  private static void requireTailFrames(String owner, AbstractInsnNode lastLoad, List<AbstractInsnNode> tail) {
    int expected = tail.size() == 4 ? 0 : 2;
    int seen = 0;
    for (var insn = lastLoad.getNext(); insn != null; insn = insn.getNext()) {
      if (!(insn instanceof FrameNode frame)) continue;
      boolean full = (frame.type == F_FULL || frame.type == F_NEW)
          && List.of(owner, SHARE, SHARE, FLOAT, FLOAT).equals(frame.local);
      if (seen >= expected || nextMeaningful(frame) != tail.get(seen == 0 ? 4 : 10)
          || (frame.stack != null && !frame.stack.isEmpty())
          || !(full || (seen == 1 && frame.type == F_SAME))) {
        throw mismatch("unexpected market-share comparison tail frame");
      }
      seen++;
    }
    requireCount("market-share comparison tail frames", seen, expected);
  }

  private static void opcodes(List<AbstractInsnNode> code, int start, int... expected) {
    for (int opcode : expected) {
      if (code.get(start++).getOpcode() != opcode) throw mismatch("market-share comparison arithmetic changed");
    }
  }

  @Override
  public PatchReport mutate(Plan plan) {
    // (int) signum(right - left) returns zero for equal infinities, signed zeros and NaN.
    // Opposite NaN biases make both strict comparisons false for unordered operands.
    LabelNode checkNegative = new LabelNode(), tie = new LabelNode();
    InsnList direct = new InsnList();
    direct.add(new InsnNode(FCMPL));
    direct.add(new JumpInsnNode(IFLE, checkNegative));
    direct.add(new InsnNode(ICONST_1));
    direct.add(new InsnNode(IRETURN));
    direct.add(checkNegative);
    direct.add(new FrameNode(F_FULL, 5, new Object[]{plan.owner, SHARE, SHARE, FLOAT, FLOAT}, 0, null));
    direct.add(new VarInsnNode(FLOAD, 4));
    direct.add(new VarInsnNode(FLOAD, 3));
    direct.add(new InsnNode(FCMPG));
    direct.add(new JumpInsnNode(IFGE, tie));
    direct.add(new InsnNode(ICONST_M1));
    direct.add(new InsnNode(IRETURN));
    direct.add(tie);
    direct.add(new FrameNode(F_SAME, 0, null, 0, null));
    direct.add(new InsnNode(ICONST_0));
    InsnList code = plan.method.instructions;
    code.insertBefore(plan.tail.get(0), direct);
    for (int i = 0; i < 3; i++) code.remove(plan.tail.get(i));
    PatchReport report = new PatchReport();
    report.add("direct market-share remainder comparison", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!node.name.equals(plan.owner) || !match(node).alreadyApplied) throw mismatch("missing direct comparison");
  }
}
