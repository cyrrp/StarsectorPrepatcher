import com.starsector.prepatcher.headless.compat.DamageTrackers;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.starsector.prepatcher.headless.compat.DelayedDamage;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Compare one original pre-step world pass with the same boundary plus any number of stale renders. */
public class TrackerCheck extends ClassLoader {
  private static boolean stake;
  private static String owner;
  private static final String LAYER = "data/scripts/plugins/SRD_VeritasRenderer";
  private final boolean original;
  private final int renders;
  private final List<String> trace = new ArrayList<>();
  private final Map<String, Object> data = new HashMap<>();
  private final CombatEngineAPI engine = mock(CombatEngineAPI.class);
  private final ShipAPI first = mock(ShipAPI.class), second = mock(ShipAPI.class), source = mock(ShipAPI.class);
  private final WeaponAPI weapon = mock(WeaponAPI.class);
  private final DamagingProjectileAPI shot = mock(DamagingProjectileAPI.class);
  private final EveryFrameCombatPlugin plugin;
  private CombatLayeredRenderingPlugin layer;
  private boolean added;
  private boolean paused, phase, piece, hulk, dead, firing, needle;
  private int damage, spawned, removed, half, arcs, draws, tick, worldSnapshots;
  private float dt;

  private static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  private static byte[] read(String name) throws Exception {
    try (var in = getSystemResourceAsStream(name + ".class")) {
      return in.readAllBytes();
    }
  }

  // Only the original arc chance uses a controlled input. Leave the muzzle particle draws alone.
  private static byte[] seededReference(byte[] raw) {
    var cf = ClassFile.of();
    return cf.transformClass(cf.parse(raw),
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("renderSprite"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.name().equalsString("random")
              && i.owner().asInternalName().equals("java/lang/Math"))
            b.loadConstant(SimulationRandom.Domain.STAKE_ARC.ordinal()).invokestatic(ClassDesc.of("SimulationRandom"),
                "draw", MethodTypeDesc.ofDescriptor("(I)D"));
          else b.with(e);
        }));
  }

  private TrackerCheck(ClassFileTransformer adapter, int renders) throws Exception {
    this.original = adapter == null;
    this.renders = renders;
    Global.setCombatEngine(engine);
    Global.setSettings(mock(SettingsAPI.class));
    Global.setSoundPlayer(mock(SoundPlayerAPI.class));
    byte[] raw = read(owner);
    if (!original) {
      raw = Objects.requireNonNull(adapter.transform(this, owner, null, null, raw));
      byte[] seeded = new SimulationRandomCalls().transform(this, owner, null, null, raw);
      if (seeded != null) raw = seeded;
      check(ClassFile.of().verify(raw).isEmpty());
    } else if (stake) raw = seededReference(raw);
    Class<?> tracker = defineClass(null, raw, 0, raw.length);
    if (!stake && original) {
      var bytes = read(LAYER);
      defineClass(null, bytes, 0, bytes.length);
    }
    // No registration yet. A cached empty plugin list would miss the first late activation.
    if (!original) DelayedDamage.beforeStep(engine);
    plugin = (EveryFrameCombatPlugin) tracker.getConstructor().newInstance();
    plugin.init(engine);
    check((layer != null) == !stake);
    check((plugin instanceof DelayedDamage.Rule) == (stake && !original));
    check((plugin instanceof DelayedDamage.LayerRule) == (!stake && !original));
  }

  private <T> T mock(Class<T> type) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (obj, m, a) -> {
      return switch (m.getName()) {
        case "getCustomData" -> data;
        case "isPaused" -> paused;
        case "getProjectiles" -> firing ? List.of(shot) : List.of();
        case "getSprite" -> {
          check(original);
          yield mock(SpriteAPI.class);
        }
        case "getElapsedInLastFrame" -> dt;
        case "getPlugins" -> {
          check(plugin != null);
          worldSnapshots++;
          // A phased target triggers even at dt=0. Only Veritas has run before the world snapshot.
          if (phase && firing) check(damage == (stake ? 0 : 1));
          yield List.of(plugin);
        }
        case "setAlphaMult", "setSize", "setAngle", "playSound", "spawnExplosion", "addHitParticle" -> {
          check(original);
          yield null;
        }
        case "renderAtCenter" -> {
          check(original);
          draws++;
          yield null;
        }
        case "addLayeredRenderingPlugin" -> {
          layer = (CombatLayeredRenderingPlugin) a[0];
          yield null;
        }
        case "getFacing" -> obj == shot ? 138f : tick * 8f;
        case "getLocation" -> obj == first ? new Vector2f(20, 30) : new Vector2f(100 + tick, -50);
        case "getVelocity" -> new Vector2f(4, -5);
        case "isPhased" -> obj == first && phase;
        case "isPiece" -> obj == first && piece;
        case "isHulk" -> obj == first && hulk;
        case "isAlive" -> obj != first || !dead;
        case "getSource" -> source;
        case "getWeapon" -> weapon;
        case "getDamageAmount" -> 90f;
        case "setDamageAmount" -> {
          check(!stake && (float) a[0] == 45f);
          half++;
          yield null;
        }
        case "getCurrAngle" -> 32f;
        case "getId" -> needle ? "bbplus_viento_needlegun" : "bbplus_trueno_stake_driver";
        case "getProjectileSpecId" -> stake ? "bbplus_trueno_stake_driver_shot" : "SRD_veritas_temp_shot";
        case "isEntityInPlay" -> true;
        case "removeEntity" -> {
          check(a[0] == shot);
          removed++;
          trace.add("remove");
          yield null;
        }
        case "spawnProjectile" -> {
          check(a[0] == source && a[1] == weapon);
          check(a[2].equals(stake ? "bbplus_trueno_stake_driver_active" : "SRD_veritas_fake"));
          spawned++;
          trace.add("spawn " + Arrays.toString(Arrays.copyOfRange(a, 2, a.length)));
          yield mock(DamagingProjectileAPI.class);
        }
        case "spawnEmpArcPierceShields" -> {
          check(stake && a[0] == source && a[4] == DamageType.OTHER && (float) a[5] == 0 && (float) a[6] == 0);
          arcs++;
          trace.add("arc " + (a[2] == first) + " " + a[1] + " " + ((CombatEntityAPI) a[3]).getLocation() + " "
              + Arrays.toString(Arrays.copyOfRange(a, 7, a.length)));
          yield null;
        }
        case "applyDamage" -> {
          check(!paused && (a[0] == first || a[0] == second) && a[3] == DamageType.HIGH_EXPLOSIVE);
          check((float) a[4] == 0 && (boolean) a[5] && !(boolean) a[6]);
          check(a[7] == (stake ? source : null) && (boolean) a[8] != stake);
          damage++;
          if (!stake && !original && phase && firing) DelayedDamage.worldHit();
          trace.add("damage " + (a[0] == first) + " " + a[1] + " " + a[2]);
          yield null;
        }
        default -> throw new AssertionError(m);
      };
    }));
  }

  private void hit(ShipAPI ship, float ttl, float x) throws Exception {
    Map<String, Object> map = new HashMap<>();
    if (stake) {
      map.putAll(Map.of("width", 7f, "height", 20f, "relativeangle", 3f, "relativex", x, "relativey", -6f, "basedmg",
          40f, "explosiondmg", 40f, "ttl", ttl));
      map.put("source", source);
    } else map.putAll(Map.of("w", 7f, "h", 20f, "a", 3f, "x", x, "y", -6f, "t", ttl, "d", 40f, "g", 2f));
    plugin.getClass().getMethod(stake ? "addSplinter" : "addMember", Map.class, ShipAPI.class).invoke(null, map, ship);
  }

  private Object field(String name) throws Exception {
    var f = plugin.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(plugin);
  }

  private void step(float amount) throws Exception {
    trace.add("tick " + ++tick);
    if (!original) DelayedDamage.beforeStep(engine);
    for (int i = 0; i < renders; i++) {
      if (stake) plugin.renderInWorldCoords(null);
      else if (added) layer.render(CombatEngineLayers.BELOW_INDICATORS_LAYER, null);
    }
    // Both delayed hits must precede the projectile pass of this step.
    if (phase && firing) check(damage == 1 && spawned == 0);
    dt = amount;
    plugin.advance(amount, List.of());
    var live = (List<?>) field(stake ? "splinters" : "SPIKES");
    check(live.size() == ((Map<?, ?>) field(stake ? "targets" : "SHIPS")).size());
    check(((List<?>) field(stake ? "splintersToRemove" : "toRemove")).isEmpty());
    for (var entry : live) {
      var map = (Map<?, ?>) entry;
      trace.add("ttl " + map.get(stake ? "ttl" : "t") + " " + map.get("explosiondmg"));
    }
    if (stake) trace.add("pending " + ((List<?>) field("arcs")).size() + " barrel " + field("secondShot"));
    trace.add("rng " + SimulationRandom.fingerprint());
  }

  private List<String> run() throws Exception {
    SimulationRandom.start(42L);
    try {
      if (!stake) {
        hit(second, .125f, 4);
        dt = .125f;
        step(0f); // Queued by init but not yet processed by executeAdds.
        check(damage == 0);
        layer.init(mock(CombatEntityAPI.class));
        added = true;
        step(.125f);
        check(damage == 0);
        step(0f);
        check(damage == 1);
        damage = 0;
      }
      check(worldSnapshots == 0);
      phase = firing = true;
      hit(first, 1, 3);
      step(.125f);
      check(worldSnapshots == (original ? 0 : 1));
      check(damage == 1 && (!stake || ((List<?>) field("arcs")).size() == 1));
      phase = false;
      hit(second, .5f, 4);
      step(.125f);
      needle = true;
      paused = true;
      step(.125f);
      check(damage == 1 && spawned == 2);
      paused = false;
      step(.25f);
      firing = false;
      step(.125f);
      check(damage == 2 && spawned == 3 && removed == 3 && half == (stake ? 0 : 3));
      for (int i = 0; i < 14; i++) hit(first, i == 13 ? .5f : .25f, i);
      hit(second, .25f, -2);
      step(.125f);
      step(.25f);
      check(damage == (stake ? 3 : 16));
      step(.25f);
      check(damage == 17);
      piece = true;
      hit(first, 1, -3);
      hit(null, 1, 8);
      step(.25f);
      check(damage == 18);
      piece = false;
      dead = hulk = true;
      hit(first, .5f, 1);
      step(.125f);
      step(.5f);
      step(1f);
      check(damage == (stake ? 18 : 19) && (draws > 0) == original && (arcs > 0) == stake);
      check(((List<?>) field(stake ? "splinters" : "SPIKES")).isEmpty());
      dead = hulk = false;
      step(.125f);
      // The collision pass follows plugin.advance. Only the next world boundary sees this hit.
      hit(second, .375f, 2);
      int priorDamage = damage;
      step(.5f);
      var live = (List<?>) field(stake ? "splinters" : "SPIKES");
      check(damage == priorDamage && live.size() == 1);
      check((float) ((Map<?, ?>) live.getFirst()).get(stake ? "ttl" : "t") == .25f);
      step(0f);
      check(damage == priorDamage + 1 && live.isEmpty());
      if (!stake) {
        layer.cleanup();
        added = false;
        hit(second, 0f, 2);
        step(.5f);
        check(damage == priorDamage + 1 && live.size() == 1);
        plugin.init(engine);
        layer.init(mock(CombatEntityAPI.class));
        added = true;
      }
      if (!original) {
        phase = paused = true;
        hit(first, .25f, 2);
        int prior = damage;
        int size = trace.size();
        plugin.advance(1, List.of());
        check(damage == prior);
        paused = false;
        step(.125f);
        check(damage == prior + 1);
        plugin.init(engine);
        if (stake) check(((List<?>) field("arcs")).isEmpty());
        trace.subList(size, trace.size()).clear();
      }
      return trace;
    } finally {
      DelayedDamage.reset();
      SimulationRandom.report();
    }
  }

  public static void main(String[] args) throws Exception {
    stake = args[0].equals("stake");
    owner = stake ? "data/scripts/everyframe/bbplus_StakeDriverPlugin" : "data/scripts/plugins/SRD_VeritasTrackerPlugin";
    List<ClassFileTransformer> transforms = new ArrayList<>();
    Instrumentation inst = (Instrumentation) Proxy.newProxyInstance(Instrumentation.class.getClassLoader(),
        new Class<?>[]{Instrumentation.class}, (o, m, a) -> {
          check(m.getName().equals("addTransformer"));
          transforms.add((ClassFileTransformer) a[0]);
          return null;
        });
    DamageTrackers.register(inst);
    check(transforms.size() == 3);
    var adapter = transforms.get(stake ? 1 : 2);
    var expected = new TrackerCheck(null, 1).run();
    for (int renders : List.of(0, 1, 5)) {
      var actual = new TrackerCheck(adapter, renders).run();
      check(actual.size() == expected.size());
      for (int i = 0; i < actual.size(); i++) if (!expected.get(i).equals(actual.get(i)))
        throw new AssertionError(i + " expected " + expected.get(i) + " got " + actual.get(i));
    }
    DamageTrackers.check();
    // A changed tracker must fail the host check even when the VM keeps the original class.
    var changed = read(owner);
    changed[changed.length - 1] ^= 1;
    check(adapter.transform(null, owner, null, null, changed) == null);
    try {
      DamageTrackers.check();
      throw new AssertionError("Failed transform not reported");
    } catch (IllegalStateException expectedFailure) {
      check(expectedFailure.getCause() instanceof IllegalStateException && expectedFailure.getMessage().contains(owner));
    }
    System.out.println(args[0] + " tracker OK, " + expected.size() + " trace entries per run");
  }
}
