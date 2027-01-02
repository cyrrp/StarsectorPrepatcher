package com.starsector.prepatcher.agent.hyperspace;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.hasPatchMarker;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.hyperspace.HyperspacePatches.*;
import static org.objectweb.asm.Opcodes.*;

/** RC10 still chooses the rectangle, iteration, buffers and column budget. Only advance a loop's initial index. */
public final class StormGrid implements StructuredPatch<List<StormGrid.Loop>> {
  public static final String KEY = "hyperspaceGridSteps";
  private static final String ACTIVE = "[[L" + HYPER_TERRAIN + "$CellStateTracker;";
  record Loop(MethodNode method, AbstractInsnNode start, InsnList prefix) {}

  // Only an unfamiliar unmodified loop may be omitted. An existing
  // marker still requires the envelope's full postcondition check.
  public static boolean supported(ClassNode node) {
    if (hasPatchMarker(node, KEY)) return true;
    try {
      scan(node, false);
      return true;
    } catch (com.starsector.prepatcher.agent.patch.StructuralMismatchException absent) {
      return false;
    }
  }

  @Override
  public Match<List<Loop>> match(ClassNode node) {
    var loops = scan(node, hasPatchMarker(node, KEY));
    return loops.isEmpty() ? Match.alreadyApplied(KEY) : Match.plan(loops);
  }

  @Override
  public PatchReport mutate(List<Loop> loops) {
    var report = new PatchReport();
    for (var loop : loops) {
      loop.method.instructions.insertBefore(loop.start, loop.prefix);
      report.add(loop.method.name, 1);
    }
    return report;
  }

  @Override
  public void verify(List<Loop> plan, ClassNode node) {
    scan(node, true);
  }

  private static List<Loop> scan(ClassNode node, boolean applied) {
    var loops = new ArrayList<Loop>();
    if (node.name.equals(HYPER_TERRAIN)) {
      var m = requireMethod(node, "clearCellsNotNearPlayer", "(L" + HYPER_TERRAIN + ";)V");
      var p = new InsnList();
      field(p, HYPER_TERRAIN, "tiles", "[[I");
      field(p, HYPER_TERRAIN, "activeCells", ACTIVE);
      for (int local = 11; local <= 15; local++) p.add(new VarInsnNode(ILOAD, local));
      p.add(new MethodInsnNode(INVOKESTATIC, HOOK, "clearDistantCells", "(I[[I[[Ljava/lang/Object;IIIII)I", false));
      var c = new Code(m, HYPER_TERRAIN, 15);
      c.load(11, 15); c.ops(ISUB);
      c.loop(loops, p, applied, 16);
      clear(c);
    } else {
      if (!node.name.equals(AUTOMATON)) throw mismatch(KEY + " owner");
      neighbors(new Code(requireMethod(node, "getLiveCountAround", "(II)I"), AUTOMATON, -1));
      var m = requireMethod(node, "updateCells", "(F)V");
      var p = new InsnList();
      p.add(new VarInsnNode(ILOAD, 3));
      p.add(new VarInsnNode(ALOAD, 0));
      p.add(new LdcInsnNode(Type.getObjectType(AUTOMATON)));
      field(p, AUTOMATON, "cells", "[[I");
      field(p, AUTOMATON, "next", "[[I");
      p.add(new MethodInsnNode(INVOKESTATIC, HOOK, "advanceStormColumns",
          "(IILjava/lang/Object;Ljava/lang/Class;[[I[[I)I", false));
      var c = new Code(m, AUTOMATON, 3);
      c.get("currentColumn", "I");
      c.loop(loops, p, applied, 4);
      update(c);

      m = requireMethod(node, "advance", "(F)V");
      p = new InsnList();
      field(p, AUTOMATON, "cells", "[[I");
      field(p, AUTOMATON, "next", "[[I");
      p.add(new MethodInsnNode(INVOKESTATIC, HOOK, "copyStormColumns", "(I[[I[[I)I", false));
      var init = new Code(m, AUTOMATON, 2);
      init.ops(ICONST_0);
      init.loop(loops, p, applied, 2);
      copy(init);
    }
    int count = 0;
    for (String name : List.of("clearDistantCells", "advanceStormColumns", "copyStormColumns"))
      count += countStaticCalls(node, name);
    requireCount(KEY, count, applied ? node.name.equals(AUTOMATON) ? 2 : 1 : 0);
    return loops;
  }

  private static void field(InsnList p, String owner, String name, String desc) {
    p.add(new VarInsnNode(ALOAD, 0));
    p.add(new FieldInsnNode(GETFIELD, owner, name, desc));
  }

  private static void clear(Code c) {
    var checkX = c.jump(GOTO);
    var column = c.next;
    c.load(13, 15); c.ops(ISUB); c.store(17);
    var checkY = c.jump(GOTO);
    var body = c.next;
    c.load(16, 11); var left = c.jump(IF_ICMPLT);
    c.load(17, 13); var below = c.jump(IF_ICMPLT);
    c.load(16, 12); var right = c.jump(IF_ICMPGT);
    c.load(17, 14); var keep = c.jump(IF_ICMPLE);
    c.join(left, below, right);
    c.load(16); var outsideX = c.jump(IFLT);
    c.load(17); var outsideY = c.jump(IFLT);
    c.get("activeCells", ACTIVE); c.array(16, 17); c.ops(ACONST_NULL, AASTORE);
    c.join(keep, outsideX, outsideY); c.increment(17);
    c.join(checkY); c.load(17, 14, 15); c.ops(IADD); var yEnd = c.jump(IF_ICMPGT);
    c.load(17); c.length("tiles", true); c.edge(IF_ICMPLT, body);
    c.join(yEnd); c.increment(16);
    c.join(checkX); c.load(16, 12, 15); c.ops(IADD); var done = c.jump(IF_ICMPGT);
    c.load(16); c.length("tiles", false); c.edge(IF_ICMPLT, column);
    c.join(done); c.end(RETURN);
  }

  private static void copy(Code c) {
    var checkX = c.jump(GOTO);
    var column = c.next;
    c.ops(ICONST_0); c.store(3);
    var checkY = c.jump(GOTO);
    var body = c.next;
    c.get("next", "[[I"); c.array(2, 3);
    c.get("cells", "[[I"); c.array(2, 3); c.ops(IALOAD, IASTORE);
    c.increment(3);
    c.join(checkY); c.load(3); c.length("next", true); c.edge(IF_ICMPLT, body);
    c.increment(2);
    c.join(checkX); c.load(2); c.length("next", false); c.edge(IF_ICMPLT, column);
    c.self(); c.ops(ICONST_0);
    c.putColumn(); c.end(RETURN);
  }

  private static void update(Code c) {
    var checkX = c.jump(GOTO);
    var column = c.next;
    c.ops(ICONST_0); c.store(5);
    var checkY = c.jump(GOTO);
    var body = c.next;
    c.get("cells", "[[I"); c.array(4, 5); c.ops(IALOAD); c.store(6);
    c.load(6); var live = c.jump(IFNE);
    c.self(); c.load(4, 5);
    c.call(INVOKEVIRTUAL, AUTOMATON, "getLiveCountAround", "(II)I");
    c.store(7);
    c.load(7); c.ops(ICONST_2); var unchanged = c.jump(IF_ICMPNE);
    c.write(ICONST_1);
    var born = c.jump(GOTO);
    c.join(live); c.load(6); c.ops(ICONST_1); var others = c.jump(IF_ICMPNE);
    c.write(ICONST_2);
    var dying = c.jump(GOTO);
    c.join(others); c.load(6); c.ops(ICONST_2); var other = c.jump(IF_ICMPNE);
    c.write(ICONST_0);
    c.join(unchanged, born, dying, other); c.increment(5);
    c.join(checkY); c.load(5); c.length("cells", true); c.edge(IF_ICMPLT, body);
    c.increment(4);
    c.join(checkX); c.load(4); c.length("cells", false); var done = c.jump(IF_ICMPGE);
    c.load(4, 3); c.edge(IF_ICMPLT, column);
    c.join(done); c.self(); c.load(3); c.putColumn(); c.end(RETURN);
  }

  private static void neighbors(Code c) {
    c.ops(ICONST_0); c.store(3);
    var checkX = c.lower(1, 4);
    var column = c.next;
    var checkY = c.lower(2, 5);
    var body = c.next;
    c.load(4, 1); var dx = c.jump(IF_ICMPNE);
    c.load(5, 2); var dy = c.jump(IF_ICMPNE);
    var center = c.jump(GOTO);
    c.join(dx, dy); c.get("cells", "[[I"); c.array(4, 5);
    c.ops(IALOAD, ICONST_1); var dead = c.jump(IF_ICMPNE);
    c.increment(3);
    c.join(center, dead); c.increment(5);
    c.join(checkY); c.upper(2, 5, body); c.increment(4);
    c.join(checkX); c.upper(1, 4, column);
    c.load(3); c.end(IRETURN);
  }

  /** Match only the loops. Ignore line numbers and frame encoding, preserve all original control flow. */
  private static final class Code {
    final MethodNode method;
    final String owner;
    final AbstractInsnNode start;
    AbstractInsnNode next;

    Code(MethodNode method, String owner, int after) {
      this.method = method;
      this.owner = owner;
      check(method.tryCatchBlocks.isEmpty() && ((method.access & ACC_STATIC) != 0) == owner.equals(HYPER_TERRAIN));
      next = firstExecutable(method);
      if (after >= 0) {
        while (!(next instanceof VarInsnNode v && v.getOpcode() == ISTORE && v.var == after)) {
          check(next != null);
          next = nextMeaningful(next);
        }
        next = after == 2 ? previousMeaningful(next) : nextMeaningful(next);
      }
      start = next;
    }

    void check(boolean ok) {
      if (!ok) throw mismatch(KEY + " unexpected instruction in " + method.name + " at " + (next == null ? "end" : method.instructions.indexOf(next)));
    }

    void loop(List<Loop> loops, InsnList code, boolean applied, int index) {
      store(index);
      code.insert(new VarInsnNode(ILOAD, index));
      code.add(new VarInsnNode(ISTORE, index));
      if (!applied) {
        loops.add(new Loop(method, next, code));
        return;
      }
      for (var n : code) {
        var actual = take(n.getOpcode());
        if (n instanceof VarInsnNode v) check(((VarInsnNode) actual).var == v.var);
        else if (n instanceof FieldInsnNode f) {
          var a = (FieldInsnNode) actual;
          check(f.owner.equals(a.owner) && f.desc.equals(a.desc) && f.name.equals(a.name));
        } else if (n instanceof MethodInsnNode m) {
          check(callMatches((MethodInsnNode) actual, INVOKESTATIC, HOOK, m.name, m.desc));
        } else if (n instanceof LdcInsnNode k) check(k.cst.equals(((LdcInsnNode) actual).cst));
        else check(false);
      }
    }

    AbstractInsnNode take(int op) {
      var n = next;
      check(n != null && n.getOpcode() == op);
      next = nextMeaningful(n);
      return n;
    }

    void ops(int... values) { for (int op : values) take(op); }
    void self() { check(((VarInsnNode) take(ALOAD)).var == 0); }
    void load(int... args) { for (int index : args) check(((VarInsnNode) take(ILOAD)).var == index); }
    void store(int index) { check(((VarInsnNode) take(ISTORE)).var == index); }
    void increment(int index) {
      var n = (IincInsnNode) take(IINC);
      check(n.var == index && n.incr == 1);
    }

    AbstractInsnNode jump(int op) { return nextMeaningful(((JumpInsnNode) take(op)).label); }
    void join(AbstractInsnNode... labels) { for (var target : labels) check(next == target); }
    void edge(int op, AbstractInsnNode to) { check(jump(op) == to); }
    void end(int op) {
      var end = take(op);
      check(next == null && !hasExternalControlFlowEntry(method, start, previousMeaningful(end)));
    }

    void call(int op, String type, String name, String desc) {
      check(callMatches((MethodInsnNode) take(op), op, type, name, desc));
    }

    void get(String name, String desc) {
      self();
      requireField(take(GETFIELD), GETFIELD, owner, name, desc, KEY);
    }
    void putColumn() { requireField(take(PUTFIELD), PUTFIELD, owner, "currentColumn", "I", KEY); }
    void length(String field, boolean height) {
      get(field, "[[I");
      if (height) ops(ICONST_0, AALOAD);
      take(ARRAYLENGTH);
    }
    void array(int x, int y) { load(x); take(AALOAD); load(y); }
    void write(int constant) { get("next", "[[I"); array(4, 5); ops(constant, IASTORE); }
    AbstractInsnNode lower(int arg, int index) {
      take(ICONST_0); load(arg); ops(ICONST_1, ISUB);
      call(INVOKESTATIC, "java/lang/Math", "max", "(II)I");
      store(index); return jump(GOTO);
    }
    void upper(int arg, int index, AbstractInsnNode target) {
      load(index, arg); ops(ICONST_1, IADD);
      length("cells", arg == 2); ops(ICONST_1, ISUB);
      call(INVOKESTATIC, "java/lang/Math", "min", "(II)I");
      edge(IF_ICMPLE, target);
    }
  }
}
