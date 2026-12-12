package com.starsector.prepatcher.agent;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.JumpPointAPI.JumpDestination;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.NavigationModulePlugin;
import com.fs.starfarer.api.impl.campaign.terrain.StarCoronaTerrainPlugin;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.StarSystem;
import com.fs.starfarer.campaign.ai.CampaignFleetAI.JumpPlan;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.CargoData;
import com.fs.starfarer.campaign.rules.Memory;
import com.starsector.prepatcher.agent.campaign.TacticalJumpCandidates;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.PrepatcherTransformer.JUMP_POINT;
import static com.starsector.prepatcher.agent.campaign.TacticalJumpCandidates.TARGET;
import static org.objectweb.asm.Opcodes.*;

/** Exercise the entire original and edited methods. */
public final class TacticalJumpCandidatesTest extends ClassLoader {
  private TacticalJumpCandidatesTest() {
    super(TacticalJumpCandidatesTest.class.getClassLoader());
  }

  private static final String ID = "tacticalJumpCandidates";
  private static byte[] apply(byte[] input, String expected) {
    var status = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;
    System.clearProperty(status);
    var envelope = new StructuralPatchEnvelope(null);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, null));
    envelope.apply(state, ID, true, new TacticalJumpCandidates());
    check(envelope.validateFinalComposition(state), "composition");
    envelope.finalizeAppliedPatches(state);
    check(expected.equals(System.getProperty(status)) && state.changed == expected.equals("APPLIED")
        && (state.changed || state.bytes == input), expected);
    return state.bytes;
  }

  private static byte[] transform(byte[] input) throws Exception {
    byte[] output = apply(input, "APPLIED");
    apply(output, "ALREADY_APPLIED");
    checkLoopDamage(input, false);
    checkLoopDamage(output, true);
    for (int i = 0; i < 9; i++) {
      var damaged = readClass(i < 2 ? input : output);
      var m = damaged.methods.stream().filter(x -> x.name.equals("computeJumpPlanTo")).findFirst().orElseThrow();
      var code = meaningfulInstructions(m);
      var key = code.stream().filter(x -> isStringLdc(x, "$unstable")).findFirst().orElseThrow();
      var reject = (JumpInsnNode) nextMeaningful(nextMeaningful(key));
      var exact = code.stream().filter(x -> x.getOpcode() == IF_ACMPEQ).map(x -> (JumpInsnNode) x)
          .reduce((a, b) -> b).orElseThrow();
      switch (i) {
        case 0 -> ((LdcInsnNode) key).cst = "$other";
        case 1 -> reject.label = exact.label;
        case 2 -> reject.setOpcode(IFEQ);
        case 3 -> ((VarInsnNode) nextMeaningful(exact.label)).var--;
        case 4 -> exact.label = reject.label;
        case 5 -> ((JumpInsnNode) previousMeaningful(exact.label)).setOpcode(IF_ACMPEQ);
        case 6 -> damaged.fields.removeIf(f -> f.name.endsWith(ID));
        case 7 -> ((JumpInsnNode) nextMeaningful(nextMeaningful(exact.label))).label = reject.label;
        case 8 -> code.stream().filter(x -> x.getOpcode() == IFGE).map(x -> (JumpInsnNode) x)
            .findFirst().orElseThrow().label = reject.label;
      }
      apply(writeClass(damaged), "SKIPPED_STRUCTURAL");
    }
    return output;
  }

  private static void checkLoopDamage(byte[] bytes, boolean patched) throws Exception {
    for (int i = 0; i < 6; i++) {
      var node = readClass(bytes);
      var m = node.methods.stream().filter(x -> x.name.equals("computeJumpPlanTo")).findFirst().orElseThrow();
      var distance = calls(m, INVOKESTATIC, "com/fs/starfarer/prototype/Utils", "return", null).get(0);
      if (i == 0) {
        // A legal full frame with the point on the stack would lose the new local if left untouched.
        var call = calls(m, INVOKEVIRTUAL, JUMP_POINT, "getLocation", null).get(0);
        AbstractInsnNode n = call;
        while (!(n instanceof FrameNode f && f.type == F_FULL)) n = n.getPrevious();
        var locals = ((FrameNode) n).local;
        m.instructions.insertBefore(call, new FrameNode(F_FULL, locals.size(), locals.toArray(),
            1, new Object[]{JUMP_POINT}));
      } else if (i == 1) {
        distance.name = "o00000";
      } else if (i < 4) {
        var code = meaningfulInstructions(m);
        var stores = code.subList(code.indexOf(distance), code.size()).stream()
            .filter(x -> x.getOpcode() == ASTORE).map(x -> (VarInsnNode) x).toList();
        var store = stores.get(i - 2);
        store.var = ((VarInsnNode) previousMeaningful(store)).var;
      } else {
        var ctor = calls(m, INVOKESPECIAL, "com/fs/starfarer/campaign/ai/CampaignFleetAI$JumpPlan", "<init>", null)
            .get(0);
        var link = previousMeaningful(ctor);
        m.instructions.set(i == 4 ? previousMeaningful(link) : link, new InsnNode(ACONST_NULL));
      }
      byte[] damaged = writeClass(node);
      apply(damaged, "SKIPPED_STRUCTURAL");
      if (i == 0) new TacticalJumpCandidatesTest().run(damaged, patched);
    }
  }

  private static final class Space extends Hyperspace {
    List<Point> points;
    @Override @SuppressWarnings("rawtypes")
    public List<?> getEntities(Class type) { check(type == JumpPoint.class, "source"); return points; }
  }
  private static final class SystemLocation extends StarSystem {
    SystemLocation() { super("test"); }
    List<Point> points;
    CampaignTerrainAPI terrain;
    @Override @SuppressWarnings("rawtypes")
    public List<?> getEntities(Class type) { return points; }
    public List<CampaignTerrainAPI> getTerrainCopy() { return List.of(terrain); }
  }
  private static final class Fuel extends CargoData {
    Fuel() { super(false); }
    public float getFuel() { return 1f; }
  }
  private static final class Fleet extends CampaignFleet {
    Fuel fuel;
    public CargoData getCargo() { return fuel; }
  }
  private static final class Flags extends Memory {
    final List<String> reads = new ArrayList<>();
    String blocked;
    public boolean getBoolean(String key) { reads.add(key); return key.equals(blocked); }
  }
  private static final class Point extends JumpPoint {
    Point() { super("", ""); }
    boolean star;
    Flags flags;
    List<JumpDestination> links;
    int scans, distances;
    public boolean isStarAnchor() { return star; }
    public List<JumpDestination> getDestinations() { scans++; return links; }
    public Vector2f getLocation() { distances++; return super.getLocation(); }
  }
  private static final class Corona extends StarCoronaTerrainPlugin {
    int probes;
    public boolean containsPoint(Vector2f point, float radius) {
      check(point.x == 900 && radius == 100, "corona arguments");
      probes++;
      return true;
    }
    public SectorEntityToken getRelatedEntity() { return null; }
  }

  private static Point point(float x, LocationAPI target) throws Exception {
    Point p = allocate(Point.class);
    p.setMemory(p.flags = new Flags());
    set(BaseCampaignEntity.class, p, "loc", new Vector2f(x, 0));
    var token = allocate(JumpPoint.class);
    token.setContainingLocation(target);
    p.links = new ArrayList<>(List.of(new JumpDestination(token, ""), new JumpDestination(token, "")));
    return p;
  }

  private void run(byte[] bytes, boolean lazy) throws Exception {
    var engine = allocate(CampaignEngine.class);
    var space = allocate(Space.class);
    var system = allocate(SystemLocation.class);
    var target = allocate(StarSystem.class);
    set(CampaignEngine.class, null, "instance", engine);
    set(CampaignEngine.class, engine, "hyperspace", space);
    var fleet = allocate(Fleet.class);
    fleet.fuel = allocate(Fuel.class);
    fleet.setContainingLocation(space);
    set(BaseCampaignEntity.class, fleet, "loc", new Vector2f());
    int[] avoids = {0};
    var nav = mock(NavigationModulePlugin.class, (p, m, a) -> {
      check(m.getName().equals("doNotAvoid") && a[0] == null && a[1].equals(.2f), "navigation");
      avoids[0]++;
      return null;
    });
    var ai = mock(ModularFleetAIAPI.class, (p, m, a) -> nav);
    bytes = IllegalObfuscatedMemberNameRepair.repair(TARGET, bytes);
    var type = defineClass(null, bytes, 0, bytes.length);
    var module = type.getConstructor(CampaignFleet.class, ModularFleetAIAPI.class).newInstance(fleet, ai);
    var compute = type.getMethod("computeJumpPlanTo", LocationAPI.class);
    var star = point(1, target);
    star.star = true;
    var miss = point(2, system);
    var unstable = point(3, target);
    unstable.flags.blocked = "$unstable";
    var wormhole = point(4, target);
    wormhole.flags.blocked = "$wormhole";
    var nan = point(Float.NaN, target);
    var first = point(900, target);
    first.links.add(0, new JumpDestination(null, ""));
    var tie = point(900, target);
    var untouched = point(2, system);
    untouched.setMemory(null);
    var memory = BaseCampaignEntity.class.getDeclaredField("memory");
    memory.setAccessible(true);
    var custom = point(2, system);
    custom.setMemory(new Memory());
    int[] conversions = {0};
    custom.getMemoryWithoutUpdate().set("$unstable", new Object() {
      public String toString() { conversions[0]++; return "false"; }
    });
    space.points = List.of(star, miss, untouched, custom, unstable, wormhole, nan, first, tie);
    check(compute.invoke(module, space) == null, "same location");
    var plan = (JumpPlan) compute.invoke(module, target);
    check(plan.point == first && plan.dest == first.links.get(1), "first point and destination");
    check(star.scans == 0 && star.flags.reads.isEmpty(), "anchor");
    check(miss.flags.reads.size() == (lazy ? 0 : 2), "irrelevant flags");
    check((memory.get(untouched) == null) == lazy, "lazy memory creation");
    check(conversions[0] == (lazy ? 0 : 1), "irrelevant flag conversion");
    check(unstable.flags.reads.equals(List.of("$unstable")) && unstable.scans == (lazy ? 1 : 0), "unstable");
    check(unstable.distances == 0 && wormhole.distances == 0, "rejected before distance");
    for (var point : List.of(wormhole, nan, first, tie))
      check(point.flags.reads.equals(List.of("$unstable", "$wormhole")), "flag order and count");
    check(nan.distances == 2 && tie.distances == 2, "inner continue");
    miss.links.set(1, first.links.get(1));
    check(((JumpPlan) compute.invoke(module, target)).point == miss, "same-call direct edit");
    space.points = List.of(point(1, system));
    check(compute.invoke(module, target) == null, "miss");
    fleet.setContainingLocation(system);
    var corona = allocate(Corona.class);
    system.terrain = mock(CampaignTerrainAPI.class, (p, m, a) -> corona);
    var exit = point(900, space);
    system.points = List.of(exit, first);
    for (var requested : new LocationAPI[]{target, null, space}) {
      var route = (JumpPlan) compute.invoke(module, requested);
      check(route.point == exit && route.dest == exit.links.get(0), "hyperspace order");
    }
    check(corona.probes == 3 && avoids[0] == 3 && fleet.getMemoryWithoutUpdate().getBoolean("$ai_useEBForTravel"),
        "corona effects");
  }

  public static void main(String[] args) throws Exception {
    Global.setSettings(mock(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getBoolean" -> false;
      case "getColor" -> java.awt.Color.WHITE;
      case "getInt" -> 1;
      case "getFloat" -> 1f;
      default -> throw new AssertionError(m);
    }));
    try (var in = ClassLoader.getSystemResourceAsStream(TARGET + ".class")) {
      var raw = in.readAllBytes();
      var patched = transform(raw);
      new TacticalJumpCandidatesTest().run(raw, false);
      new TacticalJumpCandidatesTest().run(patched, true);
    }
    System.out.println("OK tactical jumps, flag order, live edits, ties, NaN, corona, repeat and damage");
  }

  private static <T> T allocate(Class<T> type) throws Exception {
    var f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
    f.setAccessible(true);
    return type.cast(f.getType().getMethod("allocateInstance", Class.class).invoke(f.get(null), type));
  }
  private static void set(Class<?> type, Object owner, String name, Object value) throws Exception {
    var f = type.getDeclaredField(name);
    f.setAccessible(true);
    f.set(owner, value);
  }
  private static <T> T mock(Class<T> type, InvocationHandler h) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, h));
  }
  private static void check(boolean ok, String label) {
    if (!ok) throw new AssertionError(label);
  }
}
