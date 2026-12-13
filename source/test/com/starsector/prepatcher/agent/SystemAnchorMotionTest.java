package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static java.lang.Float.floatToRawIntBits;
import static org.objectweb.asm.Opcodes.*;

import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.StarsectorPrepatcherHooks;
import com.fs.starfarer.api.campaign.OrbitAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.campaign.*;
import com.fs.starfarer.campaign.BaseLocation.LocationToken;
import com.fs.starfarer.campaign.StarSystem.UpdateFromHyperspaceLocation;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.util.container.repo.ObjectRepository;
import com.starsector.prepatcher.agent.campaign.*;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import com.starsector.prepatcher.agent.presentation.FastForwardPresentationTransformer;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import com.starsector.prepatcher.agent.strategicjump.StrategicJumpLocationMutation;
import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.lwjgl.util.vector.ReadableVector2f;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.tree.*;

public final class SystemAnchorMotionTest {
  private static final String BASE = "com/fs/starfarer/campaign/BaseLocation", TOKEN = BASE + "$LocationToken";
  private static final String ANCHOR = "com/fs/starfarer/campaign/StarSystem$UpdateFromHyperspaceLocation";
  private static final String HELPER = "com/fs/starfarer/api/StarsectorPrepatcherAnchorMotion";
  private static final String ID = "systemAnchorMotion";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);

  public static void check(boolean ok, String detail) {
    if (!ok) throw new AssertionError(detail);
  }

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    for (String file : args) {
      var jar = Path.of(file).toAbsolutePath();
      var ns = GameNamespace.from(RoleBindings.discover(jar.getParent()));
      URL[] urls = {jar.toUri().toURL(), jar.resolveSibling("fs.common_obf.jar").toUri().toURL(),
          jar.resolveSibling("fs.sound_obf.jar").toUri().toURL(), jar.resolveSibling("starfarer.api.jar").toUri().toURL()};
      try (var resources = new URLClassLoader(urls, null); var in = resources.getResourceAsStream(BASE + ".class")) {
        var raw = ns.toCanonical(in.readAllBytes());
        var presentation = new FastForwardPresentationTransformer(CONFIG);
        var wrapped = presentation.transformBytesForTest(BASE, raw);
        check(wrapped != null, "presentation hooks");
        for (boolean snapshots : new boolean[]{false, true}) {
          for (boolean others : new boolean[]{false, true}) {
            var output = apply(resources, others ? wrapped : raw, snapshots, others, false);
            var bytes = ns.toNative(output);
            verifyClass(bytes);
            apply(resources, ns.toCanonical(bytes), snapshots, others, true);
            if (others) {
              check(presentation.transformBytesForTest(BASE, output) == null, "presentation repeat");
              run(resources, ns, bytes);
            }
            if (snapshots && others) damage(resources, raw, output);
          }
        }
        System.out.println("OK system anchor motion " + file);
      }
    }
  }

  private static byte[] apply(ClassLoader loader, byte[] input, boolean snapshots, boolean others, boolean repeat) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(BASE, input,
        PresentationStructuralContract.inspect(BASE, input, CONFIG));
    envelope.apply(state, "coreWorldsExtentCache", others, new CoreWorldsTagHooks());
    envelope.apply(state, "campaignSnapshotReuse", snapshots, new CampaignSnapshotReuse());
    envelope.apply(state, "distantPointUpdates", others, new DistantPointUpdates(loader));
    envelope.apply(state, "strategicJumpDestinationIndex", others, new StrategicJumpLocationMutation());
    envelope.apply(state, "fleetEncounterGeometry", others, new FleetEncounterGeometry());
    envelope.apply(state, "distantPointSleep", others, new DistantPointSleep(loader));
    envelope.apply(state, ID, true, new SystemAnchorMotion(loader));
    check(state.applied.size() == 1 + (snapshots ? 1 : 0) + (others ? 5 : 0)
        && state.applied.stream().allMatch(p -> p.newlyApplied() != repeat)
        && !state.compositionFailed && envelope.validateFinalComposition(state), "composition");
    check(state.changed != repeat && (!repeat || state.bytes == input), "repeat changed bytes");
    return state.bytes;
  }

  private static void reject(ClassLoader loader, byte[] bytes, Consumer<MethodNode> edit) {
    var node = readClass(bytes);
    edit.accept(only(node.methods.stream().filter(m -> m.name.equals("advance")).toList(), ID));
    try {
      new SystemAnchorMotion(loader).match(node);
      throw new AssertionError("accepted damage");
    } catch (StructuralMismatchException expected) {}
  }

  private static MethodInsnNode call(MethodNode m, String owner, String name) {
    return only(calls(m, -1, owner, name, null), ID);
  }

  private static void damage(ClassLoader loader, byte[] raw, byte[] output) throws IOException {
    for (byte[] bytes : List.of(raw, output)) {
      reject(loader, bytes, m -> call(m, TOKEN, "getVelocity").name = "getLocation");
      reject(loader, bytes, m -> ((VarInsnNode) previousMeaningful(call(m, TOKEN, "getLocation"))).var++);
      reject(loader, bytes, m -> calls(m, INVOKEVIRTUAL, TOKEN, "getOrbit", null).get(1).itf = true);
      reject(loader, bytes, m -> m.instructions.insert(call(m, TOKEN, "getVelocity"), new InsnNode(NOP)));
      for (String owner : List.of(TOKEN, ANCHOR)) {
        String path = owner + ".class";
        try (var stream = loader.getResourceAsStream(path)) {
          var node = readClass(stream.readAllBytes());
          if (owner.equals(TOKEN)) requireMethod(node, "getVelocity", "()Lorg/lwjgl/util/vector/Vector2f;")
              .instructions.insert(new InsnNode(NOP));
          else call(requireMethod(node, "advance", "(F)V"), "org/lwjgl/util/vector/Vector2f", "set").name = "add";
          var broken = writeClass(node);
          reject(new ClassLoader(loader) {
            @Override public InputStream getResourceAsStream(String name) {
              return path.equals(name) ? new ByteArrayInputStream(broken) : super.getResourceAsStream(name);
            }
          }, bytes, m -> {});
        }
      }
    }
    reject(loader, output, m -> ((JumpInsnNode) nextMeaningful(call(m, HELPER, "advance"))).setOpcode(IFEQ));
    reject(loader, output, m -> ((VarInsnNode) previousMeaningful(call(m, HELPER, "advance"))).var = 3);
    reject(loader, output, m -> {
      var boundary = new LabelNode();
      m.instructions.insertBefore(call(m, TOKEN, "getVelocity"), boundary);
      m.tryCatchBlocks.get(0).start = boundary;
    });
    reject(loader, output, m -> {
      var test = ((JumpInsnNode) nextMeaningful(call(m, HELPER, "advance"))).label;
      ((FrameNode) test.getNext()).local.clear();
    });
  }

  // Verify and execute the transformed native method with an isolated, in-memory campaign per case.
  private static void run(ClassLoader resources, GameNamespace ns, byte[] bytes) throws Exception {
    String fixture = Fixture.class.getName();
    var loader = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
      @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (!name.startsWith("com.fs.") && !name.startsWith(fixture)) return getSystemClassLoader().loadClass(name);
        String owner = name.replace('.', '/');
        boolean runtime = name.startsWith("com.fs.starfarer.api.StarsectorPrepatcher");
        var source = runtime || name.startsWith(fixture) ? getSystemClassLoader() : resources;
        try (var in = source.getResourceAsStream(owner + ".class")) {
          if (in == null) throw new ClassNotFoundException(name);
          byte[] data = owner.equals(BASE) ? bytes : in.readAllBytes();
          if (runtime) data = ns.runtimePayload(data);
          if (owner.equals("com/fs/profiler/Profiler")) {
            // The disabled profiler would otherwise initialize native LWJGL just to read its timer.
            var profiler = readClass(data);
            var init = requireMethod(profiler, "<clinit>", "()V");
            init.instructions.set(call(init, "org/lwjgl/Sys", "getTimerResolution"), new InsnNode(LCONST_1));
            data = writeClass(profiler);
          }
          if (owner.equals(HELPER) || owner.equals(TOKEN) || owner.equals(ANCHOR)) data = observe(data);
          data = IllegalObfuscatedMemberNameRepair.repair(owner, data);
          return defineClass(name, data, 0, data.length);
        } catch (IOException e) {
          throw new ClassNotFoundException(name, e);
        }
      }
    };
    loader.loadClass(fixture).getMethod("run", PrepatcherConfig.class).invoke(null, CONFIG);
  }

  // Count actual stores and bypassed calls in the fixture only.
  private static byte[] observe(byte[] bytes) {
    var node = readClass(bytes);
    String fixture = Fixture.class.getName().replace('.', '/');
    if (node.name.equals(HELPER)) {
      for (var m : node.methods) for (var f : fields(m, PUTFIELD, "org/lwjgl/util/vector/Vector2f", null, "F"))
        m.instructions.insertBefore(f, new MethodInsnNode(INVOKESTATIC, fixture, "store", "()V", false));
    } else {
      var method = node.name.equals(TOKEN) ? requireMethod(node, "getVelocity", "()Lorg/lwjgl/util/vector/Vector2f;")
          : requireMethod(node, "advance", "(F)V");
      method.instructions.insert(new MethodInsnNode(INVOKESTATIC, fixture, "dispatch", "()V", false));
    }
    return writeClass(node);
  }

  public static final class Fixture {
    static final RuntimeException DONE = new RuntimeException("reached fleet pass");
    static final List<LocationToken> tokens = new ArrayList<>();
    private static Hyperspace location;
    private static Method advance;
    private static ThreadLocal<?> scratch;
    private static int stores, dispatches;
    public static void store() { stores++; }
    public static void dispatch() { dispatches++; }

    static final class Repo extends ObjectRepository {
      @Override public List getList(Class type) {
        if (type == CampaignEntity.class) return List.of();
        if (type == LocationToken.class) return tokens;
        if (type == CampaignFleet.class) throw DONE;
        throw new AssertionError(type);
      }
    }

    static final class Moving extends LocationToken {
      int reads;
      Moving() { super(null, 0, 0); }
      @Override public OrbitAPI getOrbit() { reads++; return super.getOrbit(); }
      @Override public Vector2f getVelocity() { return new Vector2f(4, -8); }
    }

    static final class Custom extends UpdateFromHyperspaceLocation {
      Runnable action;
      Custom() { super(null, null); }
      @Override public void advance(float dt) { if (action != null) action.run(); }
    }

    static final class ThirdParty implements OrbitAPI {
      SectorEntityToken token;
      int calls;
      @Override public void setEntity(SectorEntityToken token) { this.token = token; }
      @Override public void advance(float dt) {
        calls++;
        token.getLocation().set(dt, -dt);
      }
      @Override public SectorEntityToken getFocus() { throw new AssertionError(); }
      @Override public OrbitAPI makeCopy() { throw new AssertionError(); }
      @Override public Vector2f computeCurrentLocation() { throw new AssertionError(); }
      @Override public float getOrbitalPeriod() { throw new AssertionError(); }
      @Override public void updateLocation() { throw new AssertionError(); }
    }

    static final class Offset extends Vector2f {
      @Override public Vector2f set(ReadableVector2f v) {
        set(v.getX() + 3, v.getY() - 2);
        return this;
      }
    }

    private static Field field(Class<?> owner, String name) throws Exception {
      var f = owner.getDeclaredField(name);
      f.setAccessible(true);
      return f;
    }

    private static <T> T blank(Class<T> type) throws Exception {
      var u = Class.forName("sun.misc.Unsafe");
      return type.cast(u.getMethod("allocateInstance", Class.class).invoke(field(u, "theUnsafe").get(null), type));
    }

    private static <T extends LocationToken> T token(Class<T> type) throws Exception {
      T token = blank(type);
      field(LocationToken.class, "loc").set(token, new Vector2f());
      return token;
    }

    private static void step(float dt, RuntimeException expected) throws Exception {
      stores = dispatches = 0;
      try {
        advance.invoke(location, dt, null);
        check(expected == null, "expected " + expected);
      } catch (InvocationTargetException e) {
        if (e.getCause() != expected) throw e;
      }
      var pool = scratch.get();
      check(field(pool.getClass(), "scopeDepth").getInt(pool) == 0, "scratch scope leaked");
    }

    private static void position(Vector2f v, float x, float y) {
      check(floatToRawIntBits(v.x) == floatToRawIntBits(x) && floatToRawIntBits(v.y) == floatToRawIntBits(y),
          v + " expected " + x + ", " + y);
    }

    public static void run(PrepatcherConfig config) throws Exception {
      field(StarsectorPrepatcherHooks.class, "config").set(null, config);
      scratch = (ThreadLocal<?>) field(Class.forName("com.fs.starfarer.api.StarsectorPrepatcherScratch"),
          "SCRATCH").get(null);
      var engine = blank(CampaignEngine.class);
      field(CampaignEngine.class, "clock").set(engine, new CampaignClock());
      field(CampaignEngine.class, "instance").set(null, engine);
      location = blank(Hyperspace.class);
      field(CampaignEngine.class, "hyperspace").set(engine, location);
      field(BaseLocation.class, "objects").set(location, new Repo());
      field(BaseLocation.class, "scripts").set(location, new ArrayList<>());
      field(BaseLocation.class, "lightHeight").set(location, new Fader(1, 1, 1));
      field(BaseLocation.class, "hitParticles").set(location, new DynamicParticleGroup(1));
      for (var m : BaseLocation.class.getDeclaredMethods()) if (m.getName().equals("advance")) advance = m;

      var system = blank(StarSystem.class);
      var source = new Vector2f(12, -20);
      field(BaseLocation.class, "location").set(system, source);
      var anchor = token(LocationToken.class);
      var orbit = new UpdateFromHyperspaceLocation(system, anchor);
      anchor.setOrbit(orbit);
      var point = anchor.getLocation();
      var idle = token(LocationToken.class);
      var inSystem = token(LocationToken.class);
      inSystem.getLocation().set(100, 0);
      var jump = new StarSystem.UpdateFromSystemLocationOrbit(anchor, null, inSystem, null, 50);
      float jumpOffset = jump.computeCurrentLocation().x - point.x;
      tokens.addAll(List.of(anchor, idle));
      step(.25f, DONE);
      check(dispatches == 0 && stores == 0, "redundant anchor or idle work");
      source.x = -99999;
      step(.25f, DONE);
      check(dispatches == 0 && stores == 1 && point == anchor.getLocation(), "single axis teleport");
      position(point, source.x, source.y);
      position(jump.computeCurrentLocation(), source.x + jumpOffset, source.y);
      point.set(1, 2);
      step(.25f, DONE);
      position(point, source.x, source.y);
      check(stores == 2, "disturbed anchor");

      anchor.setOrbit(null);
      idle.setOrbit(orbit.makeCopy());
      idle.getLocation().set(-0f, 5);
      source.set(-0f, 32);
      step(.25f, DONE);
      position(point, -0f, 32);
      position(idle.getLocation(), 0f, 5);
      check(dispatches == 1, "copied orbit target");
      idle.setOrbit(null);
      anchor.setOrbit(orbit);
      for (float dt : new float[]{.25f, -1f, 0f, -0f, Float.POSITIVE_INFINITY, Float.NaN}) {
        source.set(-0f, 10);
        idle.getLocation().set(-0f, 7);
        step(dt, dt <= 0f ? null : DONE);
        position(point, -0f + 0f * dt, 10 + 0f * dt);
        position(idle.getLocation(), -0f + 0f * dt, 7 + 0f * dt);
      }
      source.set(Float.intBitsToFloat(0x7fc01234), Float.NEGATIVE_INFINITY);
      step(.25f, DONE);
      position(point, source.x, source.y);
      var offset = new Offset();
      field(LocationToken.class, "loc").set(anchor, offset);
      source.set(4, 8);
      step(.25f, DONE);
      position(offset, 7, 6);
      check(dispatches == 1, "virtual vector copy");
      field(LocationToken.class, "loc").set(anchor, point);

      var moving = token(Moving.class);
      var custom = new Custom();
      moving.setOrbit(custom);
      tokens.clear();
      tokens.addAll(List.of(moving, anchor, idle));
      custom.action = () -> {
        source.set(90, 11);
        tokens.remove(anchor);
      };
      step(.25f, DONE);
      position(point, 90, 11);
      position(moving.getLocation(), 1, -2);
      check(moving.reads == 2, "subclass orbit reads");
      custom.action = null;
      source.x = 40;
      step(.25f, DONE);
      position(point, 90, 11);
      idle.setOrbit(custom);
      tokens.clear();
      tokens.addAll(List.of(idle, anchor));
      custom.action = () -> anchor.setOrbit(null);
      step(.25f, DONE);
      position(point, 90, 11);
      check(dispatches == 0, "exact token custom orbit");
      var failure = new RuntimeException("custom orbit");
      custom.action = () -> { throw failure; };
      step(.25f, failure);
      var thirdParty = new ThirdParty();
      idle.setOrbit(thirdParty);
      int before = thirdParty.calls;
      step(.125f, DONE);
      check(thirdParty.calls == before + 1 && dispatches == 0, "arbitrary orbit dispatch");
      position(idle.getLocation(), .125f, -.125f);
    }
  }
}
