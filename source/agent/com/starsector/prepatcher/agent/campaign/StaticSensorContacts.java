package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.List;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Reuse the full-detail outcome for unprofiled, already known jump points and nascent wells. */
public final class StaticSensorContacts implements StructuredPatch<StaticSensorContacts.Plan> {
  private static final String CAM = "com/fs/starfarer/campaign/";
  public static final String TARGET = CAM + "SensorContactIndicatorManager";
  private static final String ENTITY = CAM + "BaseCampaignEntity";
  private static final String ENGINE = CAM + "CampaignEngine";
  private static final String FLEET = CAM + "fleet/CampaignFleet";
  private static final String LOCATION = "()L" + CAM + "BaseLocation;";
  private static final String FADER = "com/fs/graphics/util/Fader";
  private static final String LEVEL = "com/fs/starfarer/api/campaign/SectorEntityToken$VisibilityLevel";
  private static final String LEVEL_DESC = "L" + LEVEL + ";";
  private static final String LIST = "Ljava/util/List;";
  private static final String LABEL = "static sensor contacts";

  record Plan(MethodNode method, JumpInsnNode empty, LabelNode original, LabelNode end) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!TARGET.equals(node.name)) throw mismatch("expected sensor contact manager");
    var method = requireMethod(node, "advance", "(F)V");
    if (method.access != ACC_PUBLIC || !method.tryCatchBlocks.isEmpty()) throw mismatch("changed sensor advance");
    for (String name : List.of("entity", "prevLevel", "sensorInds", "sinceLastNoticedPing", "sinceLastLostSightPing")) {
      var field = uniqueField(node, name);
      String desc = switch (name) {
        case "entity" -> "L" + ENTITY + ";";
        case "prevLevel" -> LEVEL_DESC;
        case "sensorInds" -> LIST;
        default -> "F";
      };
      if (field == null || field.access != ACC_PRIVATE || !desc.equals(field.desc)) throw mismatch("changed " + name);
    }

    // Only the null edge after both increments can enter the new path. The contact loop,
    // including its independently wrapped invocation, lies between these two anchors.
    var timer = only(fields(method, GETFIELD, TARGET, "sinceLastNoticedPing", "F").stream()
        .filter(f -> previousMeaningful(f) instanceof InsnNode op && op.getOpcode() == DUP).toList(), LABEL);
    var start = previousMeaningful(previousMeaningful(timer));
    var path = new Path(start);
    path.timer("sinceLastNoticedPing");
    path.timer("sinceLastLostSightPing");
    path.read("sensorInds", LIST);
    var empty = path.branch(IFNULL);
    if (hasExternalControlFlowEntry(method, start, empty)) throw mismatch("split sensor timer update");

    var cleanup = only(calls(method, INVOKEINTERFACE, "java/util/List", "isEmpty", "()Z"), LABEL);
    path = new Path(previousMeaningful(previousMeaningful(cleanup)));
    path.read("sensorInds", LIST);
    path.call(INVOKEINTERFACE, "java/util/List", "isEmpty", "()Z");
    var original = path.branch(IFEQ).label;
    path.clear("sensorInds", LIST);
    var plan = new Plan(method, empty, original, originalExit(original));
    // At the original join the VM drops the iterator in slot 2. After insertion the
    // preceding frame has an entity there instead, so the same one-slot chop still works.
    requireJoinFrame(nextMeaningful(original), false);
    if (path.current == nextMeaningful(original)) {
      if (empty.label != original) throw mismatch("changed null contact edge");
      return Match.plan(plan);
    }
    verifyGuard(plan, path);
    return Match.alreadyApplied("verified static sensor guards, both fades and original path");
  }

  // Follow only the original full-detail, non-fleet path that the guard can bypass.
  private static LabelNode originalExit(LabelNode original) {
    var path = new Path(nextMeaningful(original));
    path.getter("isPlayerFleet", "()Z");
    path.follow(IFEQ);
    path.getter("isVisibleToPlayerFleet", "()Z");
    var invisible = path.branch(IFEQ).label;
    path.getter("isHidden", "()Z");
    path.to(IFNE, invisible);
    path.getter("getVisibilityLevelToPlayerFleet", "()" + LEVEL_DESC);
    requireVar(path.take(), ASTORE, 2, LABEL);
    path.getter("isDiscoverable", "()Z");
    path.follow(IFEQ);
    path.level("SENSOR_CONTACT");
    path.follow(IF_ACMPNE);
    path.level("COMPOSITION_DETAILS");
    var details = path.branch(IF_ACMPEQ).label;
    path.level("COMPOSITION_AND_FACTION_DETAILS");
    path.branch(IF_ACMPNE);
    if (nextMeaningful(details) != path.current) throw mismatch("changed detail join");
    path.fader("getSensorContactFader", "fadeIn", "()V");
    path.getter("hasSensorProfile", "()Z");
    path.follow(IFEQ);
    path.clear("prevLevel", LEVEL_DESC);
    path.read("sensorInds", LIST);
    path.follow(IFNULL);

    // The obfuscated indicator type is the result of getIndicator and the color receiver.
    path.read("entity", "L" + ENTITY + ";");
    var getter = asMethod(path.current, LABEL);
    var color = asMethod(nextMeaningful(getter), LABEL);
    if (!color.owner.startsWith(CAM + "util/")) throw mismatch("unexpected indicator owner");
    path.call(INVOKEVIRTUAL, ENTITY, "getIndicator", "()L" + color.owner + ";");
    path.call(INVOKEVIRTUAL, color.owner, "\u00d200000", "()Ljava/awt/Color;");
    path.call(INVOKEVIRTUAL, "java/awt/Color", "getAlpha", "()I");
    var clear = path.branch(IFLE).label;
    path.getter("isRenderCircleIndicator", "()Z");
    path.to(IFEQ, clear);
    path.current = nextMeaningful(clear);
    path.nonFleet();
    path.level("SENSOR_CONTACT");
    path.follow(IF_ACMPNE);
    path.fader("getSensorFader", "isFadedOut", "()Z");
    var skipPing = path.branch(IFEQ).label;
    path.getter("isInCurrentLocation", "()Z");
    path.to(IFEQ, skipPing);
    path.level("SENSOR_CONTACT");
    path.to(IF_ACMPNE, skipPing);
    path.current = nextMeaningful(skipPing);
    path.nonFleet();
    path.fader("getSensorFader", "fadeIn", "()V");
    var end = path.branch(GOTO).label;
    if (path.current != nextMeaningful(invisible)) throw mismatch("changed visibility join");
    path.current = nextMeaningful(end);
    path.call(INVOKESTATIC, "com/fs/profiler/Profiler", null, "()V");
    path.op(RETURN);
    return end;
  }

  private static final class Path {
    AbstractInsnNode current;
    Path(AbstractInsnNode first) {
      current = first;
    }

    AbstractInsnNode take() {
      var result = current;
      if (result == null) throw mismatch("truncated sensor path");
      current = nextMeaningful(result);
      return result;
    }

    void op(int opcode) {
      if (take().getOpcode() != opcode) throw mismatch("expected sensor opcode " + opcode);
    }

    void call(int opcode, String owner, String name, String desc) {
      var call = asMethod(take(), LABEL);
      requireCall(call, opcode, owner, name, desc, LABEL);
      if (call.itf != (opcode == INVOKEINTERFACE)) throw mismatch("changed sensor invocation kind");
    }

    JumpInsnNode branch(int opcode) {
      return requireJump(take(), opcode, LABEL);
    }
    void follow(int opcode) {
      current = nextMeaningful(branch(opcode).label);
    }
    void to(int opcode, LabelNode label) {
      if (branch(opcode).label != label) throw mismatch("changed sensor branch destination");
    }

    void read(String name, String desc) {
      requireVar(take(), ALOAD, 0, LABEL);
      requireField(take(), GETFIELD, TARGET, name, desc, LABEL);
    }

    void clear(String name, String desc) {
      requireVar(take(), ALOAD, 0, LABEL);
      op(ACONST_NULL);
      requireField(take(), PUTFIELD, TARGET, name, desc, LABEL);
    }

    void timer(String name) {
      requireVar(take(), ALOAD, 0, LABEL);
      op(DUP);
      requireField(take(), GETFIELD, TARGET, name, "F", LABEL);
      requireVar(take(), FLOAD, 1, LABEL);
      op(FADD);
      requireField(take(), PUTFIELD, TARGET, name, "F", LABEL);
    }

    void getter(String name, String desc) {
      read("entity", "L" + ENTITY + ";");
      call(INVOKEVIRTUAL, ENTITY, name, desc);
    }

    void fader(String getter, String action, String desc) {
      getter(getter, "()L" + FADER + ";");
      call(INVOKEVIRTUAL, FADER, action, desc);
    }

    void level(String name) {
      requireVar(take(), ALOAD, 2, LABEL);
      requireField(take(), GETSTATIC, LEVEL, name, LEVEL_DESC, LABEL);
    }

    void nonFleet() {
      read("entity", "L" + ENTITY + ";");
      if (!(take() instanceof TypeInsnNode t && t.getOpcode() == INSTANCEOF && t.desc.equals(FLEET)))
        throw mismatch("changed fleet test");
      follow(IFEQ);
    }
  }

  private static void invoke(InsnList code, String owner, String name, String desc) {
    code.add(new MethodInsnNode(INVOKEVIRTUAL, owner, name, desc, false));
  }

  private static int requireJoinFrame(AbstractInsnNode first, boolean entity) {
    if (first == null || !(first.getPrevious() instanceof FrameNode frame)) throw mismatch("missing sensor join frame");
    boolean valid = switch (frame.type) {
      case F_NEW, F_FULL ->
        (entity ? List.of(TARGET, FLOAT, ENTITY) : List.of(TARGET, FLOAT)).equals(frame.local) && frame.stack.isEmpty();
      case F_CHOP -> !entity && frame.local.size() == 1;
      case F_APPEND -> entity && List.of(ENTITY).equals(frame.local);
      default -> false;
    };
    if (!valid) throw mismatch("changed sensor join frame");
    return frame.type;
  }

  private static InsnList guard(Plan plan, LabelNode entry, LabelNode exact) {
    var code = new InsnList();
    var slow = plan.original;
    int format = requireJoinFrame(nextMeaningful(slow), false) == F_NEW ? F_NEW : F_FULL;
    // A non-null list must stay on the original path even if cleanup just emptied it.
    code.add(new JumpInsnNode(GOTO, slow));
    code.add(entry);
    code.add(new FrameNode(format, 2, new Object[]{TARGET, FLOAT}, 0, null));
    code.add(new VarInsnNode(ALOAD, 0));
    code.add(new FieldInsnNode(GETFIELD, TARGET, "prevLevel", LEVEL_DESC));
    code.add(new JumpInsnNode(IFNONNULL, slow));
    code.add(new VarInsnNode(ALOAD, 0));
    code.add(new FieldInsnNode(GETFIELD, TARGET, "entity", "L" + ENTITY + ";"));
    code.add(new VarInsnNode(ASTORE, 2));
    code.add(new VarInsnNode(ALOAD, 2));
    code.add(new JumpInsnNode(IFNULL, slow));
    for (String type : List.of("JumpPoint", "NascentGravityWell")) {
      code.add(new VarInsnNode(ALOAD, 2));
      invoke(code, "java/lang/Object", "getClass", "()Ljava/lang/Class;");
      code.add(new LdcInsnNode(Type.getObjectType(CAM + type)));
      code.add(type.equals("JumpPoint") ? new JumpInsnNode(IF_ACMPEQ, exact) : new JumpInsnNode(IF_ACMPNE, slow));
    }
    code.add(exact);
    code.add(new FrameNode(format, 3, new Object[]{TARGET, FLOAT, ENTITY}, 0, null));
    for (String name : List.of("hasSensorProfile", "isDiscoverable")) {
      code.add(new VarInsnNode(ALOAD, 2));
      invoke(code, ENTITY, name, "()Z");
      code.add(new JumpInsnNode(IFNE, slow));
    }
    code.add(new MethodInsnNode(INVOKESTATIC, ENGINE, "getInstance", "()L" + ENGINE + ";", false));
    invoke(code, ENGINE, "getPlayerFleet", "()L" + FLEET + ";");
    code.add(new VarInsnNode(ASTORE, 3));
    code.add(new VarInsnNode(ALOAD, 3));
    code.add(new JumpInsnNode(IFNULL, slow));
    code.add(new VarInsnNode(ALOAD, 2));
    invoke(code, ENTITY, "getContainingLocation", LOCATION);
    code.add(new VarInsnNode(ALOAD, 3));
    invoke(code, FLEET, "getContainingLocation", LOCATION);
    code.add(new JumpInsnNode(IF_ACMPNE, slow));
    for (String name : List.of("getSensorContactFader", "getSensorFader")) {
      code.add(new VarInsnNode(ALOAD, 2));
      invoke(code, ENTITY, name, "()L" + FADER + ";");
      invoke(code, FADER, "fadeIn", "()V");
    }
    code.add(new JumpInsnNode(GOTO, plan.end));
    return code;
  }

  // Replay the emission recipe against the actual code, including every operand and branch.
  private static void verifyGuard(Plan plan, Path path) {
    var entry = new LabelNode();
    var exact = new LabelNode();
    LabelNode actualExact = null;
    var first = nextMeaningful(plan.empty.label);
    for (var expected : guard(plan, entry, exact)) {
      int opcode = expected.getOpcode();
      if (expected instanceof LabelNode l) {
        var target = l == entry ? plan.empty.label : actualExact;
        if (nextMeaningful(target) != path.current) throw mismatch("misplaced sensor guard");
      } else if (expected instanceof FrameNode frame) {
        requireJoinFrame(path.current, frame.local.size() == 3);
      } else if (expected instanceof JumpInsnNode j) {
        if (j.label == exact) actualExact = path.branch(opcode).label;
        else path.to(opcode, j.label);
      } else if (expected instanceof VarInsnNode v) {
        requireVar(path.take(), opcode, v.var, LABEL);
      } else if (expected instanceof FieldInsnNode f) {
        requireField(path.take(), opcode, f.owner, f.name, f.desc, LABEL);
      } else if (expected instanceof MethodInsnNode c) {
        path.call(opcode, c.owner, c.name, c.desc);
      } else if (expected instanceof LdcInsnNode c) {
        if (!(path.take() instanceof LdcInsnNode a && c.cst.equals(a.cst))) throw mismatch("changed exact class");
      } else throw mismatch("unexpected sensor guard instruction");
    }
    if (path.current != nextMeaningful(plan.original)
        || hasExternalControlFlowEntry(plan.method, first, previousMeaningful(path.current)))
      throw mismatch("split sensor guard");
    // The general region check permits entries at its start. Here only the null edge is valid.
    for (var insn : plan.method.instructions) {
      if (insn == plan.empty) continue;
      if (insn instanceof JumpInsnNode jump && nextMeaningful(jump.label) == first
          || insn instanceof LookupSwitchInsnNode lookup && targets(lookup.dflt, lookup.labels, first)
          || insn instanceof TableSwitchInsnNode table && targets(table.dflt, table.labels, first))
        throw mismatch("additional entry to sensor guard");
    }
  }

  private static boolean targets(LabelNode dflt, List<LabelNode> labels, AbstractInsnNode first) {
    return nextMeaningful(dflt) == first || labels.stream().anyMatch(l -> nextMeaningful(l) == first);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    var entry = new LabelNode();
    plan.method.instructions.insertBefore(plan.original, guard(plan, entry, new LabelNode()));
    plan.empty.label = entry;
    var report = new PatchReport();
    report.add(LABEL, 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch("missing static sensor guard");
  }
}
