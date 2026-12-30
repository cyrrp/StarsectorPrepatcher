import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.loading.DamagingExplosionSpec;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import com.fs.starfarer.combat.entities.CustomCombatEntity;
import java.awt.Color;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lazywizard.lazylib.MathUtils;
import org.lwjgl.util.vector.Vector2f;
import pigeonpun.projectsolace.weapons.ps_daemelieffects;
import pigeonpun.projectsolace.weapons.ps_punctatuseffects;
import probe.Counts;

/** Drive the installed onFire/onHit, RC10 entity wrapper, LazyLib range queries and interval timer. */
public final class SolaceCheck {
  public static void premain(String unused, Instrumentation inst) {
    inst.addTransformer(new CombatAdapters());
  }

  private static boolean reference, paused, expired, fading;
  private static int renders, tick;
  private static float amount;
  private static final Vector2f point = new Vector2f(32, -98);
  private static final Map<String, Object> data = new HashMap<>();
  private static final List<String> events = new ArrayList<>();
  private static final List<MissileAPI> missiles = new ArrayList<>();
  private static final List<ShipAPI> ships = new ArrayList<>();
  private static final ShipAPI source = mock(ShipAPI.class);
  private static final CombatEngineAPI engine = mock(CombatEngineAPI.class);
  private static CustomCombatEntity entity;

  private static void check(boolean value) {
    if (!value) throw new AssertionError("tick=" + tick + " events=" + events);
  }

  private static <T> T mock(Class<T> type) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (obj, method, args) -> {
      return switch (method.getName()) {
        case "getBoolean" -> false;
        case "getColor" -> Color.WHITE;
        case "getFloat" -> 1f;
        case "getInt" -> 1;
        case "isPaused" -> paused;
        case "getElapsedInLastFrame" -> {
          check(reference);
          yield amount;
        }
        case "getTotalElapsedTime", "getTextureHeight" -> {
          check(reference);
          yield 1f;
        }
        case "getSprite" -> {
          check(reference);
          yield mock(SpriteAPI.class);
        }
        case "bindTexture", "setSize", "setAngle", "setColor", "setAdditiveBlend", "playSound", "addNebulaParticle",
            "addNebulaSmoothParticle" -> {
          check(reference);
          yield null;
        }
        case "getCustomData" -> data;
        case "setCustomData" -> data.put((String) args[0], args[1]);
        case "getSource" -> source;
        case "getLocation" -> new Vector2f();
        case "getWeapon" -> mock(WeaponAPI.class);
        case "getRange" -> 1500f;
        case "getSpec" -> mock(WeaponSpecAPI.class);
        case "getMaxRange" -> 1000f;
        case "isFading" -> fading;
        case "isExpired" -> expired;
        case "getMissileGrid" -> mock(CollisionGridAPI.class);
        case "getCheckIterator" -> missiles.iterator();
        case "getShips" -> ships;
        case "addLayeredRenderingPlugin" -> {
          entity = new CustomCombatEntity((CombatLayeredRenderingPlugin) args[0]);
          entity.init();
          yield entity;
        }
        case "spawnDamagingExplosion" -> {
          var spec = (DamagingExplosionSpec) args[0];
          check(args[1] == source && args[2] == point && spec.getDamageType() == DamageType.HIGH_EXPLOSIVE);
          check(spec.getCollisionClass() == CollisionClass.PROJECTILE_FF
              && spec.getCollisionClassByFighter() == CollisionClass.PROJECTILE_FIGHTER);
          check(spec.getDuration() == 0.3f && spec.getRadius() == 250f && spec.getCoreRadius() == 125f
              && spec.getMaxDamage() == 200f && spec.getMinDamage() == 100f);
          events.add("blast@" + tick);
          yield null;
        }
        default -> throw new AssertionError(method);
      };
    }));
  }

  private static <T> T target(Class<T> type, int owner, int distance, boolean eligible) {
    boolean[] disabled = {false};
    var target = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type, ShipEngineControllerAPI.class},
        (obj, method, args) -> switch (method.getName()) {
          case "getOwner" -> owner;
          case "getLocation" -> new Vector2f(distance, 0);
          case "getCollisionRadius" -> 0f;
          case "isShuttlePod", "isFading", "isExpired" -> false;
          case "isFizzling" -> !eligible;
          case "isFighter" -> eligible;
          case "isAlive" -> true;
          case "getEngineController" -> obj;
          case "isFlamedOut" -> disabled[0];
          case "setJitter", "setJitterUnder" -> {
            check(reference);
            yield null;
          }
          case "flameOut", "forceFlameout" -> {
            check(!disabled[0] && owner == 1 && eligible && !paused);
            disabled[0] = true;
            events.add(method.getName() + distance + "@" + tick);
            yield null;
          }
          default -> throw new AssertionError(method);
        });
    return type.cast(target);
  }

  private static Object field(Object plugin, String name) throws Exception {
    var field = plugin.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.get(plugin);
  }

  private static void step(float dt, boolean pause) {
    tick++;
    amount = dt;
    paused = pause;
    entity.advance(dt);
    for (int i = 0; i < renders; i++) entity.getPlugin().render(CombatEngineLayers.BELOW_INDICATORS_LAYER, null);
    CombatAdapters.report(false);
  }

  private static void railgun() throws Exception {
    for (int distance : List.of(10, 100, 219, 224)) {
      missiles.add(target(MissileAPI.class, 1, distance, true));
      ships.add(target(ShipAPI.class, 1, distance, true));
    }
    for (int owner : List.of(0, 1, 2)) {
      missiles.add(target(MissileAPI.class, owner, 5, owner != 1));
      ships.add(target(ShipAPI.class, owner, 5, owner != 1));
    }
    new ps_daemelieffects().onFire(mock(DamagingProjectileAPI.class), null, engine);
    Object record = data.get("ps_daemeli_overload_data");
    float active = 0;
    for (int i = 0; i < 16; i++) {
      expired = i >= 14;
      fading = i == 3;
      step(0.125f, i == 0 || i == 5);
      if (!paused && !expired && !fading) active += amount;
      float time = (float) field(record, "timeTravel"), radius = (float) field(record, "effectiveRadius");
      check(time == active && radius == (time == 0 ? 0 : Math.min(220f, 20f + time * 200f)));
      check(!entity.isExpired());
      System.out.println("STEP railgun " + tick + " " + time + " " + radius + " " + events);
    }
    check(events.size() == 6);
    expired = false;
  }

  private static void crater(float dt) throws Exception {
    tick = 0;
    events.clear();
    new ps_punctatuseffects().onHit(mock(DamagingProjectileAPI.class), null, point, true, null, engine);
    var plugin = entity.getPlugin();
    var timer = (IntervalUtil) field(plugin, "craterExplosionTimer");
    float active = 0;
    do {
      step(dt, tick == 0 || tick == 3 || tick == 10);
      if (!paused) active += dt;
      check((float) field(plugin, "craterCurrentTimer") == active && entity.isExpired() == (active > 6));
      check((boolean) field(plugin, "didExplosionFirstTime") == (active > 0));
      System.out.println("STEP crater " + tick + " " + active + " " + timer.getElapsed() + " " + events);
    } while (!entity.isExpired());
    // RC10's IntervalUtil starts its next interval on the following tick. At 60 Hz
    // floating point accumulation expires the crater before a fourth explosion.
    check(events.equals(dt == 0.25f ? List.of("blast@2", "blast@10", "blast@19", "blast@27")
        : List.of("blast@2", "blast@124", "blast@245")));
  }

  public static void main(String[] args) throws Exception {
    reference = args[0].equals("reference");
    renders = reference ? 1 : Integer.parseInt(args[0]);
    Global.setCombatEngine(engine);
    Global.setSettings(mock(SettingsAPI.class));
    Global.setSoundPlayer(mock(SoundPlayerAPI.class));
    MathUtils.getRandom().setSeed(7285L);
    railgun();
    crater(0.25f);
    crater(1f / 60f);
    System.out.println("STEP random " + MathUtils.getRandom().nextLong());
    Counts.report();
  }
}
