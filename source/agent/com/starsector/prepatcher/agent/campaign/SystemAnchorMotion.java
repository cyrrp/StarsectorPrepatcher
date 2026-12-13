package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.readClass;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.io.IOException;
import java.util.List;
import org.objectweb.asm.tree.*;

/** Enter after the snapshot iterator has yielded a token. Rejoin at its existing loop test. */
public final class SystemAnchorMotion implements StructuredPatch<SystemAnchorMotion.Plan> {
  private static final String SITE = "BaseLocation.advance system anchor motion";
  private static final String CAM = "com/fs/starfarer/campaign/", API = "com/fs/starfarer/api/campaign/";
  private static final String BASE = CAM + "BaseLocation", TOKEN = BASE + "$LocationToken";
  private static final String ANCHOR = CAM + "StarSystem$UpdateFromHyperspaceLocation", ORBIT = API + "OrbitAPI";
  private static final String INPUT = "com/fs/starfarer/util/oOOO/new", ITER = "java/util/Iterator";
  private static final String VECTOR = "org/lwjgl/util/vector/Vector2f", GET = "()L" + VECTOR + ";";
  private static final String HELPER = "com/fs/starfarer/api/StarsectorPrepatcherAnchorMotion";
  private static final String STEP = "(L" + TOKEN + ";F)Z";
  private final ClassLoader resources;

  public SystemAnchorMotion(ClassLoader loader) {
    resources = loader != null ? loader : ClassLoader.getSystemClassLoader();
  }

  record Plan(InsnList code, AbstractInsnNode entry, LabelNode test) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    check(BASE.equals(node.name), "owner");
    var method = requireMethod(node, "advance", "(FL" + INPUT + ";)V");
    check(method.access == ACC_PUBLIC, "advance access");
    var cast = onlyInsn(meaningfulInstructions(method).stream()
        .filter(i -> i instanceof TypeInsnNode t && t.getOpcode() == CHECKCAST && TOKEN.equals(t.desc)).toList(), SITE);
    var start = previousMeaningful(previousMeaningful(previousMeaningful(cast)));
    var c = new Cursor(start);
    var test = c.jump(GOTO);
    var head = c.frame(TOP);
    c.var(ALOAD, 7);
    c.call(INVOKEINTERFACE, ITER, "next", "()Ljava/lang/Object;");
    check(c.take(CHECKCAST) == cast, "token cast");
    c.var(ASTORE, 6);
    var entry = c.next;
    int hooks = countCalls(method, -1, HELPER, null, null);
    if (hooks != 0) {
      requireCount(SITE, hooks, 1);
      c.var(ALOAD, 6);
      c.var(FLOAD, 1);
      c.call(INVOKESTATIC, HELPER, "advance", STEP);
      check(c.jump(IFNE) == test, "helper exit");
    }
    c.get("getOrbit", "()L" + ORBIT + ";");
    var velocity = c.jump(IFNULL);
    c.get("getOrbit", "()L" + ORBIT + ";");
    c.var(FLOAD, 1);
    c.call(INVOKEINTERFACE, ORBIT, "advance", "(F)V");
    check(c.frame(TOKEN) == nextMeaningful(velocity), "orbit join");
    c.get("getVelocity", GET);
    c.var(ASTORE, 8);
    c.get("getLocation", GET);
    c.var(ASTORE, 9);
    for (String axis : List.of("x", "y")) {
      c.var(ALOAD, 9);
      c.take(DUP);
      requireField(c.take(GETFIELD), GETFIELD, VECTOR, axis, "F", SITE);
      c.var(ALOAD, 8);
      requireField(c.take(GETFIELD), GETFIELD, VECTOR, axis, "F", SITE);
      c.var(FLOAD, 1);
      c.take(FMUL);
      c.take(FADD);
      requireField(c.take(PUTFIELD), PUTFIELD, VECTOR, axis, "F", SITE);
    }
    check(c.frame(TOP) == nextMeaningful(test), "loop test");
    c.var(ALOAD, 7);
    c.call(INVOKEINTERFACE, ITER, "hasNext", "()Z");
    var back = c.next;
    check(nextMeaningful(c.jump(IFNE)) == head && !hasExternalControlFlowEntry(method, start, back), "loop edges");
    // Exceptions from an orbit must reach the same handlers on either path, including scratch cleanup.
    for (var block : method.tryCatchBlocks) {
      int first = method.instructions.indexOf(entry), end = method.instructions.indexOf(test);
      for (var boundary : List.of(block.start, block.end)) {
        int index = method.instructions.indexOf(boundary);
        check(index <= first || index >= end, "split handler coverage");
      }
    }
    checkShortcuts();
    return hooks == 0 ? Match.plan(new Plan(method.instructions, entry, test)) : Match.alreadyApplied(SITE);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    var guard = new InsnList();
    guard.add(new VarInsnNode(ALOAD, 6));
    guard.add(new VarInsnNode(FLOAD, 1));
    guard.add(new MethodInsnNode(INVOKESTATIC, HELPER, "advance", STEP, false));
    guard.add(new JumpInsnNode(IFNE, plan.test));
    plan.code.insertBefore(plan.entry, guard);
    var report = new PatchReport();
    report.add(SITE, 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    check(match(node).alreadyApplied, "missing guard");
  }

  // The combined anchor update also collapses repeated reads of the exact token's orbit and location.
  private void checkShortcuts() {
    var token = resource(TOKEN);
    for (var getter : List.of("getOrbit", "getLocation")) {
      boolean orbit = getter.equals("getOrbit");
      String desc = orbit ? "L" + ORBIT + ";" : "L" + VECTOR + ";";
      var read = new Cursor(requireMethod(token, getter, "()" + desc));
      read.var(ALOAD, 0);
      requireField(read.take(GETFIELD), GETFIELD, TOKEN, orbit ? "orbit" : "loc", desc, SITE);
      read.take(ARETURN);
      check(read.next == null, getter);
    }
    var c = new Cursor(requireMethod(token, "getVelocity", GET));
    check(((TypeInsnNode) c.take(NEW)).desc.equals(VECTOR), "zero vector");
    c.take(DUP);
    c.call(INVOKESPECIAL, VECTOR, "<init>", "()V");
    c.take(ARETURN);
    check(c.next == null, "velocity body");

    var anchor = resource(ANCHOR);
    c = new Cursor(requireMethod(anchor, "advance", "(F)V"));
    c.location(anchor, "anchorPointInHyperspace", API + "SectorEntityToken");
    c.location(anchor, "starSystem", API + "StarSystemAPI");
    c.call(INVOKEVIRTUAL, VECTOR, "set", "(Lorg/lwjgl/util/vector/ReadableVector2f;)L" + VECTOR + ";");
    c.take(POP);
    c.take(RETURN);
    check(c.next == null, "anchor body");
  }

  private ClassNode resource(String owner) {
    try (var in = resources.getResourceAsStream(owner + ".class")) {
      check(in != null, owner);
      var type = readClass(in.readAllBytes());
      check(owner.equals(type.name) && (type.access & ACC_PUBLIC) != 0, owner);
      return type;
    } catch (IOException e) {
      throw mismatch(SITE + ": unreadable " + owner);
    }
  }

  private static void check(boolean ok, String detail) {
    if (!ok) throw mismatch(SITE + ": " + detail);
  }

  private static final class Cursor {
    AbstractInsnNode next;

    Cursor(AbstractInsnNode first) { next = first; }

    Cursor(MethodNode m) {
      this(firstMeaningful(m));
      check(m.access == ACC_PUBLIC && m.tryCatchBlocks.isEmpty(), m.name);
    }

    AbstractInsnNode take(int opcode) {
      var value = next;
      check(value != null && value.getOpcode() == opcode, "expected opcode " + opcode);
      next = value.getNext();
      while (next instanceof LabelNode || next instanceof LineNumberNode) next = next.getNext();
      return value;
    }

    AbstractInsnNode frame(Object token) {
      var f = (FrameNode) take(-1);
      check(f.type == F_FULL && f.stack.isEmpty() && f.local.equals(List.of(
          BASE, FLOAT, INPUT, FLOAT, "java/util/List", "java/util/List", token, ITER)), "token frame");
      return next;
    }

    void var(int opcode, int slot) { requireVar(take(opcode), opcode, slot, SITE); }

    LabelNode jump(int opcode) { return requireJump(take(opcode), opcode, SITE).label; }

    void call(int opcode, String owner, String name, String desc) {
      var call = asMethod(take(opcode), SITE);
      requireCall(call, opcode, owner, name, desc, SITE);
      check(call.itf == (opcode == INVOKEINTERFACE), name);
    }

    void get(String name, String desc) {
      var(ALOAD, 6);
      call(INVOKEVIRTUAL, TOKEN, name, desc);
    }

    void location(ClassNode anchor, String name, String type) {
      var field = uniqueField(anchor, name);
      check(field != null && field.access == ACC_PRIVATE && field.desc.equals("L" + type + ";"), name);
      var(ALOAD, 0);
      requireField(take(GETFIELD), GETFIELD, ANCHOR, name, field.desc, SITE);
      call(INVOKEINTERFACE, type, "getLocation", GET);
    }
  }
}
