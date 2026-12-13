package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.StarsectorPrepatcherPointSleep;
import com.fs.starfarer.api.campaign.OrbitAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignEntity;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.campaign.econ.PlanetConditionMarket;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.rules.Memory;
import com.fs.starfarer.combat.CombatViewport;
import com.starsector.prepatcher.agent.campaign.*;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import com.starsector.prepatcher.agent.presentation.FastForwardPresentationTransformer;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

public final class DistantPointSleepTest {
  private static final String TARGET = PrepatcherTransformer.BASE_LOCATION;
  private static final String ID = "distantPointSleep";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);
  private static final DistantPointSleep PATCH = new DistantPointSleep(null);
  private static final List<Float> updates = new ArrayList<>(), orbits = new ArrayList<>();

  private static final class CustomPoint extends JumpPoint {
    CustomPoint() { super(null, null); }
  }

  private static void check(boolean ok, String label) {
    if (!ok) throw new AssertionError(label);
  }

  private static byte[] apply(byte[] input, boolean snapshots, boolean geometry, boolean paused, boolean repeat) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, CONFIG));
    envelope.apply(state, "campaignSnapshotReuse", snapshots, new CampaignSnapshotReuse());
    envelope.apply(state, "distantPointUpdates", paused, new DistantPointUpdates());
    envelope.apply(state, "fleetEncounterGeometry", geometry, new FleetEncounterGeometry());
    envelope.apply(state, ID, true, PATCH);
    check(state.applied.size() == 1 + (snapshots ? 1 : 0) + (geometry ? 1 : 0) + (paused ? 1 : 0)
        && state.applied.stream().allMatch(p -> p.newlyApplied() != repeat)
        && !state.compositionFailed && envelope.validateFinalComposition(state), "composition");
    check(state.changed != repeat && (!repeat || state.bytes == input), "repeat changed bytes");
    return state.bytes;
  }

  private static MethodNode advance(ClassNode node) {
    return only(node.methods.stream().filter(m -> m.name.equals("advance")).toList(), ID);
  }

  private static MethodInsnNode call(MethodNode m, String name) {
    return calls(m, -1, null, name, null).get(0);
  }

  private static void reject(byte[] input, DistantPointSleep patch, Consumer<MethodNode> change) {
    var node = readClass(input);
    change.accept(advance(node));
    try {
      patch.match(node);
      throw new AssertionError("accepted damage");
    } catch (StructuralMismatchException expected) {}
  }

  public static void main(String[] args) throws Exception {
    var ns = GameNamespace.current();
    byte[] raw;
    try (var stream = ClassLoader.getSystemResourceAsStream(TARGET + ".class")) {
      raw = ns.toCanonical(stream.readAllBytes());
    }
    String resource = Type.getInternalName(Memory.class) + ".class";
    var broken = new ClassLoader(ClassLoader.getSystemClassLoader()) {
      @Override public InputStream getResourceAsStream(String name) {
        if (!resource.equals(name)) return super.getResourceAsStream(name);
        try (var in = super.getResourceAsStream(name)) {
          var node = readClass(in.readAllBytes());
          uniqueField(node, "restored").access |= ACC_STATIC;
          return new ByteArrayInputStream(writeClass(node));
        } catch (java.io.IOException e) { throw new AssertionError(e); }
      }
    };
    var noAsteroid = new ClassLoader(ClassLoader.getSystemClassLoader()) {
      @Override public InputStream getResourceAsStream(String name) {
        return name.equals("com/fs/starfarer/campaign/CampaignAsteroid.class")
            ? null : super.getResourceAsStream(name);
      }
    };
    reject(raw, new DistantPointSleep(noAsteroid, false, true), m -> {});
    var pointOnly = new DistantPointSleep(noAsteroid, true, true);
    var points = apply(raw, false, false, false, false);
    check(pointOnly.match(readClass(points)).alreadyApplied, "independent point sleep");
    var presentation = new FastForwardPresentationTransformer(CONFIG);
    var wrapped = presentation.transformBytesForTest(TARGET, raw);
    check(wrapped != null, "presentation fixture");
    for (int mask = 0; mask < 8; mask++) {
      boolean snapshots = (mask & 1) != 0, geometry = (mask & 2) != 0, paused = (mask & 4) != 0;
      var output = apply(paused ? wrapped : raw, snapshots, geometry, paused, false);
      var bytes = ns.toNative(output);
      VerifiedGameLoader.verify(TARGET, bytes);
      apply(ns.toCanonical(bytes), snapshots, geometry, paused, true);
      if (paused) check(presentation.transformBytesForTest(TARGET, output) == null, "presentation repeat");
      if (mask != 7) continue;
      for (var input : List.of(raw, output)) {
        reject(input, new DistantPointSleep(broken), m -> {});
        reject(input, PATCH, m -> call(m, "getMemoryWithoutUpdate").name = "foreign");
        reject(input, PATCH, m -> call(m, "getIndicator").name = "foreign");
        reject(input, PATCH, m -> ((VarInsnNode) previousMeaningful(only(
            calls(m, INVOKEINTERFACE, Type.getInternalName(CampaignEntity.class), "advance", "(F)V"), ID))).var = 3);
        reject(input, PATCH, m -> m.instructions.insert(call(m, "getOrbit"), new InsnNode(NOP)));
      }
      reject(output, PATCH, m -> ((JumpInsnNode) nextMeaningful(nextMeaningful(nextMeaningful(call(m, "sleep")))))
          .setOpcode(IFEQ));
      reject(output, PATCH, m -> ((JumpInsnNode) previousMeaningful(previousMeaningful(call(m, "getIndicator"))))
          .setOpcode(IFEQ));
      reject(output, PATCH, m -> {
        var target = ((JumpInsnNode) nextMeaningful(nextMeaningful(nextMeaningful(call(m, "sleep"))))).label;
        ((FrameNode) target.getNext()).local.clear();
      });
      behavior(loop(bytes));
    }
    System.out.println("OK distant point sleep, composition, rejection, guards, motion and wake");
  }

  // Execute the native entity loop. Record entity/indicator dispatch instead of starting the renderer.
  private static Method loop(byte[] bytes) throws Exception {
    var m = advance(readClass(bytes));
    var start = previousMeaningful(call(m, "iterator"));
    var stop = nextMeaningful(call(m, "hasNext"));
    String self = Type.getInternalName(DistantPointSleepTest.class);
    var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
    writer.visit(V17, ACC_PUBLIC, self + "$Loop", null, "java/lang/Object", null);
    var out = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "(L" + TARGET + ";FLjava/util/List;)V", null, null);
    out.visitCode();
    out.visitVarInsn(ALOAD, 2);
    out.visitVarInsn(ASTORE, 4);
    for (var i = start; i != stop.getNext(); i = i.getNext()) {
      if (i instanceof FrameNode || i instanceof LineNumberNode) continue;
      if (i instanceof FieldInsnNode f && f.name.equals("lightColor"))
        out.visitMethodInsn(INVOKEVIRTUAL, TARGET, "getLightColor", "()Ljava/awt/Color;", false);
      else if (i instanceof MethodInsnNode c && c.desc.equals("(F)V") && !c.owner.equals(Type.getInternalName(OrbitAPI.class)))
        out.visitMethodInsn(INVOKESTATIC, self, "recordUpdate", "(Ljava/lang/Object;F)V", false);
      else i.accept(out);
    }
    out.visitInsn(RETURN);
    out.visitMaxs(0, 0);
    out.visitEnd();
    writer.visitEnd();
    return MethodHandles.lookup().defineHiddenClass(writer.toByteArray(), true).lookupClass()
        .getMethod("run", BaseLocation.class, float.class, List.class);
  }

  public static void recordUpdate(Object receiver, float dt) {
    updates.add(dt);
  }

  private static <T> T allocate(Class<T> type) throws Exception {
    var f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
    f.setAccessible(true);
    return type.cast(f.getType().getMethod("allocateInstance", Class.class).invoke(f.get(null), type));
  }

  private static void set(Class<?> owner, Object instance, String name, Object value) throws Exception {
    var field = owner.getDeclaredField(name);
    field.setAccessible(true);
    field.set(instance, value);
  }

  private static void behavior(Method loop) throws Exception {
    var engine = allocate(CampaignEngine.class);
    var hyper = allocate(Hyperspace.class);
    var player = allocate(CampaignFleet.class);
    var base = BaseCampaignEntity.class;
    var view = allocate(CombatViewport.class);
    set(CampaignEngine.class, null, "instance", engine);
    set(CampaignEngine.class, engine, "currentLocation", hyper);
    set(CampaignEngine.class, engine, "playerFleet", player);
    set(CampaignEngine.class, engine, "viewport", view);
    set(CombatViewport.class, view, "llx", 9500f);
    set(CombatViewport.class, view, "lly", -500f);
    set(CombatViewport.class, view, "visibleWidth", 1000f);
    set(CombatViewport.class, view, "visibleHeight", 1000f);
    set(base, player, "loc", new Vector2f());
    player.setContainingLocation(hyper);
    check(!StarsectorPrepatcherPointSleep.begin(hyper), "mode");
    set(BaseLocation.class, hyper, "hyperspaceMode", true);
    check(StarsectorPrepatcherPointSleep.begin(hyper), "hyperspace");
    check(!sleep(hyper, allocate(CustomPoint.class)), "subclass");
    for (BaseCampaignEntity e : List.of(allocate(JumpPoint.class), allocate(NascentGravityWell.class))) {
      var pos = new Vector2f(6001f, 0);
      set(base, e, "loc", pos);
      set(base, e, "vel", new Vector2f(0, 4));
      set(base, e, "scripts", List.of());
      set(base, e, "indicator", allocate(base.getDeclaredField("indicator").getType()));
      var fade = new Fader(1f, 1f, 1f);
      if (e instanceof JumpPoint jump) {
        set(JumpPoint.class, jump, "fader", fade);
        set(JumpPoint.class, jump, "sinceOpened", Math.nextUp(5f));
        jump.setRadius(50);
      } else set(NascentGravityWell.class, e, "radius", 50f);
      e.setContainingLocation(hyper);
      e.getSensorFader().forceIn();
      e.getSensorContactFader().forceIn();
      var memory = e.getMemoryWithoutUpdate();
      set(Memory.class, memory, "restored", true);
      check(sleep(hyper, e), "idle");
      check(!StarsectorPrepatcherPointSleep.sleep(false, hyper, e, .125f), "disabled pass");
      set(CampaignEngine.class, engine, "paused", true);
      check(!sleep(hyper, e), "paused");
      set(CampaignEngine.class, engine, "paused", false);
      player.setContainingLocation(null);
      check(!sleep(hyper, e), "player elsewhere");
      player.setContainingLocation(hyper);
      for (float dt : new float[]{0f, -1f, Float.NaN, Float.POSITIVE_INFINITY})
        check(!StarsectorPrepatcherPointSleep.sleep(true, hyper, e, dt), "amount");
      for (float x : new float[]{6000f, Float.NaN, Float.MAX_VALUE}) {
        pos.x = x;
        check(!sleep(hyper, e), "distance");
      }
      pos.x = e instanceof JumpPoint ? 11637.5f : 10650f;
      check(!sleep(hyper, e), "viewport edge");
      pos.x = Math.nextUp(pos.x);
      check(sleep(hyper, e), "outside viewport");
      view.setEverythingNearViewport(true);
      check(!sleep(hyper, e), "camera");
      view.setEverythingNearViewport(false);
      if (e instanceof JumpPoint jump) {
        set(JumpPoint.class, jump, "sinceOpened", 5f);
        check(!sleep(hyper, e), "opening");
        fade.fadeOut();
        check(!sleep(hyper, e), "closing");
        fade.forceOut();
        check(sleep(hyper, e), "closed");
      }
      for (String name : List.of("discoverable", "sensorStrength", "sensorProfile", "floatingText")) {
        set(base, e, name, switch (name) {
          case "discoverable" -> Boolean.TRUE;
          case "floatingText" -> List.of();
          default -> 0f;
        });
        check(!sleep(hyper, e), name);
        set(base, e, name, null);
      }
      var manager = e.getContactIndicator();
      set(manager.getClass(), manager, "sensorInds", List.of());
      check(!sleep(hyper, e), "contact indicators");
      set(manager.getClass(), manager, "sensorInds", null);
      set(manager.getClass(), manager, "prevLevel", VisibilityLevel.SENSOR_CONTACT);
      check(!sleep(hyper, e), "contact");
      set(manager.getClass(), manager, "prevLevel", null);
      for (var sensor : List.of(e.getSensorFader(), e.getSensorContactFader())) {
        sensor.fadeOut();
        check(!sleep(hyper, e), "sensor");
        sensor.forceIn();
      }
      set(Memory.class, memory, "restored", false);
      check(!sleep(hyper, e), "restore");
      set(Memory.class, memory, "restored", true);
      set(base, e, "market", allocate(PlanetConditionMarket.class));
      check(!sleep(hyper, e), "market");
      set(base, e, "market", null);
      set(base, e, "scripts", List.of("script"));
      check(!sleep(hyper, e), "scripts");
      set(base, e, "scripts", List.of());
      set(base, e, "orbit", Proxy.newProxyInstance(OrbitAPI.class.getClassLoader(), new Class[]{OrbitAPI.class},
          (proxy, method, args) -> { orbits.add((float) args[0]); return null; }));
      e.setContainingLocation(null);
      memory.set("$lightSourceOverride", player);
      memory.set("$lightColorOverride", Color.BLUE);
      e.setLightSource(null, Color.RED);
      updates.clear();
      orbits.clear();
      pos.x = Math.nextUp(6000f);
      loop.invoke(null, hyper, .25f, List.of(e));
      check(e.getContainingLocation() == hyper && e.getLightColor() == Color.RED && updates.isEmpty()
          && pos.y == 1f && orbits.equals(List.of(.25f)), "sleep path");
      player.getLocation().x = 2;
      loop.invoke(null, hyper, .125f, List.of(e));
      check(updates.equals(List.of(.125f, .125f)) && e.getLightColor() == Color.BLUE && e.getLightSource() == player
          && pos.y == 1.5f && orbits.equals(List.of(.25f, .125f)), "wake path");
      player.getLocation().x = 0;
      check(sleep(hyper, e), "distant again");
      if (e instanceof JumpPoint) memory.set("$temp", true, 1f);
      else memory.addRequired("$key", "$other");
      check(!sleep(hyper, e), "expiry or requirement");
    }
  }

  private static boolean sleep(BaseLocation location, CampaignEntity entity) {
    return StarsectorPrepatcherPointSleep.sleep(true, location, entity, .125f);
  }
}
