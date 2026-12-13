package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.campaign.DistantOrbitCadence.TARGET;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation.LocationToken;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.campaign.StarSystem.UpdateFromSystemLocationOrbit;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.starsector.prepatcher.agent.campaign.DistantOrbitCadence;
import com.starsector.prepatcher.agent.campaign.OrbitProjectionCache;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;

public final class DistantOrbitCadenceTest {
  private static final String ID = "distantOrbitCadence";
  private static final String PROJECTION = "orbitProjectionCache";
  private static final String REMAINING = "smo$distantOrbitRemaining";
  private static final String STATUS = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + ".";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    for (String file : args) {
      Path jar = Path.of(file).toAbsolutePath();
      var ns = GameNamespace.from(RoleBindings.discover(jar.getParent()));
      URL[] urls = {jar.toUri().toURL(), jar.resolveSibling("fs.common_obf.jar").toUri().toURL(),
          jar.resolveSibling("fs.sound_obf.jar").toUri().toURL(),
          jar.resolveSibling("starfarer.api.jar").toUri().toURL()};
      try (var resources = new URLClassLoader(urls, null);
          var in = resources.getResourceAsStream(TARGET + ".class")) {
        byte[] input = ns.toCanonical(in.readAllBytes());
        byte[] normal = null, distant = null;
        for (boolean projection : new boolean[]{false, true}) {
          for (boolean cadence : new boolean[]{false, true}) {
            byte[] result = apply(resources, input, projection ? "APPLIED" : null, cadence ? "APPLIED" : null);
            byte[] nativeBytes = ns.toNative(result);
            verifyClass(nativeBytes);
            apply(resources, ns.toCanonical(nativeBytes), projection ? "ALREADY_APPLIED" : null,
                cadence ? "ALREADY_APPLIED" : null);
            byte[][] traces = run(resources, nativeBytes, cadence, projection);
            if (normal == null) normal = traces[0];
            check(Arrays.equals(normal, traces[0]), "near interpolation changed");
            if (cadence) {
              if (distant == null) distant = traces[1];
              check(Arrays.equals(distant, traces[1]), "projection changed cadence");
              if (!projection) {
                damage(resources, input, result);
                apply(resources, result, "APPLIED", "ALREADY_APPLIED");
              }
            }
          }
        }
        System.out.println("OK distant orbit cadence " + file);
      }
    }
  }

  private static byte[] apply(ClassLoader resources, byte[] input, String projection, String cadence) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, CONFIG));
    System.clearProperty(STATUS + PROJECTION);
    System.clearProperty(STATUS + ID);
    envelope.apply(state, PROJECTION, projection != null, new OrbitProjectionCache(resources));
    envelope.apply(state, ID, cadence != null, new DistantOrbitCadence(resources));
    check(envelope.validateFinalComposition(state), "composition");
    envelope.finalizeAppliedPatches(state);
    check(java.util.Objects.equals(projection, System.getProperty(STATUS + PROJECTION)), "projection " + projection);
    check(java.util.Objects.equals(cadence, System.getProperty(STATUS + ID)), "cadence " + cadence);
    check(state.changed == ("APPLIED".equals(cadence) || "APPLIED".equals(projection))
        && (state.changed || state.bytes == input), "unexpected mutation");
    return state.bytes;
  }

  public static void check(boolean ok, String detail) {
    if (!ok) throw new AssertionError(detail);
  }

  private static void reject(ClassLoader resources, byte[] input, Consumer<ClassNode> edit) {
    var node = readClass(input);
    edit.accept(node);
    apply(resources, writeClass(node), null, "SKIPPED_STRUCTURAL");
  }

  private static MethodNode advance(ClassNode node) {
    return requireMethod(node, "advance", "(F)V");
  }

  private static void damage(ClassLoader loader, byte[] input, byte[] patched) {
    reject(loader, input, n -> addPatchMarker(n, ID));
    reject(loader, input, n -> n.fields.add(new FieldNode(ACC_PRIVATE, REMAINING, "I", null, null)));
    reject(loader, input, n -> n.methods.add(new MethodNode(ACC_PRIVATE, "smo$isDistantOrbit", "()Z", null, null)));
    reject(loader, patched, n -> n.fields.remove(uniqueField(n, PATCH_MARKER_PREFIX + ID)));
    reject(loader, patched, n -> uniqueField(n, REMAINING).access &= ~ACC_TRANSIENT);
    reject(loader, patched, n -> {
      var update = requireMethod(n, "updateLocation", "()V").instructions;
      update.insert(new InsnNode(POP));
      update.insert(new LdcInsnNode(new Handle(H_GETFIELD, TARGET, REMAINING, "I", false)));
    });
    reject(loader, patched, n -> n.methods.remove(requireMethod(n, "smo$isDistantOrbit", "()Z")));
    reject(loader, patched, n -> {
      var gate = meaningfulInstructions(advance(n));
      requireJump(gate.get(3), IFEQ, ID).setOpcode(IFNE);
    });
    reject(loader, patched, n -> {
      for (var i : requireMethod(n, "smo$isDistantOrbit", "()Z").instructions)
        if (i instanceof LdcInsnNode l && l.cst.equals(6001f)) l.cst = 6000f;
    });
    reject(loader, patched, n -> {
      var step = requireMethod(n, "smo$advanceDistantOrbit", "(F)Z");
      for (var i : step.instructions) if (i instanceof IntInsnNode v && v.operand == 16) v.operand = 15;
    });
    for (byte[] bytes : List.of(input, patched)) {
      reject(loader, bytes, n -> uniqueField(n, "orbitRadius").access |= ACC_STATIC);
      reject(loader, bytes, n -> calls(advance(n), INVOKEVIRTUAL, TARGET, "getUpdatedLoc", null)
          .get(0).name = "computeCurrentLocation");
      reject(loader, bytes, n -> fields(advance(n), PUTFIELD, TARGET, "lastInterval", "F")
          .get(0).name = "elapsedSinceUpdate");
      reject(loader, bytes, n -> advance(n).instructions.insertBefore(advance(n).instructions.getLast(),
          new InsnNode(NOP)));
      var missing = new ClassLoader(loader) {
        @Override public InputStream getResourceAsStream(String name) {
          return name.endsWith("/CampaignEngine.class") ? null : super.getResourceAsStream(name);
        }
      };
      apply(missing, bytes, null, "SKIPPED_STRUCTURAL");
    }
    // A changed projection body is outside this contract.
    var other = readClass(input);
    requireMethod(other, "getUpdatedLoc", "()Lorg/lwjgl/util/vector/Vector2f;").instructions.insert(new InsnNode(NOP));
    apply(loader, writeClass(other), "SKIPPED_STRUCTURAL", "APPLIED");
    var changed = readClass(input);
    advance(changed).instructions.insert(new InsnNode(NOP));
    apply(loader, writeClass(changed), "APPLIED", "SKIPPED_STRUCTURAL");
  }

  // Isolate each native campaign and its static engine. Resolve illegal obfuscated names before verification.
  private static byte[][] run(ClassLoader resources, byte[] target, boolean cadence, boolean projection)
      throws Exception {
    String fixture = DistantOrbitCadenceTest.class.getName() + "$Fixture";
    var loader = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
      @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (!name.startsWith("com.fs.") && !name.startsWith(fixture)) return getSystemClassLoader().loadClass(name);
        String owner = name.replace('.', '/');
        String path = owner + ".class";
        var source = name.startsWith(fixture) ? getSystemClassLoader() : resources;
        try (var in = source.getResourceAsStream(path)) {
          if (in == null) throw new ClassNotFoundException(name);
          byte[] data = owner.equals(TARGET) ? target : in.readAllBytes();
          byte[] bytes = IllegalObfuscatedMemberNameRepair.repair(owner, data);
          return defineClass(name, bytes, 0, bytes.length);
        } catch (IOException e) {
          throw new ClassNotFoundException(name, e);
        }
      }
    };
    return (byte[][]) loader.loadClass(fixture)
        .getMethod("run", boolean.class, boolean.class).invoke(null, cadence, projection);
  }

  public static final class Fixture {
    private static final Class<?> ORBIT = UpdateFromSystemLocationOrbit.class;
    private static final float DT = .125f;
    private final CampaignEngine engine = blank(CampaignEngine.class);
    private final Hyperspace hyper = blank(Hyperspace.class);
    private final CampaignFleet fleet = point(CampaignFleet.class);
    private final LocationToken anchor = blank(LocationToken.class);
    private final Source source = point(Source.class);
    private final BaseCampaignEntity target;
    private final UpdateFromSystemLocationOrbit orbit;
    private final Field prev = field(ORBIT, "prev"), last = field(ORBIT, "last");
    private final Field elapsed = field(ORBIT, "elapsedSinceUpdate"), interval = field(ORBIT, "lastInterval");

    static final class Source extends JumpPoint {
      int reads;
      Source() { super(null, null); }
      @Override public Vector2f getLocation() { reads++; return super.getLocation(); }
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

    private <T extends BaseCampaignEntity> T point(Class<T> type) throws Exception {
      T p = blank(type);
      p.setContainingLocation(hyper);
      field(BaseCampaignEntity.class, "loc").set(p, new Vector2f());
      return p;
    }

    Fixture(Class<? extends BaseCampaignEntity> type, float distance) throws Exception {
      field(CampaignEngine.class, "instance").set(null, engine);
      field(CampaignEngine.class, "currentLocation").set(engine, hyper);
      field(CampaignEngine.class, "hyperspace").set(engine, hyper);
      field(CampaignEngine.class, "playerFleet").set(engine, fleet);
      field(LocationToken.class, "loc").set(anchor, new Vector2f(distance, 0));
      field(LocationToken.class, "where").set(anchor, hyper);
      source.setLocation(100, 0);
      target = point(type);
      orbit = new UpdateFromSystemLocationOrbit(anchor, null, source, target, 123);
      target.setOrbit(orbit);
      check(source.reads == 1, "initialization");
      source.reads = 0;
    }

    private void trace(DataOutputStream out, boolean far) throws Exception {
      Vector2f a = (Vector2f) prev.get(orbit), b = (Vector2f) last.get(orbit);
      int first = 1 + ((Float.floatToRawIntBits(b.x) ^ Float.floatToRawIntBits(b.y)) & 15);
      for (int i = 1; i <= 320; i++) {
        source.setLocation(100, i * 1.25f);
        var prior = new Vector2f(target.getLocation());
        int reads = source.reads;
        float age = elapsed.getFloat(orbit);
        orbit.advance(DT);
        check(prev.get(orbit) == a && last.get(orbit) == b, "endpoint identity");
        if (far && (i - first) % 16 != 0) {
          check(reads == source.reads && elapsed.getFloat(orbit) == age + DT, "skip clock");
          same(prior, target.getLocation());
        } else {
          check(source.reads == reads + 1, "refresh count at " + i);
          if (far) rebased(target.getLocation());
        }
        for (var v : List.of(target.getLocation(), a, b)) {
          out.writeFloat(v.x);
          out.writeFloat(v.y);
        }
        out.writeFloat(elapsed.getFloat(orbit));
        out.writeFloat(interval.getFloat(orbit));
      }
      check(source.reads == (far ? 20 : 320), "total projections " + source.reads);
    }

    private void rebased(Vector2f expected) throws Exception {
      same(expected, target.getLocation());
      same(expected, (Vector2f) prev.get(orbit));
      same(expected, (Vector2f) last.get(orbit));
      check(elapsed.getFloat(orbit) == 0 && interval.getFloat(orbit) == 0, "clock reset");
    }

    private static void same(Vector2f a, Vector2f b) {
      check(a.x == b.x && a.y == b.y, a + " vs " + b);
    }

    // Both distances are just above their strict bounds. Exercise every initial phase.
    private void stagger(int offset) throws Exception {
      target.setLocation(Math.nextUp(6000f), 0);
      anchor.getLocation().set(Math.nextUp(6124f), 0);
      var b = (Vector2f) last.get(orbit);
      b.x = Float.intBitsToFloat(Float.floatToRawIntBits(20000f) + (15 - offset));
      b.y = Float.intBitsToFloat(Float.floatToRawIntBits(1f) + 15);
      for (int i = 0; i < offset; i++) orbit.advance(DT);
      check(source.reads == 0, "early stagger " + offset);
      var now = orbit.computeCurrentLocation();
      orbit.advance(DT);
      check(source.reads == 2, "late stagger " + offset);
      rebased(now);
    }

    private void exit(int reason) throws Exception {
      Field remaining = field(ORBIT, REMAINING);
      check(remaining.isSynthetic() && Modifier.isTransient(remaining.getModifiers()), "transient countdown");
      orbit.advance(DT);
      orbit.advance(DT);
      check(remaining.getInt(orbit) > 0 && remaining.getInt(orbit.makeCopy()) == 0, "pending/copy");
      float dt = DT;
      switch (reason) {
        case 0 -> fleet.getLocation().set(20000, 0);
        case 1 -> target.setLocation(3600, 4800);
        case 2 -> anchor.getLocation().set(6124, 0);
        case 3 -> fleet.setContainingLocation(null);
        case 4 -> field(CampaignEngine.class, "instance").set(null, null);
        case 5 -> field(CampaignEngine.class, "playerFleet").set(engine, null);
        case 6 -> target.setContainingLocation(null);
        case 7 -> field(CampaignEngine.class, "currentLocation").set(engine, null);
        case 8 -> dt = 0;
        case 9 -> dt = Float.NaN;
        case 10 -> dt = Float.POSITIVE_INFINITY;
        case 11 -> dt = -DT;
        case 12 -> fleet.getLocation().set(Float.MAX_VALUE, 0);
        case 13 -> target.setLocation(Float.NaN, 0);
        case 14 -> {
          field(ORBIT, "orbitRadius").setFloat(orbit, -123);
          anchor.getLocation().set(6124, 0);
        }
        case 15 -> field(BaseCampaignEntity.class, "orbit").set(target, null);
        default -> throw new AssertionError(reason);
      }
      source.setLocation(-200, 17);
      var expected = orbit.computeCurrentLocation();
      int reads = source.reads;
      orbit.advance(dt);
      check(source.reads == reads + 1 && remaining.getInt(orbit) == 0, "first refresh " + reason);
      rebased(expected);
      if (reason == 0) {
        source.setLocation(0, 100);
        orbit.advance(DT);
        same(expected, target.getLocation());
        check(source.reads == reads + 2 && interval.getFloat(orbit) == DT, "near interpolation did not resume");
      }
    }

    public static byte[][] run(boolean cadence, boolean projection) throws Exception {
      var near = new ByteArrayOutputStream();
      var far = new ByteArrayOutputStream();
      for (var type : List.of(JumpPoint.class, NascentGravityWell.class)) {
        for (int d : new int[]{2000, 6000, 20000}) {
          var f = new Fixture(type, d);
          f.trace(new DataOutputStream(d == 20000 ? far : near), cadence && d == 20000);
          if (projection) check(field(ORBIT, "smo$orbitProjection").get(f.orbit) != null, "cache lost");
        }
        if (cadence) {
          for (int i = 0; i < 16; i++) new Fixture(type, 20000).stagger(i);
          for (int i = 0; i <= 15; i++) new Fixture(type, 20000).exit(i);
        }
      }
      new Fixture(Source.class, 20000).trace(new DataOutputStream(near), false);
      return new byte[][]{near.toByteArray(), far.toByteArray()};
    }
  }
}
