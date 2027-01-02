package com.starsector.prepatcher.agent.hyperspace;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.hasPatchMarker;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Optimize short-lived geometry, leaving recomputation, callbacks and published boxes in RC10. */
public final class SlipstreamGeometry implements StructuredPatch<List<SlipstreamGeometry.Edit>> {
  public static final String KEY = "slipstreamGeometry";
  private static final String API = "com/fs/starfarer/api/", VEL = API + "impl/campaign/velfield/";
  public static final String BOX = VEL + "BoundingBox", STREAM = VEL + "SlipstreamTerrainPlugin2";
  private static final String SEG = STREAM + "$SlipstreamSegment", S = "L" + SEG + ";";
  private static final String HOOK = API + "StarsectorPrepatcherSlipstream", MISC = API + "util/Misc";
  private static final String VEC = "org/lwjgl/util/vector/Vector2f", V = "L" + VEC + ";";
  private static final String LIST = "java/util/List", L = "L" + LIST + ";", O = "Ljava/lang/Object;";
  private static final String ARRAY = "java/util/ArrayList", MAP = "java/util/Map", ITER = "java/util/Iterator";
  private static final String ROTATE = "(" + L + "F)" + L, LIMITS = "(" + L + ")[F";
  private static final String BOUNDS = "(" + L + "F" + O + ")[F", HULL = "(" + O + L + "Z)" + L;
  private static final String NORMAL = "(" + S + S + ")V", EDGE = "(" + S + S + "Z)F";

  record Edit(MethodNode method, AbstractInsnNode from, AbstractInsnNode until, InsnList code) {}

  @Override
  public Match<List<Edit>> match(ClassNode node) {
    boolean applied = hasPatchMarker(node, KEY);
    var edits = new ArrayList<Edit>();
    switch (node.name) {
      case BOX -> {
        hull(new Code(node, "computeConvexHull", "(" + L + ")V"), applied, edits);
        rotation(new Code(node, "rotate", ROTATE));
        limits(new Code(node, "getBoundingBox", LIMITS));
        bounds(new Code(node, "computeBox", "()V"), applied, edits);
      }
      case STREAM -> segments(new Code(node, "recompute", "()V"), applied, edits);
      default -> throw mismatch(KEY + " owner");
    }
    int hooks = 0;
    for (var m : node.methods) for (var n : m.instructions)
      if (n instanceof MethodInsnNode call && call.owner.equals(HOOK)) hooks++;
    requireCount(KEY, hooks, applied ? node.name.equals(BOX) ? 2 : 3 : 0);
    return applied ? Match.alreadyApplied(KEY) : Match.plan(edits);
  }

  @Override
  public PatchReport mutate(List<Edit> edits) {
    var report = new PatchReport();
    for (var edit : edits) {
      var insns = edit.method.instructions;
      insns.insertBefore(edit.from, edit.code);
      for (var i = edit.from; i != edit.until;) {
        var next = i.getNext();
        if (i.getOpcode() >= 0) insns.remove(i);
        i = next;
      }
      report.add(edit.method.name, 1);
    }
    return report;
  }

  // Keep the original point copy and all original control flow for inputs the helper declines.
  private static void hull(Code c, boolean applied, List<Edit> edits) {
    c.load(0); c.copy(); c.field(PUTFIELD, BOX, "points", L);
    if (applied) {
      c.load(0, 1, 0); c.field(GETFIELD, BOX, "boxComputed", "Z"); c.call(INVOKESTATIC, HOOK, "hull", HULL);
      c.ops(DUP); var fallback = c.jump(IFNULL);
      c.load(0); c.ops(SWAP); c.field(PUTFIELD, BOX, "convexHull", L); c.ops(RETURN);
      c.join(fallback); c.ops(POP);
    } else {
      var p = new InsnList();
      var fallback = new LabelNode();
      p.add(load(0)); p.add(load(1)); p.add(load(0));
      p.add(new FieldInsnNode(GETFIELD, BOX, "boxComputed", "Z"));
      p.add(hook("hull", HULL));
      p.add(new InsnNode(DUP));
      p.add(new JumpInsnNode(IFNULL, fallback));
      p.add(load(0));
      p.add(new InsnNode(SWAP));
      p.add(new FieldInsnNode(PUTFIELD, BOX, "convexHull", L));
      p.add(new InsnNode(RETURN));
      p.add(fallback);
      p.add(new FrameNode(F_SAME1, 0, null, 1, new Object[]{LIST}));
      p.add(new InsnNode(POP));
      edits.add(new Edit(c.m, c.next, c.next, p));
    }
    c.load(1); c.minSize();
    c.ops(ACONST_NULL); c.store(2); c.number(Float.MAX_VALUE); c.var(FSTORE, 3);
    var scan = c.iterator(1, 5); var pivot = c.item(5, 4);
    c.coordinate(4, "y"); c.var(FLOAD, 3); c.ops(FCMPG); var skip = c.jump(IFGE);
    c.load(4); c.store(2); c.coordinate(4, "y"); c.var(FSTORE, 3);
    c.join(skip); c.more(scan, 5, pivot);

    c.construct("java/util/HashMap"); c.store(4);
    var sort = c.iterator(1, 6); var point = c.item(6, 5);
    c.load(5, 2); var different = c.jump(IF_ACMPNE); var same = c.jump(GOTO);
    c.join(different); c.load(2, 5); c.call(INVOKESTATIC, MISC, "getAngleInDegreesStrict", "(" + V + V + ")F");
    c.var(FSTORE, 7); c.load(4, 5); c.var(FLOAD, 7);
    c.call(INVOKESTATIC, "java/lang/Float", "valueOf", "(F)Ljava/lang/Float;");
    c.call(INVOKEINTERFACE, MAP, "put", "(" + O + O + ")" + O); c.ops(POP);
    c.join(same); c.more(sort, 6, point);
    c.copy(); c.store(5); c.load(5, 2); c.list("remove", "(" + O + ")Z"); c.ops(POP);
    c.load(5); c.type(NEW, BOX + "$1"); c.ops(DUP); c.load(0, 4);
    c.call(INVOKESPECIAL, BOX + "$1", "<init>", "(L" + BOX + ";L" + MAP + ";)V");
    c.call(INVOKESTATIC, "java/util/Collections", "sort", "(" + L + "Ljava/util/Comparator;)V");

    c.load(0); c.construct(ARRAY); c.field(PUTFIELD, BOX, "convexHull", L);
    c.hull(); c.add(2);
    var loop = c.iterator(5, 7); var candidate = c.item(7, 6);
    c.hull(); c.size(); c.ops(ICONST_1); var turn = c.jump(IF_ICMPNE);
    c.hull(); c.add(6); var second = c.jump(GOTO);
    c.join(turn);
    for (int index : new int[]{ICONST_2, ICONST_1}) {
      c.hull(); c.hull(); c.size(); c.ops(index, ISUB); c.list("get", "(I)" + O); c.type(CHECKCAST, VEC);
    }
    c.load(6); c.call(INVOKESTATIC, BOX, "getTurnDir", "(" + V + V + V + ")F");
    c.var(FSTORE, 8); c.var(FLOAD, 8); c.ops(FCONST_0, FCMPG); var accept = c.jump(IFGT);
    c.hull(); c.hull(); c.size(); c.ops(ICONST_1, ISUB); c.list("remove", "(I)" + O); c.ops(POP);
    c.hull(); c.size(); c.ops(ICONST_2); c.check(c.jump(IF_ICMPGE) == turn);
    var cleared = c.jump(GOTO); c.join(accept); c.hull(); c.add(6);
    c.join(second, cleared); c.more(loop, 7, candidate);
    c.hull(); c.minSize(); c.end(RETURN);
  }

  private static void rotation(Code c) {
    c.construct(ARRAY); c.store(2);
    var loop = c.iterator(0, 4); var point = c.item(4, 3);
    c.load(2, 3); c.var(FLOAD, 1); c.call(INVOKESTATIC, MISC, "rotateAroundOrigin", "(" + V + "F)" + V);
    c.list("add", "(" + O + ")Z"); c.ops(POP);
    c.more(loop, 4, point); c.load(2); c.end(ARETURN);
  }

  private static void limits(Code c) {
    for (int i = 1; i <= 4; i++) { c.number(i < 3 ? Float.MAX_VALUE : -Float.MAX_VALUE); c.var(FSTORE, i); }
    var loop = c.iterator(0, 6); var point = c.item(6, 5);
    for (int i = 1; i <= 4; i++) {
      String axis = i % 2 == 1 ? "x" : "y";
      c.coordinate(5, axis); c.var(FLOAD, i); c.ops(i < 3 ? FCMPG : FCMPL);
      var keep = c.jump(i < 3 ? IFGE : IFLE);
      c.coordinate(5, axis); c.var(FSTORE, i); c.join(keep);
    }
    c.more(loop, 6, point); c.ops(ICONST_4); c.check(((IntInsnNode) c.take(NEWARRAY)).operand == T_FLOAT);
    for (int i = 1; i <= 4; i++) { c.ops(DUP, ICONST_0 + i - 1); c.var(FLOAD, i); c.ops(FASTORE); }
    c.end(ARETURN);
  }

  private static void bounds(Code c, boolean applied, List<Edit> edits) {
    c.next = only(calls(c.m, INVOKESTATIC, MISC, "normalise", "(" + V + ")" + V), KEY);
    c.next = nextMeaningful(c.next);
    c.store(9); c.coordinate(9, "y"); c.ops(F2D); c.call(INVOKESTATIC, "java/lang/Math", "acos", "(D)D");
    c.ops(D2F); c.field(GETSTATIC, MISC, "DEG_PER_RAD", "F"); c.ops(FMUL); c.var(FSTORE, 10);
    c.hull(); c.var(FLOAD, 10);
    var start = c.next;
    if (applied) {
      c.load(0); c.call(INVOKESTATIC, HOOK, "bounds", BOUNDS);
    } else {
      c.call(INVOKESTATIC, BOX, "rotate", ROTATE); c.store(11); c.load(11);
      c.call(INVOKESTATIC, BOX, "getBoundingBox", LIMITS);
      c.replace(edits, start, "bounds", BOUNDS, load(0));
    }
    c.store(12); c.reads(11, applied ? 0 : 1);
  }

  private static void segments(Code c, boolean applied, List<Edit> edits) {
    c.next = only(calls(c.m, INVOKESTATIC, MISC, "normalise", "(" + V + ")" + V), KEY);
    c.next = nextMeaningful(c.next);
    c.store(14); c.load(10, 14); c.field(PUTFIELD, SEG, "dir", V);
    c.segment(10, "dir"); c.store(14); c.load(9); var first = c.jump(IFNULL);
    c.load(11); var middle = c.jump(IFNONNULL);
    c.join(first); c.segment(10, "normal"); c.coordinate(14, "y"); c.ops(FNEG); c.coordinate(14, "x");
    c.call(INVOKEVIRTUAL, VEC, "set", "(FF)V"); var done = c.jump(GOTO);
    c.join(middle);
    if (applied) {
      c.load(9, 10); c.call(INVOKESTATIC, HOOK, "normal", NORMAL);
    } else {
      c.segment(9, "dir"); c.segment(10, "dir"); c.vector("add"); c.store(15);
      c.load(15); c.number(.5f); c.call(INVOKEVIRTUAL, VEC, "scale", "(F)Lorg/lwjgl/util/vector/Vector;"); c.ops(POP);
      c.segment(10, "normal"); c.coordinate(15, "y"); c.ops(FNEG); c.coordinate(15, "x");
      c.call(INVOKEVIRTUAL, VEC, "set", "(FF)V");
      c.replace(edits, middle, "normal", NORMAL, load(9), load(10));
    }
    c.join(done); c.reads(15, applied ? 0 : 3);
    for (int slot = 15; slot <= 18; slot++) { c.ops(FCONST_0); c.var(FSTORE, slot); }
    c.load(9); var end = c.jump(IFNULL); c.segment(10, "loc"); c.segment(9, "loc");
    c.vector("sub"); c.store(19); c.load(19); c.call(INVOKEVIRTUAL, VEC, "length", "()F");
    c.var(FSTORE, 15); c.var(FLOAD, 15); c.sprite(2, "getWidth"); c.ops(FDIV); c.var(FSTORE, 16);
    c.load(0); c.field(GETFIELD, STREAM, "dynamic", "Z"); var dynamic = c.jump(IFNE);
    c.var(FLOAD, 16); c.sprite(2, "getHeight"); c.load(10); c.field(GETFIELD, SEG, "width", "F");
    c.ops(FDIV); c.call(INVOKESTATIC, "java/lang/Math", "min", "(FF)F"); c.var(FSTORE, 16);
    c.join(dynamic);
    for (int side : new int[]{FADD, FSUB}) {
      var start = c.next;
      if (applied) {
        c.load(10, 9); c.ops(side == FADD ? ICONST_1 : ICONST_0); c.call(INVOKESTATIC, HOOK, "edge", EDGE);
      } else {
        c.offset(10, 20, side); c.offset(9, 21, side); c.load(20, 21); c.vector("sub");
        c.call(INVOKEVIRTUAL, VEC, "length", "()F");
        c.replace(edits, start, "edge", EDGE, load(10), load(9), new InsnNode(side == FADD ? ICONST_1 : ICONST_0));
      }
      c.var(FSTORE, 22); c.var(FLOAD, 22); c.sprite(3, "getWidth"); c.ops(FDIV); c.sprite(3, "getHeight");
      c.ops(FMUL); c.load(0); var params = STREAM + "$SlipstreamParams2";
      c.field(GETFIELD, STREAM, "params", "L" + params + ";"); c.field(GETFIELD, params, "edgeWidth", "F");
      c.ops(FDIV); c.var(FSTORE, side == FADD ? 17 : 18);
    }
    // These slots are reused by the untouched bend calculation (two and four reads).
    c.join(end); c.reads(20, applied ? 2 : 8); c.reads(21, applied ? 4 : 10);
  }

  private static VarInsnNode load(int v) { return new VarInsnNode(ALOAD, v); }

  private static MethodInsnNode hook(String name, String desc) {
    return new MethodInsnNode(INVOKESTATIC, HOOK, name, desc, false);
  }

  private static final class Code {
    final MethodNode m;
    AbstractInsnNode next;

    Code(ClassNode node, String name, String desc) {
      m = requireMethod(node, name, desc);
      next = firstExecutable(m);
      check(m.tryCatchBlocks.isEmpty() && (m.access & (ACC_NATIVE | ACC_ABSTRACT | ACC_SYNCHRONIZED)) == 0);
      check(((m.access & ACC_STATIC) != 0) == (name.equals("rotate") || name.equals("getBoundingBox")));
    }
    void check(boolean ok) {
      if (!ok) throw mismatch(KEY + " unexpected instruction in " + m.name + " at "
          + (next == null ? "end" : m.instructions.indexOf(next)));
    }
    void replace(List<Edit> edits, AbstractInsnNode from, String name, String desc, AbstractInsnNode... args) {
      var last = previousMeaningful(next);
      for (var i = from; i != last; i = i.getNext()) check(!(i instanceof FrameNode));
      check(!hasExternalControlFlowEntry(m, from, last));
      var p = new InsnList();
      for (var arg : args) p.add(arg);
      p.add(hook(name, desc));
      edits.add(new Edit(m, from, next, p));
    }
    void reads(int local, int count) {
      for (var n : m.instructions)
        if (n instanceof VarInsnNode v && v.getOpcode() == ALOAD && v.var == local) count--;
      check(count == 0);
    }
    AbstractInsnNode take(int op) {
      var n = next;
      check(n != null && n.getOpcode() == op);
      next = nextMeaningful(n);
      return n;
    }
    void end(int op) { take(op); check(next == null); }
    void ops(int... ops) { for (int op : ops) take(op); }
    void var(int op, int local) { check(((VarInsnNode) take(op)).var == local); }
    void load(int... locals) { for (int local : locals) var(ALOAD, local); }
    void store(int local) { var(ASTORE, local); }
    void number(float v) { check(Float.valueOf(v).equals(((LdcInsnNode) take(LDC)).cst)); }
    void type(int op, String name) { check(name.equals(((TypeInsnNode) take(op)).desc)); }
    void field(int op, String owner, String name, String desc) { requireField(take(op), op, owner, name, desc, KEY); }
    void call(int op, String owner, String name, String desc) {
      var call = (MethodInsnNode) take(op);
      requireCall(call, op, owner, name, desc, KEY);
      check(call.itf == (op == INVOKEINTERFACE));
    }
    AbstractInsnNode jump(int op) { return nextMeaningful(((JumpInsnNode) take(op)).label); }
    void join(AbstractInsnNode... labels) { for (var label : labels) check(next == label); }
    void list(String name, String desc) { call(INVOKEINTERFACE, LIST, name, desc); }
    void size() { list("size", "()I"); }
    void minSize() {
      size(); ops(ICONST_3); var enough = jump(IF_ICMPGE);
      load(0); ops(ICONST_0); field(PUTFIELD, BOX, "boxComputed", "Z"); ops(RETURN); join(enough);
    }
    void add(int v) { load(v); list("add", "(" + O + ")Z"); ops(POP); }
    void hull() { load(0); field(GETFIELD, BOX, "convexHull", L); }
    void construct(String owner) { type(NEW, owner); ops(DUP); call(INVOKESPECIAL, owner, "<init>", "()V"); }
    void copy() {
      type(NEW, ARRAY); ops(DUP); load(1); call(INVOKESPECIAL, ARRAY, "<init>", "(Ljava/util/Collection;)V");
    }
    AbstractInsnNode iterator(int src, int it) {
      load(src); list("iterator", "()L" + ITER + ";"); store(it); return jump(GOTO);
    }
    AbstractInsnNode item(int it, int local) {
      var start = next;
      load(it); call(INVOKEINTERFACE, ITER, "next", "()" + O); type(CHECKCAST, VEC); store(local);
      return start;
    }
    void more(AbstractInsnNode test, int it, AbstractInsnNode start) {
      join(test); load(it); call(INVOKEINTERFACE, ITER, "hasNext", "()Z"); check(start == jump(IFNE));
    }
    void coordinate(int v, String axis) { load(v); field(GETFIELD, VEC, axis, "F"); }
    void segment(int v, String name) { load(v); field(GETFIELD, SEG, name, V); }
    void vector(String name) { construct(VEC); call(INVOKESTATIC, VEC, name, "(" + V + V + V + ")" + V); }
    void sprite(int v, String name) { load(v); call(INVOKEINTERFACE, API + "graphics/SpriteAPI", name, "()F"); }
    void offset(int segment, int temp, int side) {
      type(NEW, VEC); ops(DUP); segment(segment, "loc");
      call(INVOKESPECIAL, VEC, "<init>", "(Lorg/lwjgl/util/vector/ReadableVector2f;)V"); store(temp);
      for (String axis : List.of("x", "y")) {
        load(temp); ops(DUP); field(GETFIELD, VEC, axis, "F"); segment(segment, "normal");
        field(GETFIELD, VEC, axis, "F"); load(segment); field(GETFIELD, SEG, "width", "F");
        ops(FMUL); number(.5f); ops(FMUL, side); field(PUTFIELD, VEC, axis, "F");
      }
    }
  }
}
