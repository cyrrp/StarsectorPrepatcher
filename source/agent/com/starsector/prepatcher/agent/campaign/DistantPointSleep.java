package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.PrepatcherLog;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.io.IOException;
import java.util.*;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Bypass lighting, entity dispatch and the indicator together. Both paths use the original motion code. */
public final class DistantPointSleep implements StructuredPatch<DistantPointSleep.Plan> {
  private static final String SITE = "BaseLocation.advance visual sleep";
  private static final String CAM = "com/fs/starfarer/campaign/", API = "com/fs/starfarer/api/campaign/";
  private static final String LOCATION = CAM + "BaseLocation", ENTITY = CAM + "CampaignEntity";
  private static final String INPUT = "com/fs/starfarer/util/oOOO/new", VECTOR = "org/lwjgl/util/vector/Vector2f";
  private static final String MEMORY = API + "rules/MemoryAPI", TOKEN = API + "SectorEntityToken";
  private static final String COLOR = "java/awt/Color", STAR = CAM + "StarSystem", PLANET = API + "PlanetAPI";
  private static final String HELPER = "com/fs/starfarer/api/StarsectorPrepatcherPointSleep";
  // The entity loop uses slots 0..13. Its exit drops both flags before later loops reuse the slots.
  private static final int MODE = 14, SLEEP = 15;
  private final ClassLoader resources;

  private final boolean points, asteroids;

  public DistantPointSleep(ClassLoader loader) {
    this(loader, true, false);
  }

  public DistantPointSleep(ClassLoader loader, boolean points, boolean asteroids) {
    this.points = points;
    this.asteroids = asteroids;
    resources = loader != null ? loader : ClassLoader.getSystemClassLoader();
  }

  private static void check(boolean ok, String detail) {
    if (!ok) throw mismatch(SITE + ": " + detail);
  }

  // Inspect native declarations without resolving any target through the transforming loader.
  private ClassNode resource(String owner) {
    try (var stream = resources.getResourceAsStream(owner + ".class")) {
      check(stream != null, owner);
      var node = new ClassNode();
      new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
      check(owner.equals(node.name) && (node.access & (ACC_PUBLIC | ACC_INTERFACE)) == ACC_PUBLIC, owner);
      return node;
    } catch (IOException e) {
      throw mismatch(SITE + ": unreadable " + owner);
    }
  }

  private static void field(ClassNode node, String name, String desc) {
    var f = uniqueField(node, name);
    check(f != null && f.desc.equals(desc) && (f.access & ACC_STATIC) == 0, node.name + "." + name);
  }

  private static void getter(ClassNode node, String name, String result) {
    check((requireMethod(node, name, "()" + result).access & (ACC_PUBLIC | ACC_STATIC)) == ACC_PUBLIC, name);
  }

  private String dependencies(ClassNode location) {
    var base = resource(CAM + "BaseCampaignEntity");
    var jump = resource(CAM + "JumpPoint");
    var well = resource(CAM + "NascentGravityWell");
    var fleet = resource(CAM + "fleet/CampaignFleet");
    var contacts = resource(CAM + "SensorContactIndicatorManager");
    var memory = resource(CAM + "rules/Memory");
    var fade = resource("com/fs/graphics/util/Fader");
    var engine = resource(CAM + "CampaignEngine");
    var view = resource("com/fs/starfarer/combat/CombatViewport");
    check(LOCATION.equals(resource(CAM + "Hyperspace").superName) && base.interfaces.contains(ENTITY), "hierarchy");
    for (var type : List.of(jump, well, fleet)) check(base.name.equals(type.superName), type.name);
    field(base, "market", "L" + API + "econ/MarketAPI;");
    field(base, "floatingText", "Ljava/util/List;");
    field(memory, "restored", "Z");
    field(memory, "expire", "Ljava/util/List;");
    field(memory, "require", "Ljava/util/LinkedHashMap;");
    field(jump, "fader", "L" + fade.name + ";");
    field(jump, "sinceOpened", "F");
    field(contacts, "sensorInds", "Ljava/util/List;");
    field(contacts, "prevLevel", "L" + TOKEN + "$VisibilityLevel;");
    getter(location, "isHyperspaceMode", "Z");
    for (var name : List.of("isDiscoverable", "hasSensorProfile", "hasSensorStrength")) getter(base, name, "Z");
    getter(base, "getScripts", "Ljava/util/List;");
    getter(base, "getMemoryWithoutUpdate", "L" + MEMORY + ";");
    getter(base, "getSensorFader", "L" + fade.name + ";");
    getter(base, "getSensorContactFader", "L" + fade.name + ";");
    getter(base, "getContactIndicator", "L" + contacts.name + ";");
    getter(base, "getContainingLocation", "L" + LOCATION + ";");
    getter(base, "getLocation", "L" + VECTOR + ";");
    for (var type : List.of(base, jump, well)) getter(type, "getRadius", "F");
    for (var name : List.of("isIdle", "isFadedOut", "isFadedIn")) getter(fade, name, "Z");
    for (var method : List.of(requireMethod(engine, "hasInstance", "()Z"),
        requireMethod(engine, "getInstance", "()L" + engine.name + ";")))
      check(method.access == (ACC_PUBLIC | ACC_STATIC), method.name);
    getter(engine, "isPaused", "Z");
    getter(engine, "getCurrentLocation", "L" + LOCATION + ";");
    getter(engine, "getPlayerFleet", "L" + fleet.name + ";");
    getter(engine, "getViewport", "L" + view.name + ";");
    check(requireMethod(view, "isNearViewport", "(L" + VECTOR + ";F)Z").access == ACC_PUBLIC, "viewport");
    if (!asteroids) return "sleep";
    try {
      var rock = resource(CAM + "CampaignAsteroid");
      check(base.name.equals(rock.superName), "asteroid hierarchy");
      getter(rock, "getRotation", "F");
      getter(base, "getFacing", "F");
      getter(base, "getOrbit", "L" + API + "OrbitAPI;");
      check(requireMethod(base, "setFacing", "(F)V").access == ACC_PUBLIC, "setFacing");
      return points ? "sleepPointOrAsteroid" : "sleepAsteroid";
    } catch (StructuralMismatchException unavailable) {
      if (!points) throw unavailable;
      PrepatcherLog.warn("remoteAsteroidSleep omitted: " + unavailable.getMessage());
      return "sleep";
    }
  }

  record Plan(InsnList code, Map<AbstractInsnNode, InsnList> inserts, Map<FrameNode, FrameNode> frames,
      String dispatch) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    check(LOCATION.equals(node.name), "owner");
    var m = requireMethod(node, "advance", "(FL" + INPUT + ";)V");
    check(m.access == ACC_PUBLIC && m.maxLocals > SLEEP, "signature or locals");
    String dispatch = dependencies(node);
    var hooks = calls(m, -1, HELPER, null, null);
    check(hooks.isEmpty() || hooks.size() == 2, "partial guard");
    var cast = onlyInsn(Arrays.stream(m.instructions.toArray()).filter(i ->
        i instanceof TypeInsnNode t && t.getOpcode() == CHECKCAST && ENTITY.equals(t.desc)).toList(), SITE);
    // Start at the jump to the loop test, downstream of either snapshot implementation.
    var entry = cast.getPrevious();
    while (entry != null && !(entry instanceof FrameNode)) entry = entry.getPrevious();
    var start = previousMeaningful(entry);
    if (!hooks.isEmpty()) start = previousMeaningful(hooks.get(0));
    var scan = new Scan(m.instructions, start, !hooks.isEmpty(), dispatch);
    var test = scan.entry(cast);
    scan.lighting();
    scan.motion(test);
    scan.toBoundary(IFNE);
    var back = requireJump(scan.next, IFNE, SITE);
    check(nextMeaningful(back.label) == nextMeaningful(entry), "loop back edge");
    check(!hasExternalControlFlowEntry(m, start, back), "external entry");
    return hooks.isEmpty() ? Match.plan(scan.plan) : Match.alreadyApplied(SITE);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.inserts.forEach(plan.code::insertBefore);
    plan.frames.forEach(plan.code::set);
    var report = new PatchReport();
    report.add(SITE + " " + plan.dispatch, 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    check(match(node).alreadyApplied, "missing guard");
  }

  // Emit each insertion or consume the exact same sequence on a repeat pass.
  private static final class Scan {
    final Plan plan;
    final boolean patched;
    AbstractInsnNode next;
    InsnList insert;

    Scan(InsnList code, AbstractInsnNode start, boolean patched, String dispatch) {
      plan = new Plan(code, new LinkedHashMap<>(), new LinkedHashMap<>(), dispatch);
      this.patched = patched;
      next = start;
    }

    LabelNode entry(AbstractInsnNode cast) {
      edit();
      var(ALOAD, 0); call(INVOKESTATIC, HELPER, "begin", "(L" + LOCATION + ";)Z"); var(ISTORE, MODE);
      insert = null;
      var test = jump(GOTO);
      frame(F_FULL, TOP, false);
      toBoundary(CHECKCAST);
      check(next == cast, "entity cast");
      type(CHECKCAST, ENTITY); var(ASTORE, 5);
      entity("isExpired", "Z");
      var live = jump(IFEQ);
      var(ALOAD, 0); var(ALOAD, 5); call(INVOKEVIRTUAL, LOCATION, "removeObject", "(Ljava/lang/Object;)V");
      jump(GOTO, test);
      at(live); frame(F_FULL, ENTITY, false);
      containingLocation();
      lightColor(); var(ASTORE, 7);
      containingLocation();
      return test;
    }

    // Cross the snapshot fetch and test without binding their receivers or method names.
    void toBoundary(int opcode) {
      while (next != null && next.getOpcode() != opcode) {
        check(next instanceof VarInsnNode v && v.getOpcode() == ALOAD && v.var < MODE
            || next instanceof MethodInsnNode, "loop boundary");
        take(next.getOpcode());
      }
    }

    void containingLocation() {
      var(ALOAD, 5); var(ALOAD, 0);
      call(INVOKEINTERFACE, ENTITY, "setContainingLocation", "(L" + API + "LocationAPI;)V");
    }

    void lightColor() {
      var(ALOAD, 0); requireField(take(GETFIELD), GETFIELD, LOCATION, "lightColor", "L" + COLOR + ";", SITE);
    }

    void lighting() {
      edit();
      var(ILOAD, MODE); var(ALOAD, 0); var(ALOAD, 5); var(FLOAD, 1);
      call(INVOKESTATIC, HELPER, plan.dispatch, "(ZL" + LOCATION + ";L" + ENTITY + ";F)Z");
      op(DUP); var(ISTORE, SLEEP);
      var orbit = jump(IFNE);
      insert = null;

      entity("getMemoryWithoutUpdate", "L" + MEMORY + ";"); var(ASTORE, 8);
      override("$lightSourceOverride", TOKEN, 9);
      override("$lightColorOverride", COLOR, 10);
      var(ALOAD, 9); var normal = jump(IFNULL);
      var(ALOAD, 10); jump(IFNULL, normal);
      var(ALOAD, 5); var(ALOAD, 9); var(ALOAD, 10); light();
      var dispatch = jump(GOTO);
      at(normal); frame(F_FULL, ENTITY, true, COLOR, MEMORY, TOKEN, COLOR);
      var(ALOAD, 0); type(INSTANCEOF, STAR);
      var defaultLight = jump(IFEQ);

      // Active entities still use the original StarSystem lighting calculation.
      starFrame(F_APPEND, STAR, TOKEN, PLANET);
      starFrame(F_CHOP, STAR, TOKEN);
      starFrame(F_SAME, STAR, TOKEN);
      var(ALOAD, 5); var(ALOAD, 12); var(ALOAD, 7); light();
      jump(GOTO, dispatch);
      at(defaultLight); frame(F_CHOP, ENTITY, true, COLOR, MEMORY, TOKEN, COLOR);
      var(ALOAD, 5); op(ACONST_NULL); lightColor(); light();
      at(dispatch); frame(F_SAME, ENTITY, true, COLOR, MEMORY, TOKEN, COLOR);
      var(ALOAD, 5); var(FLOAD, 1); call(INVOKEINTERFACE, ENTITY, "advance", "(F)V");

      edit();
      if (insert != null) insert.add(orbit);
      else at(orbit);
      frame(F_FULL, ENTITY, true, COLOR);
      insert = null;
    }

    void override(String key, String owner, int slot) {
      var(ALOAD, 8); requireString(take(LDC), key, SITE);
      call(INVOKEINTERFACE, MEMORY, "get", "(Ljava/lang/String;)Ljava/lang/Object;");
      type(CHECKCAST, owner); var(ASTORE, slot);
    }

    void light() {
      call(INVOKEINTERFACE, ENTITY, "setLightSource", "(L" + TOKEN + ";L" + COLOR + ";)V");
    }

    void starFrame(int kind, String... extra) {
      while (next != null && !(next instanceof FrameNode)) {
        check(!(next instanceof VarInsnNode v) || v.var < MODE && (v.getOpcode() == ALOAD
            || v.getOpcode() == ASTORE && v.var >= 7), "star local");
        check(!(next instanceof IincInsnNode), "star increment");
        take(next.getOpcode());
      }
      var locals = new ArrayList<Object>(List.of(COLOR, MEMORY, TOKEN, COLOR));
      locals.addAll(List.of(extra));
      frame(kind, ENTITY, true, locals.toArray());
    }

    void motion(LabelNode test) {
      entity("getOrbit", "L" + API + "OrbitAPI;");
      var velocity = jump(IFNULL);
      entity("getOrbit", "L" + API + "OrbitAPI;"); var(FLOAD, 1);
      call(INVOKEINTERFACE, API + "OrbitAPI", "advance", "(F)V");
      at(velocity); frame(F_SAME, ENTITY, true, COLOR);
      entity("getVelocity", "L" + VECTOR + ";"); var(ASTORE, 11);
      entity("getLocation", "L" + VECTOR + ";"); var(ASTORE, 12);
      for (String axis : List.of("x", "y")) {
        var(ALOAD, 12); op(DUP); coordinate(GETFIELD, axis);
        var(ALOAD, 11); coordinate(GETFIELD, axis);
        var(FLOAD, 1); op(FMUL); op(FADD); coordinate(PUTFIELD, axis);
      }
      edit();
      var(ILOAD, SLEEP);
      jump(IFNE, test);
      insert = null;

      var(ALOAD, 5);
      var getter = asMethod(take(INVOKEINTERFACE), SITE);
      check(getter.itf && getter.desc.startsWith("()L" + CAM + "util/") && getter.desc.endsWith(";"), "indicator");
      requireCall(getter, INVOKEINTERFACE, ENTITY, "getIndicator", getter.desc, SITE);
      jump(IFNULL, test);
      entity("getIndicator", getter.desc.substring(2)); var(FLOAD, 1);
      call(INVOKEVIRTUAL, Type.getReturnType(getter.desc).getInternalName(), "\u00d500000", "(F)V");
      at(test); frame(F_FULL, TOP, false);
    }

    void coordinate(int opcode, String axis) {
      requireField(take(opcode), opcode, VECTOR, axis, "F", SITE);
    }

    void entity(String name, String result) {
      var(ALOAD, 5); call(INVOKEINTERFACE, ENTITY, name, "()" + result);
    }

    void frame(int kind, Object current, boolean decision, Object... extra) {
      var locals = new ArrayList<>(List.of(LOCATION, FLOAT, INPUT, FLOAT, "java/util/List", current, "java/util/Iterator"));
      locals.addAll(List.of(extra));
      var actual = insert == null ? (FrameNode) take(-1) : null;
      if (actual != null && !patched) {
        check(actual.type == kind && (actual.stack == null || actual.stack.isEmpty()) && switch (kind) {
          case F_FULL -> locals.equals(actual.local);
          case F_APPEND -> List.of(STAR, TOKEN, PLANET).equals(actual.local);
          case F_CHOP -> actual.local.size() == (extra.length == 4 ? 2 : 1);
          default -> actual.local == null;
        }, "original stack map");
      }
      while (locals.size() < MODE) locals.add(TOP);
      locals.add(INTEGER);
      if (decision) locals.add(INTEGER);
      if (patched) {
        check(actual.type == F_FULL && locals.equals(actual.local) && actual.stack.isEmpty(), "guard stack map");
        return;
      }
      var full = new FrameNode(F_FULL, locals.size(), locals.toArray(), 0, null);
      if (insert != null) insert.add(full);
      else plan.frames.put(actual, full);
    }

    void edit() {
      if (!patched) {
        insert = new InsnList();
        plan.inserts.put(next, insert);
      }
    }

    void at(LabelNode label) {
      check(next instanceof FrameNode && nextMeaningful(label) == nextMeaningful(next), "branch target");
    }

    void jump(int opcode, LabelNode target) {
      if (insert != null) insert.add(new JumpInsnNode(opcode, target));
      else check(jump(opcode) == target, "branch join");
    }

    LabelNode jump(int opcode) {
      if (insert == null) return requireJump(take(opcode), opcode, SITE).label;
      var label = new LabelNode();
      jump(opcode, label);
      return label;
    }

    void call(int opcode, String owner, String name, String desc) {
      if (insert != null) insert.add(new MethodInsnNode(opcode, owner, name, desc, false));
      else {
        var call = asMethod(take(opcode), SITE);
        requireCall(call, opcode, owner, name, desc, SITE);
        check(call.itf == (opcode == INVOKEINTERFACE), name);
      }
    }

    void type(int opcode, String owner) {
      check(((TypeInsnNode) take(opcode)).desc.equals(owner), owner);
    }

    void var(int opcode, int slot) {
      if (insert != null) insert.add(new VarInsnNode(opcode, slot));
      else requireVar(take(opcode), opcode, slot, SITE);
    }

    void op(int opcode) {
      if (insert != null) insert.add(new InsnNode(opcode));
      else take(opcode);
    }

    AbstractInsnNode take(int opcode) {
      var value = next;
      check(value != null && value.getOpcode() == opcode, "expected opcode " + opcode);
      next = value.getNext();
      while (next instanceof LabelNode || next instanceof LineNumberNode) next = next.getNext();
      return value;
    }
  }
}
