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
import org.objectweb.asm.tree.*;

/** Four independent endpoints per render, including during recursive draws. */
public final class ContrailVectorReuse implements StructuredPatch<ContrailVectorReuse.Plan> {
  public static final String TARGET = "com/fs/starfarer/campaign/fleet/ContrailEngineV2";
  private static final String POINT = TARGET + "$ContrailPoint";
  private static final String V = "org/lwjgl/util/vector/Vector2f", D = "L" + V + ";";
  private static final String COPY = "(Lorg/lwjgl/util/vector/ReadableVector2f;)";
  private static final String OP = "(" + D + D + D + ")" + D;
  private static final String INTERSECT = "(" + D + D + D + D + ")" + D;
  private static final String SITE = "ContrailEngineV2.render";
  private static final List<String> SCRATCH = List.of(V, V, V, V);
  private final ClassLoader resources;

  private record Site(AbstractInsnNode allocation, AbstractInsnNode dup, MethodInsnNode ctor, int slot) {}
  record Plan(MethodNode method, List<Site> sites) {}

  public ContrailVectorReuse() { this(null); }
  public ContrailVectorReuse(ClassLoader loader) {
    resources = loader == null ? ClassLoader.getSystemClassLoader() : loader;
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    require(TARGET.equals(node.name), "owner");
    var m = requireMethod(node, "render", "(F)V");
    require(m.access == ACC_PUBLIC && m.tryCatchBlocks.isEmpty(), "dispatch or handlers");
    int allocations = countNew(m, V);
    boolean patched = allocations == 4;
    require(patched || allocations == 8, "unexpected vector allocation count " + allocations);
    var scan = new Scan(patched);
    if (patched) scan.prologue(m);
    var helper = scan.geometry(m);
    checkIntersection(helper);
    if (patched) return Match.alreadyApplied(SITE + " local vectors verified");
    return Match.plan(new Plan(m, scan.sites));
  }

  // The utility's owner and name differ between distributions. Each argument must be
  // consumed immediately by a coordinate read or by the Vector2f copy constructor.
  private void checkIntersection(MethodInsnNode call) {
    require(call.owner.startsWith("com/fs/util/"), "intersection owner");
    try (var in = resources.getResourceAsStream(call.owner + ".class")) {
      require(in != null, "missing intersection utility");
      var owner = readClass(in.readAllBytes());
      var m = requireMethod(owner, call.name, INTERSECT);
      require(owner.name.equals(call.owner) && (m.access & ACC_STATIC) != 0, "intersection dispatch");
      int inputs = 0;
      for (var n : m.instructions) {
        if (!(n instanceof VarInsnNode v) || v.var >= 4 || v.getOpcode() != ALOAD) continue;
        var use = nextMeaningful(v);
        require(use instanceof FieldInsnNode f && f.getOpcode() == GETFIELD && f.owner.equals(V)
            && f.desc.equals("F") && (f.name.equals("x") || f.name.equals("y"))
            || use instanceof MethodInsnNode c && callMatches(c, INVOKESPECIAL, V, "<init>", COPY + "V"),
            "intersection retains or forwards an input");
        inputs |= 1 << v.var;
      }
      require(inputs == 15, "intersection inputs");
    } catch (IOException e) {
      throw mismatch(SITE + " cannot read intersection utility: " + e.getMessage());
    }
  }

  @Override
  public PatchReport mutate(Plan plan) {
    var m = plan.method;
    // Insert after this and alpha. Relative frames then describe the same suffix as before.
    for (var n : m.instructions) {
      if (n instanceof VarInsnNode v && v.var >= 2) v.var += 4;
      if (n instanceof IincInsnNode i && i.var >= 2) i.var += 4;
      if (n instanceof FrameNode f && (f.type == F_FULL || f.type == F_NEW)) f.local.addAll(2, SCRATCH);
    }
    if (m.localVariables != null) for (var v : m.localVariables) if (v.index >= 2) v.index += 4;
    for (var annotations : Arrays.asList(m.visibleLocalVariableAnnotations, m.invisibleLocalVariableAnnotations))
      if (annotations != null) for (var a : annotations) a.index.replaceAll(i -> i < 2 ? i : i + 4);
    m.maxLocals += 4;
    var init = new InsnList();
    for (int slot = 2; slot < 6; slot++) {
      init.add(new TypeInsnNode(NEW, V));
      init.add(new InsnNode(DUP));
      init.add(new MethodInsnNode(INVOKESPECIAL, V, "<init>", "()V"));
      init.add(new VarInsnNode(ASTORE, slot));
    }
    m.instructions.insert(init);
    for (var site : plan.sites) {
      m.instructions.set(site.allocation, new VarInsnNode(ALOAD, site.slot));
      m.instructions.remove(site.dup);
      if (site.ctor.desc.equals("()V")) m.instructions.remove(site.ctor);
      else m.instructions.set(site.ctor, new MethodInsnNode(INVOKEVIRTUAL, V, "set", COPY + D));
    }
    var report = new PatchReport();
    report.add("contrail vector sites", plan.sites.size());
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    require(match(node).alreadyApplied, "missing local vectors");
  }

  private static void require(boolean ok, String detail) {
    if (!ok) throw mismatch(SITE + " " + detail);
  }

  private static final class Scan {
    private final boolean patched;
    private final List<Site> sites = new ArrayList<>();
    private final Set<Integer> vectors = new HashSet<>();
    private final Set<AbstractInsnNode> uses = new HashSet<>();
    private AbstractInsnNode next;

    Scan(boolean patched) { this.patched = patched; }

    void prologue(MethodNode m) {
      next = firstMeaningful(m);
      for (int slot = 2; slot < 6; slot++) {
        allocation();
        call(INVOKESPECIAL, "<init>", "()V");
        local(ASTORE, slot);
        vectors.add(slot);
      }
      require(!hasExternalControlFlowEntry(m, firstMeaningful(m), previousMeaningful(next)), "scratch entry");
    }

    MethodInsnNode geometry(MethodNode m) {
      var copies = calls(m, patched ? INVOKEVIRTUAL : INVOKESPECIAL, V,
          patched ? "set" : "<init>", COPY + (patched ? D : "V"));
      requireCount(SITE + " perpendicular copies", copies.size(), 3);
      AbstractInsnNode start = copies.get(0);
      for (int i = patched ? 3 : 4; i > 0; i--) start = previousMeaningful(start);
      var skip = requireJump(previousMeaningful(start), IFNULL, SITE).label;
      next = start;
      var current = edge(2);
      var following = edge(4);
      var first = intersection(m.instructions, current, following, skip);

      // Only the current pair survives the first intersection. The other pair is
      // free for the preceding point. After the second test both pairs are dead.
      int previous = local(ALOAD);
      require(((JumpInsnNode) take(IFNULL)).label == skip, "previous point guard");
      var preceding = edge(4);
      require(preceding.point == previous, "previous point");
      var second = intersection(m.instructions, current, preceding, skip);
      require(first.owner.equals(second.owner) && first.name.equals(second.name), "intersection mismatch");
      take(FLOAD); take(FCONST_0); take(FCMPL);
      require(((JumpInsnNode) take(IFLE)).label == skip, "dot product guard");
      int left = difference(previous, current.point, 2);
      int right = difference(following.point, current.point, 3);
      local(ALOAD, left); local(ALOAD, right);
      var dot = call(INVOKESTATIC, "dot", "(" + D + D + ")F");
      require(m.instructions.indexOf(skip) > m.instructions.indexOf(dot)
          && !hasExternalControlFlowEntry(m, start, dot), "geometry control flow");
      checkLocals(m);
      return first;
    }

    private void checkLocals(MethodNode m) {
      int depth = 0;
      for (var n : m.instructions) {
        if (n instanceof VarInsnNode v && vectors.contains(v.var)
            && (v.getOpcode() == ALOAD || v.getOpcode() == ASTORE || patched && v.var < 6))
          require(uses.contains(v), "unexpected vector use");
        if (patched && n instanceof IincInsnNode i) require(i.var >= 6, "scratch overwrite");
        if (!(n instanceof FrameNode f)) continue;
        if (f.type == F_FULL || f.type == F_NEW) {
          depth = f.local.size();
          require(depth >= 2 && TARGET.equals(f.local.get(0)) && FLOAT.equals(f.local.get(1)), "argument frame");
          if (patched) require(depth >= 6 && f.local.subList(2, 6).equals(SCRATCH), "scratch frame");
        } else {
          require(depth > 0, "missing initial full frame");
          if (f.type == F_APPEND) depth += f.local.size();
          if (f.type == F_CHOP) depth -= f.local.size();
        }
        require(depth >= (patched ? 6 : 2), "truncated frame");
      }
      require(depth > 0, "missing frames");
    }

    private record Edge(int point, int minus, int plus) {}

    private Edge edge(int slot) {
      int point = vector(slot, true);
      int minus = store();
      local(ALOAD, minus);
      field(point, "width", "F");
      take(FCONST_2); take(FDIV);
      require(isFloat((LdcInsnNode) take(LDC), 1.5f), "width factor");
      take(FMUL);
      call(INVOKEVIRTUAL, "scale", "(F)Lorg/lwjgl/util/vector/Vector;");
      take(POP);
      field(point, "point", D);
      local(ALOAD, minus);
      vector(slot + 1, false);
      call(INVOKESTATIC, "add", OP);
      int plus = store();
      field(point, "point", D);
      local(ALOAD, minus); local(ALOAD, minus);
      call(INVOKESTATIC, "sub", OP);
      local(ASTORE, minus);
      return new Edge(point, minus, plus);
    }

    private MethodInsnNode intersection(InsnList code, Edge a, Edge b, LabelNode skip) {
      local(ALOAD, a.minus); local(ALOAD, a.plus);
      local(ALOAD, b.minus); local(ALOAD, b.plus);
      var helper = (MethodInsnNode) take(INVOKESTATIC);
      require(!helper.itf && helper.desc.equals(INTERSECT), "intersection signature");
      int result = local(ASTORE);
      require(local(ALOAD) == result, "intersection result");
      // Leave fade bookkeeping alone, but no branch may reenter with overwritten endpoints.
      var resume = nextMeaningful(((JumpInsnNode) take(IFNULL)).label);
      require(resume != null, "missing intersection continuation");
      while (next != resume) {
        require(next != null && !(next instanceof TableSwitchInsnNode || next instanceof LookupSwitchInsnNode),
            "intersection continuation");
        if (next instanceof JumpInsnNode j && j.label != skip)
          require(code.indexOf(j.label) > code.indexOf(j) && code.indexOf(j.label) < code.indexOf(resume),
              "fade branch");
        next = nextMeaningful(next);
      }
      return helper;
    }

    private int difference(int from, int to, int slot) {
      field(from, "point", D);
      field(to, "point", D);
      vector(slot, false);
      call(INVOKESTATIC, "sub", OP);
      return store();
    }

    private int vector(int slot, boolean copy) {
      var start = next;
      if (patched) local(ALOAD, slot);
      else allocation();
      int point = -1;
      if (copy) {
        point = local(ALOAD);
        requireField(take(GETFIELD), GETFIELD, POINT, "perp", D, SITE);
      }
      if (!patched) {
        var ctor = call(INVOKESPECIAL, "<init>", copy ? COPY + "V" : "()V");
        sites.add(new Site(start, nextMeaningful(start), ctor, slot));
      } else if (copy) call(INVOKEVIRTUAL, "set", COPY + D);
      return point;
    }

    private void allocation() {
      require(((TypeInsnNode) take(NEW)).desc.equals(V), "allocation type");
      take(DUP);
    }
    private void field(int point, String name, String desc) {
      require(local(ALOAD) == point, "point receiver");
      requireField(take(GETFIELD), GETFIELD, POINT, name, desc, SITE);
    }
    private MethodInsnNode call(int opcode, String name, String desc) {
      var call = (MethodInsnNode) take(opcode);
      requireCall(call, opcode, V, name, desc, SITE);
      require(!call.itf, "vector invocation kind");
      return call;
    }
    private int store() {
      uses.add(next);
      int slot = local(ASTORE);
      require(vectors.add(slot), "aliased vector locals");
      return slot;
    }
    private void local(int opcode, int slot) {
      uses.add(next);
      require(local(opcode) == slot, "vector flow");
    }
    private int local(int opcode) { return ((VarInsnNode) take(opcode)).var; }
    private AbstractInsnNode take(int opcode) {
      var n = next;
      require(n != null && n.getOpcode() == opcode, "expected opcode " + opcode);
      next = nextMeaningful(n);
      return n;
    }
  }
}
