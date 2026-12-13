package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.readClass;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.OwnedTemplates.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static java.lang.Float.floatToRawIntBits;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.io.IOException;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;

/** Reuse the scalar lookup and unit vector independently. Both public conversion factors remain live. */
public final class OrbitProjectionCache implements StructuredPatch<OrbitProjectionCache.Plan> {
  public static final String TARGET = "com/fs/starfarer/campaign/StarSystem$UpdateFromSystemLocationOrbit";
  private static final String TOKEN = "com/fs/starfarer/api/campaign/SectorEntityToken";
  private static final String UTILS = "com/fs/starfarer/prototype/Utils";
  private static final String V = "org/lwjgl/util/vector/Vector2f";
  private static final String D = "L" + V + ";";
  private static final String ADD = "(" + D + D + D + ")" + D;
  private static final String CACHE = "smo$orbitProjection";
  private static final int FLAGS = ACC_PRIVATE | ACC_SYNTHETIC | ACC_TRANSIENT | ACC_VOLATILE;
  private final ClassLoader resources;

  record Plan(ClassNode orbit, MethodNode method, MethodNode replacement) {}
  private record Roles(String angle, String direction, String scalar, String degrees, String radians) {}

  public OrbitProjectionCache() {
    this(ClassLoader.getSystemClassLoader());
  }

  public OrbitProjectionCache(ClassLoader resources) {
    this.resources = resources;
  }

  private ClassNode dependency(String name) {
    try (var in = resources.getResourceAsStream(name + ".class")) {
      if (in == null) throw mismatch("missing orbit dependency " + name);
      ClassNode node = readClass(in.readAllBytes());
      require(name.equals(node.name), "dependency " + name);
      return node;
    } catch (IOException e) {
      throw mismatch("cannot read orbit dependency " + name + ": " + e.getMessage());
    }
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    require(TARGET.equals(node.name), "orbit owner");
    declaration(node, "inSystemEntity", "L" + TOKEN + ";", ACC_PRIVATE);
    declaration(node, "systemPoint", "L" + TOKEN + ";", ACC_PRIVATE);
    declaration(node, "orbitRadius", "F", ACC_PRIVATE);
    Cursor current = new Cursor(node, "getUpdatedLoc", "()" + D, ACC_PRIVATE);
    require(node.methods.stream().noneMatch(m -> m.name.equals(CACHE)), "cache name collision");
    FieldNode cache = uniqueField(node, CACHE);
    checkReferences(node, TARGET, CACHE, cache == null ? null : current.m, null);
    Roles roles = resolve();
    MethodNode expected = projection(roles);
    if (cache != null) {
      requirePrivateSyntheticField(cache, CACHE, "[F", FLAGS);
      require(templateBody(current.m).equals(templateBody(expected)), "changed orbit projection");
      return Match.alreadyApplied("orbit projection and snapshot verified");
    }
    original(current, roles);
    return Match.plan(new Plan(node, current.m, expected));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.orbit.fields.add(new FieldNode(FLAGS, CACHE, "[F", null, null));
    plan.method.instructions = plan.replacement.instructions;
    plan.method.maxStack = plan.replacement.maxStack;
    plan.method.maxLocals = plan.replacement.maxLocals;
    plan.method.localVariables = null;
    PatchReport report = new PatchReport();
    report.add("orbit projection", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    require(match(node).alreadyApplied, "missing orbit projection");
  }

  // Compiled as bytecode only. The three static references are rebound to the
  // validated RC10 fields and scalar table lookup before the method is installed.
  private static final class Projection {
    private static float degrees, radians;
    private static float table(float y, float x) { throw new AssertionError(); }
    private SectorEntityToken inSystemEntity, systemPoint;
    private float orbitRadius;
    private transient volatile float[] smo$orbitProjection;

    private Vector2f getUpdatedLoc() {
      Vector2f out = new Vector2f();
      Vector2f source = inSystemEntity.getLocation();
      // Keep Utils class initialization at the old invokestatic, before dereferencing source.
      float initialize = degrees;
      float y = source.y;
      float x = source.x;
      // Read one immutable snapshot across potentially reentrant location getters.
      float[] a = smo$orbitProjection;
      float raw = a != null && floatToRawIntBits(a[0]) == floatToRawIntBits(y)
          && floatToRawIntBits(a[1]) == floatToRawIntBits(x) ? a[2] : table(y, x);
      float angle = raw * degrees;
      Vector2f point = systemPoint.getLocation();
      float r = angle * radians;
      // Preserve a hit on quantized angles even when the underlying coordinates move.
      if (a == null || floatToRawIntBits(a[3]) != floatToRawIntBits(r)) {
        a = new float[]{y, x, raw, r, (float) Math.cos(r), (float) Math.sin(r)};
        smo$orbitProjection = a;
      }
      out.x = a[4];
      out.y = a[5];
      Vector2f.add(point, (Vector2f) out.scale(orbitRadius), out);
      return out;
    }
  }

  private static MethodNode projection(Roles roles) {
    String owner = Projection.class.getName().replace('.', '/');
    ClassNode template = loadOwnedTemplate(owner, "/" + owner + ".class", CACHE);
    MethodNode method = cloneAndRemapOwnedTemplateMethod(
        requireMethod(template, "getUpdatedLoc", "()" + D), owner, TARGET, CACHE);
    for (var n : method.instructions) {
      if (n instanceof FieldInsnNode f && f.owner.equals(TARGET) && f.getOpcode() == GETSTATIC) {
        f.owner = UTILS;
        f.name = switch (f.name) {
          case "degrees" -> roles.degrees;
          case "radians" -> roles.radians;
          default -> throw mismatch("unknown orbit factor " + f.name);
        };
      }
      if (n instanceof MethodInsnNode m && m.owner.equals(TARGET)) {
        requireCall(m, INVOKESTATIC, TARGET, "table", "(FF)F", CACHE);
        m.owner = UTILS;
        m.name = roles.scalar;
      }
    }
    requireCount("degree reads", countFields(method, GETSTATIC, UTILS, roles.degrees, "F"), 2);
    requireCount("radian reads", countFields(method, GETSTATIC, UTILS, roles.radians, "F"), 1);
    requireCount("scalar lookup", countCalls(method, INVOKESTATIC, UTILS, roles.scalar, "(FF)F"), 1);
    return method;
  }

  private static void original(Cursor s, Roles roles) {
    s.fresh(1);
    s.location("inSystemEntity");
    s.call(INVOKESTATIC, UTILS, roles.angle, "(" + D + ")F");
    s.var(FSTORE, 2);
    s.location("systemPoint");
    s.var(FLOAD, 2);
    s.call(INVOKESTATIC, UTILS, roles.direction, "(F)" + D);
    s.var(ALOAD, 0);
    s.field(GETFIELD, TARGET, "orbitRadius", "F");
    s.call(INVOKEVIRTUAL, V, "scale", "(F)Lorg/lwjgl/util/vector/Vector;");
    s.type(CHECKCAST, V);
    s.var(ALOAD, 1);
    s.call(INVOKESTATIC, V, "add", ADD);
    s.op(POP);
    s.var(ALOAD, 1);
    s.op(ARETURN);
    s.end();
  }

  // Derive the two wrapper roles independently of the orbit body, even on a repeat application.
  private Roles resolve() {
    ClassNode u = dependency(UTILS);
    var angles = u.methods.stream().filter(m -> m.desc.equals("(" + D + ")F")
        && countCalls(m, INVOKESTATIC, UTILS, null, "(FF)F") == 1).toList();
    var directions = u.methods.stream().filter(m -> m.desc.equals("(F)" + D)
        && countFields(m, GETSTATIC, UTILS, null, "F") == 1).toList();
    requireCount("orbit angle", angles.size(), 1);
    requireCount("orbit direction", directions.size(), 1);
    String angle = angles.get(0).name;
    String direction = directions.get(0).name;
    Cursor a = new Cursor(u, angle, "(" + D + ")F", ACC_PUBLIC | ACC_STATIC);
    a.var(ALOAD, 0);
    a.field(GETFIELD, V, "y", "F");
    a.var(ALOAD, 0);
    a.field(GETFIELD, V, "x", "F");
    String scalar = a.helper("(FF)F");
    String degrees = a.load("F");
    a.ops(FMUL, FRETURN);
    a.end();
    String radians = checkDirection(u, direction);
    require(!degrees.equals(radians), "aliased multipliers");
    declaration(u, degrees, "F", ACC_PUBLIC | ACC_STATIC);
    declaration(u, radians, "F", ACC_PUBLIC | ACC_STATIC);
    checkLookup(u, scalar);
    return new Roles(angle, direction, scalar, degrees, radians);
  }

  private static void declaration(ClassNode c, String name, String desc, int access) {
    require(requireField(c, name, desc).access == access, "field " + name + desc);
  }

  private static String checkDirection(ClassNode c, String name) {
    Cursor s = new Cursor(c, name, "(F)" + D, ACC_PUBLIC | ACC_STATIC);
    s.fresh(1);
    s.var(FLOAD, 0);
    String radians = s.load("F");
    s.op(FMUL);
    s.var(FSTORE, 2);
    for (String axis : new String[]{"x", "y"}) {
      s.var(ALOAD, 1);
      s.var(FLOAD, 2);
      s.op(F2D);
      s.call(INVOKESTATIC, "java/lang/Math", axis.equals("x") ? "cos" : "sin", "(D)D");
      s.op(D2F);
      s.field(PUTFIELD, V, axis, "F");
    }
    s.var(ALOAD, 1);
    s.op(ARETURN);
    s.end();
    return radians;
  }

  // The actual lookup still computes every miss. Only its inputs and absence of
  // observable effects matter, not its quadrant math or the size of the table.
  private void checkLookup(ClassNode u, String scalar) {
    var lookup = requireMethod(u, scalar, "(FF)F");
    require(lookup.access == (ACC_PUBLIC | ACC_STATIC | ACC_FINAL) && lookup.tryCatchBlocks.isEmpty()
        && totalMethodCalls(lookup) == 0 && !containsWriteOrMonitor(lookup), "impure angle lookup");
    String table = null;
    for (var n : lookup.instructions) {
      if (n instanceof LdcInsnNode ldc) require(!(ldc.cst instanceof ConstantDynamic), "dynamic lookup input");
      if (!(n instanceof FieldInsnNode f)) continue;
      require(f.getOpcode() == GETSTATIC && UTILS.equals(f.owner), "external lookup input");
      declaration(u, f.name, f.desc, ACC_PRIVATE | ACC_STATIC | ACC_FINAL);
      if (f.desc.equals("[F")) {
        require(table == null || table.equals(f.name), "multiple angle tables");
        table = f.name;
      } else {
        require(f.desc.equals("F") || f.desc.equals("I"), "non-scalar lookup input");
      }
    }
    require(table != null && u.nestHostClass == null, "private angle table");

    // Only the fresh allocation and the cell write touch the array in <clinit>.
    // Leave unrelated static setup (notably the scratch vectors) unconstrained.
    var init = new Cursor(u, "<clinit>", "()V", ACC_STATIC);
    var put = only(fields(init.m, PUTSTATIC, UTILS, table, "[F"), "angle table assignment");
    var alloc = previousMeaningful(put);
    require(alloc instanceof IntInsnNode i && i.getOpcode() == NEWARRAY && i.operand == T_FLOAT
        && !hasExternalControlFlowEntry(init.m, alloc, put), "fresh angle table");
    var get = only(fields(init.m, GETSTATIC, UTILS, table, "[F"), "angle table fill");
    init.next = get.getNext();
    init.var(ILOAD, 1);
    init.load("I");
    init.op(IMUL);
    init.var(ILOAD, 0);
    init.op(IADD);
    init.var(FLOAD, 3);
    init.op(F2D);
    init.var(FLOAD, 2);
    init.op(F2D);
    init.call(INVOKESTATIC, "java/lang/Math", "atan2", "(DD)D");
    init.op(D2F);
    var store = init.op(FASTORE);
    require(!hasExternalControlFlowEntry(init.m, get, store), "angle table fill control flow");
    checkReferences(u, UTILS, table, init.m, lookup);
    if (u.nestMembers != null) for (String name : u.nestMembers) {
      ClassNode member = dependency(name);
      require(UTILS.equals(member.nestHostClass), "nest host of " + name);
      checkReferences(member, UTILS, table, null, null);
    }
  }

  // A field handle may also be nested in an invokedynamic or constant-dynamic bootstrap argument.
  private static void checkReferences(ClassNode c, String owner, String name, MethodNode first, MethodNode second) {
    for (MethodNode m : c.methods) {
      for (var n : m.instructions) {
        if (m != first && m != second && n instanceof FieldInsnNode f && f.owner.equals(owner)
            && f.name.equals(name) && f.desc.equals("[F"))
          throw mismatch("unexpected " + name + " access in " + c.name + "." + m.name);
        if (n instanceof LdcInsnNode ldc) checkHandle(ldc.cst, owner, name);
        if (n instanceof InvokeDynamicInsnNode call) {
          checkHandle(call.bsm, owner, name);
          for (Object arg : call.bsmArgs) checkHandle(arg, owner, name);
        }
      }
    }
  }

  private static void checkHandle(Object value, String owner, String name) {
    if (value instanceof Handle h && h.getOwner().equals(owner))
      require(!h.getName().equals(name) || !h.getDesc().equals("[F"), "field handle " + name);
    if (value instanceof ConstantDynamic c) {
      checkHandle(c.getBootstrapMethod(), owner, name);
      for (int i = 0; i < c.getBootstrapMethodArgumentCount(); i++)
        checkHandle(c.getBootstrapMethodArgument(i), owner, name);
    }
  }

  private static void require(boolean ok, String detail) {
    if (!ok) throw mismatch("orbit projection: " + detail);
  }

  private static final class Cursor {
    final MethodNode m;
    AbstractInsnNode next;

    Cursor(ClassNode c, String name, String desc, int access) {
      m = requireMethod(c, name, desc);
      require(m.access == access && m.tryCatchBlocks.isEmpty(), name + " flags/handlers");
      next = m.instructions.getFirst();
    }

    void skip() {
      while (next != null && next.getOpcode() < 0) next = next.getNext();
    }

    AbstractInsnNode op(int opcode) {
      skip();
      var n = next;
      require(n != null && n.getOpcode() == opcode, m.name + " expected opcode " + opcode);
      next = n.getNext();
      return n;
    }

    void ops(int... codes) {
      for (int code : codes) op(code);
    }

    String helper(String desc) {
      var i = (MethodInsnNode) op(INVOKESTATIC);
      require(!i.itf && i.owner.equals(UTILS) && i.desc.equals(desc), "Utils call " + desc);
      return i.name;
    }

    String load(String desc) {
      var i = (FieldInsnNode) op(GETSTATIC);
      require(i.owner.equals(UTILS) && i.desc.equals(desc), "Utils field " + desc);
      return i.name;
    }

    void end() {
      skip();
      require(next == null, m.name + " trailing code");
    }

    void var(int op, int slot) {
      requireVar(op(op), op, slot, m.name);
    }

    void type(int op, String type) {
      require(((TypeInsnNode) op(op)).desc.equals(type), type);
    }

    void field(int op, String owner, String name, String desc) {
      requireField(op(op), op, owner, name, desc, m.name);
    }

    void call(int op, String owner, String name, String desc) {
      var f = (MethodInsnNode) op(op);
      requireCall(f, op, owner, name, desc, m.name);
      require(f.itf == (op == INVOKEINTERFACE), "interface flag " + name);
    }

    void fresh(int slot) {
      type(NEW, V);
      op(DUP);
      call(INVOKESPECIAL, V, "<init>", "()V");
      var(ASTORE, slot);
    }

    void location(String field) {
      var(ALOAD, 0);
      field(GETFIELD, TARGET, field, "L" + TOKEN + ";");
      call(INVOKEINTERFACE, TOKEN, "getLocation", "()" + D);
    }
  }
}
