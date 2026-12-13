package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.readClass;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.io.IOException;
import java.util.*;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Keep both original iterators. A bit per non-null entry carries the first pass decision across callbacks. */
public final class DistantPointUpdates implements StructuredPatch<DistantPointUpdates.Plan> {
  private static final String CAM = "com/fs/starfarer/campaign/";
  public static final String TARGET = CAM + "BaseLocation";
  private static final String ENTITY = CAM + "CampaignEntity", BASE = CAM + "BaseCampaignEntity";
  private static final String ENGINE = CAM + "CampaignEngine", FLEET = CAM + "fleet/CampaignFleet";
  private static final String API = "com/fs/starfarer/api/campaign/", TOKEN = API + "SectorEntityToken";
  private static final String MEMORY = API + "rules/MemoryAPI", COLOR = "java/awt/Color";
  private static final String VECTOR = "org/lwjgl/util/vector/Vector2f", FADER = "com/fs/graphics/util/Fader";
  private static final String ITER = "java/util/Iterator", BITS = "java/util/BitSet";
  private static final String LABEL = "distant point updates";
  private static final String RUNTIME = "com/fs/starfarer/api/StarsectorPrepatcherPointUpdates";
  private static final int FAR = 13, X = 14, Y = 15, INDEX = 16;
  private static final List<String> FADERS = List.of("Object", "\u00f400000");
  private final ClassLoader resources;

  public DistantPointUpdates() { this(ClassLoader.getSystemClassLoader()); }

  public DistantPointUpdates(ClassLoader resources) { this.resources = resources; }

  record Plan(InsnList code, Map<AbstractInsnNode, InsnList> inserts, Map<FrameNode, FrameNode> frames) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    check(TARGET.equals(node.name), "owner");
    var m = only(node.methods.stream().filter(x -> x.name.equals("advanceEvenIfPaused")).toList(), LABEL);
    check(m.access == ACC_PUBLIC && m.desc.matches("\\(FLcom/fs/starfarer/util/[^;]+;\\)V"), "signature");
    var getter = only(calls(m, -1, null, "getIndicator", null), LABEL);
    check(getter.desc.startsWith("()L" + CAM + "util/") && getter.desc.endsWith(";"), "indicator type");
    String indicator = Type.getReturnType(getter.desc).getInternalName();
    requireFaders(indicator);
    var iterators = calls(m, INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;");
    check(iterators.size() >= 2, "iterators");
    var start = previousMeaningful(iterators.get(0));
    var setup = nextMeaningful(nextMeaningful(iterators.get(0)));
    var lights = calls(m, INVOKEINTERFACE, ENTITY, "setLightSource", null);
    check(lights.size() == 3, "light assignments");
    var callback = requireJump(nextMeaningful(lights.get(0)), GOTO, LABEL).label;
    boolean patched = setup != null && setup.getOpcode() == ACONST_NULL;
    var scan = new Scan(m, start, patched);
    scan.indicators(indicator);
    scan.lighting(callback);
    check(!hasExternalControlFlowEntry(m, start, previousMeaningful(scan.next)), "external loop entry");
    return patched ? Match.alreadyApplied("verified distant point indicator and lighting branches")
        : Match.plan(scan.plan);
  }

  // The indicator owner comes from this input. Its advance name alone does not establish
  // that the two additional calls link, even when the owner has the same obfuscated name.
  private void requireFaders(String owner) {
    try (var in = resources.getResourceAsStream(owner + ".class")) {
      check(in != null, "missing " + owner);
      var indicator = readClass(in.readAllBytes());
      check(owner.equals(indicator.name), "indicator owner");
      for (String name : FADERS) {
        var getter = requireMethod(indicator, name, "()L" + FADER + ";");
        check(getter.access == ACC_PUBLIC, "fader getter " + name);
      }
    } catch (IOException e) {
      throw mismatch(LABEL + ": cannot read " + owner);
    }
  }

  @Override
  public PatchReport mutate(Plan p) {
    p.inserts.forEach(p.code::insertBefore);
    p.frames.forEach(p.code::set);
    var report = new PatchReport();
    report.add(LABEL, 2);
    return report;
  }

  @Override
  public void verify(Plan p, ClassNode node) {
    check(match(node).alreadyApplied, "missing guards");
  }

  private static void check(boolean ok, String detail) {
    if (!ok) throw mismatch(LABEL + ": " + detail);
  }

  // The same instructions describe each insertion and verify it on a repeat application.
  private static final class Scan {
    final Plan plan;
    final boolean patched;
    final String input;
    AbstractInsnNode next;
    InsnList insert;
    LabelNode test;
    AbstractInsnNode body;

    Scan(MethodNode m, AbstractInsnNode start, boolean patched) {
      plan = new Plan(m.instructions, new LinkedHashMap<>(), new LinkedHashMap<>());
      this.patched = patched;
      input = Type.getArgumentTypes(m.desc)[1].getInternalName();
      next = start;
    }

    void indicators(String indicator) {
      iterator(true);
      edit();
      // Carry the decision under the original getIndicator receiver. Even a modded
      // entity gets exactly one getter call, with no second lookup in the bit set.
      op(ICONST_0);
      var(ALOAD, FAR);
      var fetch = jump(IFNULL);
      var(ALOAD, 4); typeOf();
      constant(Type.getObjectType(CAM + "JumpPoint"));
      var point = jump(IF_ACMPEQ);
      var(ALOAD, 4); typeOf();
      constant(Type.getObjectType(CAM + "NascentGravityWell"));
      jump(IF_ACMPNE, fetch);
      mark(point, INTEGER);
      var(ALOAD, 4); type(CHECKCAST, BASE);
      call(INVOKEVIRTUAL, BASE, "getLocation", "()L" + VECTOR + ";");
      var(ASTORE, 6); var(ALOAD, 6); jump(IFNULL, fetch);
      square("x", X); square("y", Y); op(FADD);
      constant(6000f * 6000f); op(FCMPL); jump(IFLE, fetch);
      var(ALOAD, FAR); var(ILOAD, INDEX); call(INVOKEVIRTUAL, BITS, "set", "(I)V");
      op(POP); op(ICONST_1);
      mark(fetch, INTEGER);
      endEdit();

      var(ALOAD, 4); call(INVOKEINTERFACE, ENTITY, "getIndicator", "()L" + indicator + ";");
      edit();
      op(SWAP);
      var active = jump(IFEQ);
      for (String name : FADERS) {
        op(DUP); call(INVOKEVIRTUAL, indicator, name, "()L" + FADER + ";");
        call(INVOKEVIRTUAL, FADER, "isIdle", "()Z"); jump(IFEQ, active);
      }
      op(POP); jump(GOTO, test);
      mark(active, indicator);
      endEdit();
      var(FLOAD, 1); call(INVOKEVIRTUAL, indicator, "\u00d500000", "(F)V");
      endLoop();
    }

    // Sample eligibility and both coordinates once. Slot 6 is dead until the lighting loop.
    void origin() {
      op(ACONST_NULL); var(ASTORE, FAR);
      op(FCONST_0); var(FSTORE, X); op(FCONST_0); var(FSTORE, Y);
      var(ALOAD, 0); typeOf(); constant(Type.getObjectType(CAM + "Hyperspace"));
      var disabled = jump(IF_ACMPNE);
      call(INVOKESTATIC, ENGINE, "hasInstance", "()Z"); jump(IFEQ, disabled);
      call(INVOKESTATIC, ENGINE, "getInstance", "()L" + ENGINE + ";"); var(ASTORE, 6);
      var(ALOAD, 6); call(INVOKEVIRTUAL, ENGINE, "isPaused", "()Z"); jump(IFNE, disabled);
      var(ALOAD, 6); call(INVOKEVIRTUAL, ENGINE, "getCurrentLocation", "()L" + TARGET + ";");
      var(ALOAD, 0); jump(IF_ACMPNE, disabled);
      var(ALOAD, 6); call(INVOKEVIRTUAL, ENGINE, "getPlayerFleet", "()L" + FLEET + ";");
      var(ASTORE, 6); var(ALOAD, 6); jump(IFNULL, disabled);
      var(ALOAD, 6); call(INVOKEVIRTUAL, FLEET, "getContainingLocation", "()L" + API + "LocationAPI;");
      var(ALOAD, 0); jump(IF_ACMPNE, disabled);
      var(ALOAD, 6); call(INVOKEVIRTUAL, FLEET, "getLocation", "()L" + VECTOR + ";");
      var(ASTORE, 6); var(ALOAD, 6); jump(IFNULL, disabled);
      var(ALOAD, 6); field(VECTOR, "x", "F"); var(FSTORE, X);
      var(ALOAD, 6); field(VECTOR, "y", "F"); var(FSTORE, Y);
      call(INVOKESTATIC, RUNTIME, "borrow", "()L" + BITS + ";"); var(ASTORE, FAR);
      label(disabled);
      frame(full(TOP, false));
    }

    void square(String axis, int slot) {
      var(ALOAD, 6); field(VECTOR, axis, "F"); var(FLOAD, slot); op(FSUB); op(DUP); op(FMUL);
    }

    void iterator(boolean first) {
      var(ALOAD, 3); call(INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;");
      var(ASTORE, 5);
      edit();
      if (first) origin();
      op(ICONST_M1); var(ISTORE, INDEX);
      endEdit();
      test = jump(GOTO);
      live(first ? original(TOP) : same(), TOP);
      body = next;
      var(ALOAD, 5); call(INVOKEINTERFACE, ITER, "next", "()Ljava/lang/Object;");
      type(CHECKCAST, ENTITY); var(ASTORE, 4); var(ALOAD, 4);
      var present = jump(IFNONNULL);
      jump(GOTO, test);
      at(present);
      live(original(ENTITY), ENTITY);
      edit();
      if (insert != null) insert.add(new IincInsnNode(INDEX, 1));
      else check(take(IINC) instanceof IincInsnNode i && i.var == INDEX && i.incr == 1, "index");
      endEdit();
    }

    void endLoop() {
      at(test);
      live(original(TOP), TOP);
      var(ALOAD, 5); call(INVOKEINTERFACE, ITER, "hasNext", "()Z");
      check(nextMeaningful(jump(IFNE)) == body, "iterator back edge");
    }

    void lighting(LabelNode done) {
      iterator(false);
      edit();
      var(ALOAD, FAR); var(ILOAD, INDEX); var(ALOAD, 4); var(ALOAD, 0);
      call(INVOKESTATIC, RUNTIME, "skipPausedCallback", "(Ljava/util/BitSet;ILjava/lang/Object;Ljava/lang/Object;)Z");
      jump(IFNE, test);
      endEdit();
      var(ALOAD, 0); field(TARGET, "lightColor", "L" + COLOR + ";"); var(ASTORE, 6);
      var(ALOAD, 4); var(ALOAD, 0);
      call(INVOKEINTERFACE, ENTITY, "setContainingLocation", "(L" + API + "LocationAPI;)V");
      edit();
      var(ALOAD, FAR);
      var normal = jump(IFNULL);
      var(ALOAD, FAR); var(ILOAD, INDEX); call(INVOKEVIRTUAL, BITS, "get", "(I)Z");
      jump(IFNE, done);
      label(normal); frame(full(ENTITY, true, COLOR));
      endEdit();

      var(ALOAD, 4); call(INVOKEINTERFACE, ENTITY, "getMemoryWithoutUpdate", "()L" + MEMORY + ";");
      var(ASTORE, 7);
      override("$lightSourceOverride", TOKEN, 8);
      override("$lightColorOverride", COLOR, 9);
      var(ALOAD, 8); var absent = jump(IFNULL);
      var(ALOAD, 9); jump(IFNULL, absent);
      var(ALOAD, 4); var(ALOAD, 8); var(ALOAD, 9); light();
      jump(GOTO, done);
      at(absent);
      Object[] overrides = {COLOR, MEMORY, TOKEN, COLOR};
      live(original(ENTITY, overrides), ENTITY, overrides);
      var(ALOAD, 0); type(INSTANCEOF, CAM + "StarSystem");
      var defaultLight = jump(IFEQ);

      // Exact Hyperspace never enters the star/orbit path. Only extend its stack maps.
      var star = CAM + "StarSystem";
      var planet = API + "PlanetAPI";
      Object[] focus = {COLOR, MEMORY, TOKEN, COLOR, star, TOKEN};
      toFrame();
      live(new FrameNode(F_APPEND, 3, new Object[]{star, TOKEN, planet}, 0, null), ENTITY,
          COLOR, MEMORY, TOKEN, COLOR, star, TOKEN, planet);
      toFrame();
      live(new FrameNode(F_CHOP, 1, null, 0, null), ENTITY, focus);
      toFrame();
      live(same(), ENTITY, focus);
      var(ALOAD, 4); var(ALOAD, 11); var(ALOAD, 6); light(); jump(GOTO, done);
      at(defaultLight);
      live(new FrameNode(F_CHOP, 2, null, 0, null), ENTITY, overrides);

      var(ALOAD, 4); op(ACONST_NULL); var(ALOAD, 0);
      field(TARGET, "lightColor", "L" + COLOR + ";"); light();
      at(done);
      live(same(), ENTITY, COLOR);
      var(ALOAD, 4); var(FLOAD, 1); call(INVOKEINTERFACE, ENTITY, "advanceEvenIfPaused", "(F)V");
      endLoop();
      edit();
      var(ALOAD, FAR); call(INVOKESTATIC, RUNTIME, "release", "(L" + BITS + ";)V");
      endEdit();
    }

    void override(String key, String type, int slot) {
      var(ALOAD, 7); constant(key);
      call(INVOKEINTERFACE, MEMORY, "get", "(Ljava/lang/String;)Ljava/lang/Object;");
      type(CHECKCAST, type); var(ASTORE, slot);
    }

    void light() {
      call(INVOKEINTERFACE, ENTITY, "setLightSource", "(L" + TOKEN + ";L" + COLOR + ";)V");
    }

    void toFrame() {
      while (next != null && !(next instanceof FrameNode)) {
        check(!(next instanceof VarInsnNode v) || v.var < FAR, "star locals");
        check(!(next instanceof IincInsnNode), "unexpected star increment");
        next = skip(next.getNext());
      }
    }

    void edit() {
      if (!patched) {
        insert = plan.inserts.computeIfAbsent(next, ignored -> new InsnList());
      }
    }

    void endEdit() { insert = null; }

    FrameNode original(Object current, Object... extra) {
      var locals = new ArrayList<>(List.of(TARGET, FLOAT, input, "java/util/List", current, ITER));
      locals.addAll(List.of(extra));
      return new FrameNode(F_FULL, locals.size(), locals.toArray(), 0, null);
    }

    FrameNode full(Object current, boolean index, Object... extra) {
      var f = original(current, extra);
      while (f.local.size() < FAR) f.local.add(TOP);
      f.local.addAll(List.of(BITS, FLOAT, FLOAT));
      if (index) f.local.add(INTEGER);
      return f;
    }

    FrameNode same() { return new FrameNode(F_SAME, 0, null, 0, null); }

    void live(FrameNode old, Object current, Object... extra) {
      var extended = full(current, true, extra);
      if (!patched && next instanceof FrameNode f) plan.frames.put(f, extended);
      frame(patched ? extended : old);
    }

    void frame(FrameNode expected) {
      if (insert != null) insert.add(expected);
      else check(take(-1) instanceof FrameNode f && f.type == expected.type
          && Objects.equals(f.local, expected.local) && Objects.equals(f.stack, expected.stack), "stack map");
    }

    void mark(LabelNode target, Object value) {
      label(target);
      frame(new FrameNode(F_SAME1, 0, null, 1, new Object[]{value}));
    }

    void label(LabelNode target) {
      if (insert != null) insert.add(target);
      else at(target);
    }

    void at(LabelNode target) {
      check(next instanceof FrameNode && nextMeaningful(target) == nextMeaningful(next), "branch destination");
    }

    LabelNode jump(int opcode) {
      if (insert == null) return ((JumpInsnNode) take(opcode)).label;
      var target = new LabelNode();
      jump(opcode, target);
      return target;
    }

    void jump(int opcode, LabelNode target) {
      if (insert != null) insert.add(new JumpInsnNode(opcode, target));
      else check(jump(opcode) == target, "branch");
    }

    void var(int opcode, int slot) {
      if (insert != null) insert.add(new VarInsnNode(opcode, slot));
      else requireVar(take(opcode), opcode, slot, LABEL);
    }

    void op(int opcode) {
      if (insert != null) insert.add(new InsnNode(opcode));
      else take(opcode);
    }

    void typeOf() { call(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;"); }

    void type(int opcode, String owner) {
      if (insert != null) insert.add(new TypeInsnNode(opcode, owner));
      else check(((TypeInsnNode) take(opcode)).desc.equals(owner), owner);
    }

    void constant(Object value) {
      if (insert != null) insert.add(new LdcInsnNode(value));
      else check(value.equals(((LdcInsnNode) take(LDC)).cst), "constant " + value);
    }

    void field(String owner, String name, String desc) {
      if (insert != null) insert.add(new FieldInsnNode(GETFIELD, owner, name, desc));
      else requireField(take(GETFIELD), GETFIELD, owner, name, desc, LABEL);
    }

    void call(int opcode, String owner, String name, String desc) {
      if (insert != null) insert.add(new MethodInsnNode(opcode, owner, name, desc));
      else {
        var c = (MethodInsnNode) take(opcode);
        requireCall(c, opcode, owner, name, desc, LABEL);
        check(c.itf == (opcode == INVOKEINTERFACE), "dispatch " + name);
      }
    }

    AbstractInsnNode skip(AbstractInsnNode n) {
      while (n instanceof LabelNode || n instanceof LineNumberNode) n = n.getNext();
      return n;
    }

    AbstractInsnNode take(int opcode) {
      var n = next;
      check(n != null && n.getOpcode() == opcode, "expected opcode " + opcode);
      next = skip(n.getNext());
      return n;
    }
  }
}
