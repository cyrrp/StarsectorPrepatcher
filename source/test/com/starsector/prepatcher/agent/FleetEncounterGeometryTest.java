package com.starsector.prepatcher.agent;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.fleet.Battle;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.rules.Memory;
import com.starsector.prepatcher.agent.campaign.CampaignSnapshotReuse;
import com.starsector.prepatcher.agent.campaign.FleetEncounterGeometry;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Exercise the original and patched encounter loops with the native RC10 jars. */
public final class FleetEncounterGeometryTest {
  private static final String SELF = Type.getInternalName(FleetEncounterGeometryTest.class);
  private static final FleetEncounterGeometry PATCH = new FleetEncounterGeometry();
  private static final List<String> events = new ArrayList<>();
  private static int distances;
  private static CampaignEngine engine;

  private static <P> byte[] apply(StructuredPatch<P> patch, byte[] raw) {
    var node = readClass(raw);
    var plan = patch.match(node).plan;
    patch.mutate(plan);
    patch.verify(plan, node);
    byte[] result = writeClass(node);
    verifyClass(result);
    check(patch.match(readClass(result)).alreadyApplied, "repeat");
    return result;
  }

  private static MethodNode advance(ClassNode node) {
    return node.methods.stream().filter(m -> m.name.equals("advance")).findFirst().orElseThrow();
  }

  private static void damage(byte[] bytes, String name) {
    var node = readClass(bytes);
    var m = advance(node);
    var call = calls(m, -1, null, name, null).get(0);
    if (name.equals("getBattle")) ((JumpInsnNode) nextMeaningful(call)).setOpcode(IFNULL);
    else call.name += "Changed";
    try {
      PATCH.match(node);
      throw new AssertionError(name);
    } catch (StructuralMismatchException expected) {}
  }

  // Copy the actual nested loop, including all its branches and callbacks. Supply the repository
  // list as the argument. The traced run models distinct factions and a station in range.
  private static MethodHandle loop(byte[] bytes, boolean trace) throws Exception {
    var m = advance(readClass(bytes));
    var start = calls(m, -1, null, "getList", null).stream()
        .filter(call -> previousMeaningful(call) instanceof LdcInsnNode l
            && Type.getType(CampaignFleet.class).equals(l.cst)).findFirst().orElseThrow();
    var stop = calls(m, -1, null, "canBeEngaged", null).get(0);
    var end = calls(m, INVOKESTATIC, "com/fs/profiler/Profiler", null, "()V").stream()
        .filter(call -> m.instructions.indexOf(call) > m.instructions.indexOf(stop)).findFirst().orElseThrow();
    var w = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
    w.visit(V17, ACC_PUBLIC, SELF + "$Loop", null, "java/lang/Object", null);
    var out = w.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "(Ljava/util/List;)V", null, null);
    out.visitCode();
    out.visitInsn(ICONST_0);
    out.visitVarInsn(ISTORE, 6);
    out.visitVarInsn(ALOAD, 0);
    int factionReads = 0;
    for (var n = start.getNext(); n != end; n = n.getNext()) {
      if (n instanceof FrameNode || n instanceof LineNumberNode) continue;
      if (trace && n instanceof MethodInsnNode call) {
        if (call.name.equals("getFaction") && factionReads++ < 2) continue; // use fleet identity for faction identity
        if (call.name.equals("isStationInSupportRange")) call.owner = SELF;
        if (call.name.equals("isInFastAdvance")) {
          out.visitMethodInsn(INVOKESTATIC, SELF, "count", "()V", false);
        }
      }
      if (trace && n.getOpcode() == FCMPG && previousMeaningful(n) instanceof VarInsnNode v && v.var == 13) {
        out.visitInsn(DUP2);
        out.visitMethodInsn(INVOKESTATIC, SELF, "geometry", "(FF)V", false);
      }
      n.accept(out);
    }
    out.visitInsn(RETURN);
    out.visitMaxs(0, 0);
    out.visitEnd();
    w.visitEnd();
    verifyClass(w.toByteArray());
    var lookup = MethodHandles.lookup().defineHiddenClass(w.toByteArray(), true);
    return lookup.findStatic(lookup.lookupClass(), "run", MethodType.methodType(void.class, List.class));
  }

  public static void count() { distances++; }

  public static void geometry(float distance, float range) {
    events.add("geometry " + Float.floatToRawIntBits(distance) + "/" + Float.floatToRawIntBits(range));
  }

  public static boolean isStationInSupportRange(CampaignFleetAPI a, CampaignFleetAPI b) {
    events.add("support");
    return true;
  }

  private static <T> T allocate(Class<T> type) throws Exception {
    var f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
    f.setAccessible(true);
    return type.cast(f.getType().getMethod("allocateInstance", Class.class).invoke(f.get(null), type));
  }

  private static void set(Class<?> type, Object owner, String name, Object value) throws Exception {
    var field = type.getDeclaredField(name);
    field.setAccessible(true);
    field.set(owner, value);
  }

  // Resolve the three float settings through the game's own accessors on either platform.
  private static void sizes() throws Exception {
    var settings = com.fs.starfarer.settings.StarfarerSettings.class;
    var fields = readClass(IllegalObfuscatedMemberNameRepair.repair(Type.getInternalName(settings),
        settings.getResourceAsStream("StarfarerSettings.class").readAllBytes()));
    var fleets = readClass(IllegalObfuscatedMemberNameRepair.repair(Type.getInternalName(CampaignFleet.class),
        CampaignFleet.class.getResourceAsStream("CampaignFleet.class").readAllBytes()));
    var size = optionalMethod(fleets, "getSelectionSize", "()F");
    var getters = calls(size, INVOKESTATIC, fields.name, null, "()F");
    float[] values = {12.625f, 1.5f, 40f};
    for (int i = 0; i < values.length; i++) {
      var getter = optionalMethod(fields, getters.get(i).name, "()F");
      var code = meaningfulInstructions(getter);
      check(code.size() == 2 && code.get(0).getOpcode() == GETSTATIC && code.get(1).getOpcode() == FRETURN, "size");
      set(settings, null, ((FieldInsnNode) code.get(0)).name, values[i]);
    }
  }

  private static CampaignFleet fleet(float x, Memory memory) throws Exception {
    return fleet(x, memory, CampaignFleet.class);
  }

  private static CampaignFleet fleet(float x, Memory memory, Class<? extends CampaignFleet> type) throws Exception {
    var fleet = allocate(type);
    set(CampaignFleet.class, fleet, "fleetSizeNum", 2);
    set(BaseCampaignEntity.class, fleet, "loc", new Vector2f(x, 0));
    set(BaseCampaignEntity.class, fleet, "memory", memory);
    return fleet;
  }

  private static void check(boolean ok, String detail) {
    if (!ok) throw new AssertionError(detail);
  }

  private static final class RetargetingFleet extends CampaignFleet {
    public float getSelectionSize() {
      events.add("retarget");
      setInteractionTarget(engine.getPlayerFleet());
      return super.getSelectionSize();
    }
  }

  private static final class Support extends Battle {
    boolean join;
    Support() { super(null, null); }
    public CampaignFleetAPI getClosestInvolvedFleetTo(CampaignFleetAPI other) {
      events.add("closest");
      other.getLocation().x = 2000;
      other.setInteractionTarget(engine.getPlayerFleet());
      return engine.getPlayerFleet();
    }
    public boolean canJoin(CampaignFleetAPI other) {
      events.add("canJoin");
      return join;
    }
    public boolean join(CampaignFleetAPI other) {
      events.add("join");
      return true;
    }
  }

  private static Memory memory(int i) {
    return new Memory() {
      public boolean getBoolean(String key) {
        events.add(i + key);
        return false;
      }
    };
  }

  private enum Case { LEFT, RIGHT, JOIN, DECLINE, OVERRIDE }

  private static List<String> scenario(MethodHandle loop, float x, boolean fast, Case mode) throws Throwable {
    events.clear();
    var a = fleet(0, memory(0));
    var b = fleet(x, memory(1), mode == Case.OVERRIDE ? RetargetingFleet.class : CampaignFleet.class);
    var c = fleet(1, memory(2));
    var blocked = fleet(0, memory(3));
    set(CampaignFleet.class, blocked, "fadeAndExpire", Boolean.TRUE);
    set(CampaignEngine.class, engine, "playerFleet", a);
    engine.setInFastAdvance(fast);
    if (mode == Case.LEFT) a.setInteractionTarget(b);
    if (mode == Case.RIGHT) b.setInteractionTarget(a);
    if (mode == Case.JOIN || mode == Case.DECLINE) {
      var support = allocate(Support.class);
      support.join = mode == Case.JOIN;
      a.setBattle(support);
      b.setStationMode(true);
    }
    List<CampaignFleet> fleets = (mode == Case.LEFT || mode == Case.RIGHT) ? List.of(a, blocked, b, c) : List.of(a, b);
    loop.invokeExact(fleets);
    return List.copyOf(events);
  }

  private static long time(MethodHandle run, List<CampaignFleet> fleets) throws Throwable {
    long start = System.nanoTime();
    for (int i = 0; i < 250; i++) run.invokeExact(fleets);
    return (System.nanoTime() - start) / 250;
  }

  private static void measure(MethodHandle raw, MethodHandle patched) throws Throwable {
    List<CampaignFleet> fleets = new ArrayList<>();
    for (int i = 0; i < 160; i++) fleets.add(fleet(i * 500, new Memory()));
    long[][] times = new long[2][11];
    MethodHandle[] code = {raw, patched};
    for (int i = -6; i < 11; i++) {
      for (int j = 0; j < 2; j++) {
        int side = (i & 1) ^ j;
        long ns = time(code[side], fleets);
        if (i >= 0) times[side][i] = ns;
      }
    }
    for (var samples : times) Arrays.sort(samples);
    System.out.println("160 unrelated fleets, median ns/loop " + times[0][5] + " -> " + times[1][5]);
  }

  public static void main(String[] args) throws Throwable {
    var ns = GameNamespace.current();
    var raw = ns.toCanonical(FleetEncounterGeometryTest.class.getResourceAsStream(
        "/com/fs/starfarer/campaign/BaseLocation.class").readAllBytes());
    var patched = apply(PATCH, raw);
    damage(raw, "getSelectionSize");
    damage(raw, "getInteractionTarget");
    damage(patched, "getInteractionTarget");
    damage(raw, "canBeEngaged");
    damage(patched, "getClass");
    damage(patched, "getBattle");
    var composed = apply(PATCH, apply(new CampaignSnapshotReuse(), raw));
    VerifiedGameLoader.verify(PrepatcherTransformer.BASE_LOCATION, ns.toNative(composed));
    check(new CampaignSnapshotReuse().match(readClass(composed)).alreadyApplied, "snapshot");
    check(PATCH.match(readClass(apply(new CampaignSnapshotReuse(), patched))).alreadyApplied, "reverse order");
    raw = ns.toNative(raw);
    patched = ns.toNative(patched);
    sizes();
    engine = allocate(CampaignEngine.class);
    set(CampaignEngine.class, null, "instance", engine);
    Global.setSector(engine);
    var listener = CampaignEngine.class.getMethod("getListener").getReturnType();
    set(CampaignEngine.class, engine, "listener", Proxy.newProxyInstance(listener.getClassLoader(),
        new Class[]{listener}, (p, m, values) -> { events.add(m.getName()); return null; }));
    var before = loop(raw, true);
    var after = loop(patched, true);
    for (Case mode : Case.values()) {
      for (boolean fast : new boolean[]{true, false}) {
        float limit = 31.25f + (fast ? 1000f : 0f);
        for (float x : new float[]{0, Math.nextDown(limit), limit, Math.nextUp(limit), Float.NaN, Float.POSITIVE_INFINITY}) {
          distances = 0;
          var baseline = scenario(before, x, fast, mode);
          int original = distances;
          distances = 0;
          var actual = scenario(after, x, fast, mode);
          check(actual.equals(baseline), baseline + " != " + actual);
          check(original == ((mode == Case.LEFT || mode == Case.RIGHT) ? 3 : 1) && distances == 1, "geometry count");
          check(actual.contains("retarget") == (mode == Case.OVERRIDE), "virtual selection");
          check(actual.contains("join") == (mode == Case.JOIN), "station join");
          check(actual.contains("startEncounterInvolvingPlayerFleet") == (mode != Case.JOIN && x < limit), "listener " + actual);
        }
      }
    }
    System.out.println("Fleet encounter geometry parity passed");
    if (Arrays.asList(args).contains("measure")) measure(loop(raw, false), loop(patched, false));
  }
}
