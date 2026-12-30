import com.starsector.prepatcher.headless.compat.SplinterEvents;
import com.starsector.prepatcher.headless.CombatEvent.Splinter;
import com.starsector.prepatcher.headless.compat.DelayedDamage;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import data.scripts.plugins.VayraSplinterPlugin;
import data.scripts.weapons.VayraSplinterOnHitEffect;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;

/** Exercise the real plugin and on-hit effect using the API jar alone. Reference draws use a mock sprite. */
public class SplinterTest {
  private static final float DT = 1f / 60f;
  private static final Map<String, Object> data = new HashMap<>();
  private static final List<Splinter> events = new ArrayList<>();
  private static final ShipAPI victim = mock(ShipAPI.class), second = mock(ShipAPI.class), source = mock(ShipAPI.class);
  private static final List<Vector2f> endpoints = new ArrayList<>();
  private static boolean reference;
  private static final CombatEngineAPI engine = mock(CombatEngineAPI.class);
  private static boolean paused, phased;
  private static VayraSplinterPlugin active;
  private static float elapsed;
  private static int arcs, impacts, explosions, sounds;
  private static float damage;

  private static <T> T mock(Class<T> type) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (obj, m, args) -> {
      return switch (m.getName()) {
        case "getCustomData" -> data;
        case "isPaused" -> paused;
        case "getPlugins" -> List.of(active);
        case "getProjectiles" -> List.of();
        case "getLocation" -> obj == second ? new Vector2f(100, 50) : new Vector2f(20, 30);
        case "getSprite" -> {
          check(reference);
          yield mock(SpriteAPI.class);
        }
        case "getElapsedInLastFrame" -> elapsed;
        case "setAlphaMult", "setSize", "setAngle", "renderAtCenter" -> {
          check(reference);
          yield null;
        }
        case "getFacing" -> 0f;
        case "getSource" -> source;
        case "getDamageAmount" -> 60f;
        case "isPiece", "isHulk" -> false;
        case "isPhased" -> phased;
        case "spawnExplosion" -> {
          explosions++;
          yield null;
        }
        case "playSound" -> {
          sounds++;
          yield null;
        }
        case "spawnEmpArcPierceShields" -> {
          check(args[0] == source && args[4] == DamageType.OTHER);
          if (args[2] == second) endpoints.add(((CombatEntityAPI) args[3]).getLocation());
          else check(args[2] == victim);
          check((float) args[5] == 0f && (float) args[6] == 0f);
          arcs++;
          yield null;
        }
        case "applyDamage" -> {
          check(args[0] == victim && args[3] == DamageType.HIGH_EXPLOSIVE && args[7] == source);
          check((float) args[4] == 0f && (boolean) args[5] && !(boolean) args[6] && (boolean) args[8]);
          var point = (Vector2f) args[1];
          check(point.x == 31.25f && point.y == 38.5f);
          damage += (float) args[2];
          impacts++;
          yield null;
        }
        default -> throw new AssertionError(m);
      };
    }));
  }

  private static void hit() {
    new VayraSplinterOnHitEffect().onHit(mock(DamagingProjectileAPI.class), victim, new Vector2f(31.25f, 38.5f), false,
        null, engine);
  }

  private static void checkCleanup(VayraSplinterPlugin plugin, int pending) throws Exception {
    for (String name : List.of("splinters", "splintersToRemove", "arcs", "arcsToRemove", "targets")) {
      var field = plugin.getClass().getDeclaredField(name);
      field.setAccessible(true);
      var value = field.get(plugin);
      if (name.equals("arcs")) check(((List<?>) value).size() == pending);
      else check(value instanceof List<?> list ? list.isEmpty() : ((Map<?, ?>) value).isEmpty());
    }
  }

  public static void main(String[] args) throws Exception {
    Global.setCombatEngine(engine);
    Global.setSoundPlayer(mock(SoundPlayerAPI.class));
    SplinterEvents.identifyWith(ship -> {
      if (ship == victim) return 1;
      if (ship == second) return 2;
      throw new AssertionError("Unexpected target");
    });
    reference = args.length > 0 && args[0].equals("reference");
    if (reference) {
      Global.setSettings(mock(SettingsAPI.class));
      continuation(false);
      return;
    }
    var plugin = active = new VayraSplinterPlugin();
    plugin.advance(DT, List.of());
    for (int count : List.of(1, 7)) {
      for (boolean observe : List.of(false, true)) {
        events.clear();
        arcs = impacts = explosions = sounds = 0;
        damage = 0;
        plugin.init(engine);
        SplinterEvents.observe(observe ? events::add : null);
        for (int i = 0; i < count; i++) hit();
        check(events.size() == (observe ? count : 0));
        for (var event : events) {
          var hit = (Splinter.Hit) event;
          check(hit.source() == 1 && hit.x() == 11.25f && hit.y() == 8.5f && hit.ttl() == 2f);
          check(hit.width() == 7f && hit.height() == 20f && Math.abs(hit.angle()) <= 2.5f);
        }
        elapsed = 0f;
        for (int tick = 1; tick <= 121; tick++) {
          DelayedDamage.beforeStep(engine);
          plugin.renderInWorldCoords(null);
          plugin.renderInWorldCoords(null);
          plugin.advance(DT, List.of());
          elapsed = DT;
        }
        check(impacts == 0);
        DelayedDamage.beforeStep(engine);
        check(impacts == count);
        plugin.advance(DT, List.of());
        check(impacts == count && explosions == count && sounds == count);
        check(damage == (count == 1 ? 60f : 840f));
        if (args.length > 0) check(arcs == count * count);
        check(observe
            ? events.size() == count + 1 && events.getLast() instanceof Splinter.Drop && events.getLast().source() == 1
            : events.isEmpty());
        checkCleanup(plugin, 0);
      }
    }
    hit();
    plugin.init(engine);
    checkCleanup(plugin, 0);
    if (args.length > 0) {
      continuation(false);
      continuation(true);
    }
    System.out.println("Splinter OK, forced arc chance " + (args.length > 0));
  }

  private static void boundary() {
    if (reference) active.renderInWorldCoords(null);
    else DelayedDamage.beforeStep(engine);
  }

  private static void continuation(boolean observe) throws Exception {
    var plugin = active = new VayraSplinterPlugin();
    elapsed = DT;
    plugin.init(engine);
    SplinterEvents.observe(observe ? events::add : null);
    endpoints.clear();
    events.clear();
    impacts = 0;
    hit();
    paused = phased = true;
    plugin.advance(DT, List.of());
    check(impacts == 0 && events.size() == (observe ? 1 : 0));
    paused = false;
    boundary();
    plugin.advance(DT, List.of());
    check(impacts == 1 && (!observe || events.getLast() instanceof Splinter.Drop));
    checkCleanup(plugin, 1);
    phased = false;
    new VayraSplinterOnHitEffect().onHit(mock(DamagingProjectileAPI.class), second, new Vector2f(105, 56), false, null,
        engine);
    boundary();
    plugin.advance(DT, List.of());
    check(events.size() == (observe ? 3 : 0));
    check(endpoints.equals(List.of(new Vector2f(111.25f, 58.5f), new Vector2f(105, 56))));
    boundary();
    plugin.advance(DT, List.of());
    check(endpoints.size() == 2 && impacts == 1);
    System.out.println("Deferred arcs reference=" + reference + " observe=" + observe + " " + endpoints);
  }

  private static void check(boolean value) {
    if (!value) throw new AssertionError();
  }
}
