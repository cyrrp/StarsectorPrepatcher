package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.OwnedTemplates.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation.LocationToken;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;

/** Gate only advance. Both the normal path and a forced refresh use the current projection. */
public final class DistantOrbitCadence implements StructuredPatch<DistantOrbitCadence.Plan> {
  public static final String TARGET = OrbitProjectionCache.TARGET;
  private static final String CAM = "com/fs/starfarer/campaign/";
  private static final String TOKEN = "com/fs/starfarer/api/campaign/SectorEntityToken";
  private static final String V = "org/lwjgl/util/vector/Vector2f";
  private static final String D = "L" + V + ";";
  private static final String REMAINING = "smo$distantOrbitRemaining";
  private static final String STEP = "smo$advanceDistantOrbit";
  private static final String FAR = "smo$isDistantOrbit";
  private static final Set<String> OWNED = Set.of(REMAINING, STEP, FAR);
  private static final int PRIVATE = ACC_PRIVATE | ACC_SYNTHETIC;
  private final ClassLoader resources;

  record Plan(ClassNode orbit, MethodNode advance, List<MethodNode> helpers) {}

  public DistantOrbitCadence() {
    this(ClassLoader.getSystemClassLoader());
  }

  public DistantOrbitCadence(ClassLoader resources) {
    this.resources = resources;
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    require(TARGET.equals(node.name), "orbit owner");
    var advance = requireMethod(node, "advance", "(F)V");
    require(advance.access == ACC_PUBLIC && advance.tryCatchBlocks.isEmpty(), "advance flags/handlers");
    require(requireMethod(node, "getUpdatedLoc", "()" + D).access == ACC_PRIVATE, "projection dispatch");
    var remaining = uniqueField(node, REMAINING);
    boolean installed = remaining != null;
    if (installed) requirePrivateSyntheticField(remaining, REMAINING, "I", PRIVATE | ACC_TRANSIENT);
    new Advance(advance).check(installed);

    String owner = Cadence.class.getName().replace('.', '/');
    var template = loadOwnedTemplate(owner, "/" + owner + ".class", STEP);
    for (var field : template.fields) {
      if (!field.name.equals(REMAINING))
        require(requireField(node, field.name, field.desc).access == ACC_PRIVATE, field.name);
    }
    var helpers = new ArrayList<MethodNode>();
    for (var source : List.of(requireMethod(template, STEP, "(F)Z"), requireMethod(template, FAR, "()Z"))) {
      var helper = cloneAndRemapOwnedTemplateMethod(source, owner, TARGET, STEP);
      helper.access = PRIVATE;
      helpers.add(helper);
      if (installed) {
        var current = requireMethod(node, helper.name, helper.desc);
        require(current.access == PRIVATE && current.tryCatchBlocks.isEmpty()
            && templateBody(current).equals(templateBody(helper)), helper.name);
      }
    }
    checkOwnership(node, advance, remaining, installed ? helpers.size() : 0);
    checkDependencies();
    return installed ? Match.alreadyApplied("distant orbit gate, helpers and interpolation verified")
        : Match.plan(new Plan(node, advance, helpers));
  }

  private static void checkOwnership(ClassNode node, MethodNode advance, FieldNode remaining, int expected) {
    require(node.fields.stream().noneMatch(f -> f != remaining && OWNED.contains(f.name)), "field collision");
    int owned = 0;
    for (var m : node.methods) {
      if (OWNED.contains(m.name)) {
        owned++;
      } else if (m != advance) {
        for (var i : m.instructions) {
          if (i instanceof FieldInsnNode f && TARGET.equals(f.owner) && OWNED.contains(f.name)
              || i instanceof MethodInsnNode c && TARGET.equals(c.owner) && OWNED.contains(c.name))
            throw mismatch("unexpected cadence reference in " + m.name);
          if (i instanceof LdcInsnNode l) checkHandle(l.cst);
          if (i instanceof InvokeDynamicInsnNode call) {
            checkHandle(call.bsm);
            for (var arg : call.bsmArgs) checkHandle(arg);
          }
        }
      }
    }
    requireCount("owned cadence methods", owned, expected);
  }

  private static void checkHandle(Object value) {
    if (value instanceof Handle h && TARGET.equals(h.getOwner()))
      require(!OWNED.contains(h.getName()), "unexpected cadence handle");
    if (value instanceof ConstantDynamic c) {
      checkHandle(c.getBootstrapMethod());
      for (int i = 0; i < c.getBootstrapMethodArgumentCount(); i++) checkHandle(c.getBootstrapMethodArgument(i));
    }
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.orbit.fields.add(new FieldNode(PRIVATE | ACC_TRANSIENT, REMAINING, "I", null, null));
    plan.orbit.methods.addAll(plan.helpers);
    var normal = new LabelNode();
    var gate = new InsnList();
    gate.add(new VarInsnNode(ALOAD, 0));
    gate.add(new VarInsnNode(FLOAD, 1));
    gate.add(new MethodInsnNode(INVOKESPECIAL, TARGET, STEP, "(F)Z", false));
    gate.add(new JumpInsnNode(IFEQ, normal));
    gate.add(new InsnNode(RETURN));
    gate.add(normal);
    gate.add(new FrameNode(F_SAME, 0, null, 0, null));
    plan.advance.instructions.insert(gate);
    var report = new PatchReport();
    report.add("distant orbit cadence", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    require(match(node).alreadyApplied, "missing cadence");
  }

  // Inspect native declarations without loading game classes during transformation.
  private ClassNode dependency(String simpleName) {
    String name = CAM + simpleName;
    try (var in = resources.getResourceAsStream(name + ".class")) {
      if (in == null) throw mismatch("missing " + name);
      var node = new ClassNode();
      new ClassReader(in).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
      require(name.equals(node.name) && (node.access & (ACC_PUBLIC | ACC_INTERFACE)) == ACC_PUBLIC, name);
      return node;
    } catch (IOException e) {
      throw mismatch("cannot read " + name + ": " + e.getMessage());
    }
  }

  private void checkDependencies() {
    var engine = dependency("CampaignEngine");
    var entity = dependency("BaseCampaignEntity");
    var anchor = dependency("BaseLocation$LocationToken");
    String location = "()L" + CAM + "BaseLocation;";
    for (var type : List.of("JumpPoint", "NascentGravityWell", "fleet/CampaignFleet"))
      require(entity.name.equals(dependency(type).superName), type);
    require((CAM + "BaseLocation").equals(dependency("Hyperspace").superName), "hyperspace");
    for (var m : List.of(requireMethod(engine, "hasInstance", "()Z"),
        requireMethod(engine, "getInstance", "()L" + engine.name + ";")))
      require(m.access == (ACC_PUBLIC | ACC_STATIC), m.name);
    for (var m : List.of(requireMethod(engine, "getCurrentLocation", location),
        requireMethod(engine, "getPlayerFleet", "()L" + CAM + "fleet/CampaignFleet;"),
        requireMethod(entity, "getContainingLocation", location),
        requireMethod(entity, "getOrbit", "()Lcom/fs/starfarer/api/campaign/OrbitAPI;"),
        requireMethod(entity, "getLocation", "()" + D), requireMethod(anchor, "getLocation", "()" + D)))
      require(m.access == ACC_PUBLIC, m.name);
  }

  // Bytecode template. The only new instance state is the transient countdown.
  private static final class Cadence {
    private SectorEntityToken systemPoint, inHyperJumpPoint;
    private Vector2f prev, last;
    private float elapsedSinceUpdate, lastInterval, orbitRadius;
    private transient int smo$distantOrbitRemaining;
    private Vector2f getUpdatedLoc() { throw new AssertionError(); }

    private boolean smo$advanceDistantOrbit(float dt) {
      boolean far = dt > 0 && Float.isFinite(dt) && prev != null && last != null
          && getClass() == Cadence.class && smo$isDistantOrbit();
      int n = smo$distantOrbitRemaining;
      if (far) {
        // Stagger the first refresh without consuming game RNG.
        if (n == 0) n = 1 + ((Float.floatToRawIntBits(last.x) ^ Float.floatToRawIntBits(last.y)) & 15);
        if (n > 1) {
          smo$distantOrbitRemaining = n - 1;
          elapsedSinceUpdate += dt;
          return true;
        }
      } else {
        if (n == 0) return false;
        smo$distantOrbitRemaining = 0;
      }
      // A scheduled refresh or the first ineligible step rebases both interpolation endpoints.
      Vector2f now = getUpdatedLoc();
      prev.set(now);
      last.set(now);
      lastInterval = elapsedSinceUpdate = 0f;
      inHyperJumpPoint.getLocation().set(now);
      if (far) smo$distantOrbitRemaining = 16;
      return true;
    }

    private boolean smo$isDistantOrbit() {
      var t = inHyperJumpPoint;
      if (t == null || (t.getClass() != JumpPoint.class && t.getClass() != NascentGravityWell.class)
          || systemPoint == null || systemPoint.getClass() != LocationToken.class
          || !CampaignEngine.hasInstance()) return false;
      var engine = CampaignEngine.getInstance();
      var where = engine.getCurrentLocation();
      var entity = (BaseCampaignEntity) t;
      if (where == null || where.getClass() != Hyperspace.class || entity.getContainingLocation() != where
          || entity.getOrbit() != (Object) this) return false;
      var fleet = engine.getPlayerFleet();
      if (fleet == null || fleet.getContainingLocation() != where) return false;
      var f = fleet.getLocation();
      var p = entity.getLocation();
      var a = ((LocationToken) systemPoint).getLocation();
      if (f == null || p == null || a == null) return false;
      float dx = p.x - f.x, dy = p.y - f.y, ax = a.x - f.x, ay = a.y - f.y;
      float guard = 6001f + Math.abs(orbitRadius);
      float d = dx * dx + dy * dy, r = ax * ax + ay * ay;
      return d > 36000000f && r > guard * guard && Float.isFinite(d) && Float.isFinite(r);
    }
  }

  private static void require(boolean ok, String detail) {
    if (!ok) throw mismatch("distant orbit: " + detail);
  }

  // A shortcut bypasses the whole step. Reject any additional effects or changed interpolation flow.
  private static final class Advance {
    private AbstractInsnNode next;

    Advance(MethodNode method) {
      next = method.instructions.getFirst();
      skipDebug();
    }

    void check(boolean installed) {
      if (installed) {
        self(); var(FLOAD, 1); call(INVOKESPECIAL, TARGET, STEP, "(F)Z");
        var normal = jump(IFEQ);
        op(RETURN); at(normal, F_SAME);
      }
      self(); call(INVOKEVIRTUAL, TARGET, "getUpdatedLoc", "()" + D); var(ASTORE, 2);
      read("prev", D); var init = jump(IFNULL);
      read("last", D); var clock = jump(IFNONNULL);
      at(init, F_APPEND, V);
      for (String end : List.of("prev", "last")) {
        self(); require(((TypeInsnNode) op(NEW)).desc.equals(V), "endpoint type");
        op(DUP); call(INVOKESPECIAL, V, "<init>", "()V"); write(end, D);
      }
      for (String end : List.of("prev", "last")) {
        read(end, D); var(ALOAD, 2); set();
      }
      at(clock, F_SAME);
      self(); op(DUP); field(GETFIELD, TARGET, "elapsedSinceUpdate", "F");
      var(FLOAD, 1); op(FADD); write("elapsedSinceUpdate", "F");
      compare("x"); var changed = jump(IFNE);
      compare("y"); var interpolate = jump(IFEQ);
      at(changed, F_SAME);
      read("prev", D); read("last", D); set();
      read("last", D); var(ALOAD, 2); set();
      self(); read("elapsedSinceUpdate", "F"); write("lastInterval", "F");
      self(); op(FCONST_0); write("elapsedSinceUpdate", "F");
      at(interpolate, F_SAME);
      read("lastInterval", "F"); op(FCONST_0); op(FCMPL); var direct = jump(IFLE);
      read("elapsedSinceUpdate", "F"); read("lastInterval", "F"); op(FDIV); var(FSTORE, 3);
      var(FLOAD, 3); op(FCONST_1); op(FCMPL); var clamped = jump(IFLE);
      op(FCONST_1); var(FSTORE, 3);
      at(clamped, F_APPEND, FLOAT);
      for (String axis : List.of("x", "y")) {
        location(); component("prev", axis); component("last", axis); component("prev", axis);
        op(FSUB); var(FLOAD, 3); op(FMUL); op(FADD); field(PUTFIELD, V, axis, "F");
      }
      var done = jump(GOTO);
      at(direct, F_CHOP, (Object) null);
      location(); var(ALOAD, 2); set();
      at(done, F_SAME); op(RETURN);
      require(next == null, "trailing advance code");
    }

    private void skipDebug() {
      while (next instanceof LabelNode || next instanceof LineNumberNode) next = next.getNext();
    }

    private AbstractInsnNode op(int opcode) {
      var n = next;
      require(n != null && n.getOpcode() == opcode, "advance expected opcode " + opcode);
      next = n.getNext();
      skipDebug();
      return n;
    }

    private void at(LabelNode label, int type, Object... locals) {
      require(next instanceof FrameNode f && nextMeaningful(label) == nextMeaningful(f) && f.type == type
          && (f.local == null ? locals.length == 0 : f.local.equals(java.util.Arrays.asList(locals)))
          && (f.stack == null || f.stack.isEmpty()), "advance branch or frame");
      op(-1);
    }

    private LabelNode jump(int opcode) { return ((JumpInsnNode) op(opcode)).label; }
    private void var(int opcode, int slot) { requireVar(op(opcode), opcode, slot, "advance"); }
    private void self() { var(ALOAD, 0); }

    private void call(int opcode, String owner, String name, String desc) {
      var m = (MethodInsnNode) op(opcode);
      requireCall(m, opcode, owner, name, desc, "advance");
      require(m.itf == (opcode == INVOKEINTERFACE), name);
    }

    private void field(int opcode, String owner, String name, String desc) {
      requireField(op(opcode), opcode, owner, name, desc, "advance");
    }

    private void read(String name, String desc) { self(); field(GETFIELD, TARGET, name, desc); }
    private void write(String name, String desc) { field(PUTFIELD, TARGET, name, desc); }
    private void component(String end, String axis) { read(end, D); field(GETFIELD, V, axis, "F"); }

    private void compare(String axis) {
      var(ALOAD, 2); field(GETFIELD, V, axis, "F"); component("last", axis); op(FCMPL);
    }

    private void set() {
      call(INVOKEVIRTUAL, V, "set", "(Lorg/lwjgl/util/vector/ReadableVector2f;)" + D);
      op(POP);
    }

    private void location() {
      read("inHyperJumpPoint", "L" + TOKEN + ";");
      call(INVOKEINTERFACE, TOKEN, "getLocation", "()" + D);
    }
  }
}
