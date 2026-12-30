import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.plugins.ShipSystemStatsScript.State;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import com.starsector.prepatcher.headless.compat.MagicEvents;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import data.shipsystems.scripts.AL_PlagueExpulsionStats;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Original reference runs the real MagicLib layer with a no-op sprite. Server cases run no draw method. */
public class MagicMotionCheck {
  private static Vector2f loc = new Vector2f(5, 2), vel = new Vector2f(60, 0);
  private static final Vector2f spawn = new Vector2f(10, 20), drift = new Vector2f(0, -60);
  private static final SpriteAPI sprite = mock(SpriteAPI.class);
  private static final ShipHullSpecAPI hull = mock(ShipHullSpecAPI.class);
  private static final ShipEngineControllerAPI controller = mock(ShipEngineControllerAPI.class);
  private static final ShipAPI first = mock(ShipAPI.class), second = mock(ShipAPI.class);
  private static ShipAPI ship = first;
  private static final CombatEngineAPI engine = mock(CombatEngineAPI.class);
  private static final MutableShipStatsAPI stats = mock(MutableShipStatsAPI.class);
  private static boolean paused, original;
  private static float amount = 1f / 60;
  private static int draws;

  private static <T> T mock(Class<T> type) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, args) -> {
      if (m.getReturnType() == MutableStat.class) return new MutableStat(100);
      if (m.getReturnType() == StatBonus.class) return new StatBonus();
      return switch (m.getName()) {
        case "getEntity" -> ship;
        case "getCustomData" -> Map.of();
        case "getHullSpec" -> hull;
        case "getEngineController" -> controller;
        case "getSpriteName" -> "graphics/probe.png";
        case "getSprite" -> sprite;
        case "getFacing", "getAngularVelocity", "getAngle", "getCenterX", "getCenterY", "getTexX", "getTexY",
            "getAlphaMult", "getTexWidth", "getTexHeight" ->
          0f;
        case "getColor" -> Color.WHITE;
        case "getBlendSrc", "getBlendDest" -> 1;
        case "getWidth", "getHeight" -> 100f;
        case "getLocation" -> p == first ? loc : spawn;
        case "getVelocity" -> p == first ? vel : drift;
        case "isPaused" -> paused;
        case "getElapsedInLastFrame" -> amount;
        case "setSize", "setAlphaMult", "setAdditiveBlend", "setColor", "setAngle", "addAfterimage", "setJitter",
            "extendFlame", "fadeToOtherColor", "setWeaponGlow" ->
          null;
        case "renderAtCenter" -> {
          if (!original) throw new AssertionError("Server called render");
          draws++;
          yield null;
        }
        default -> throw new AssertionError(m);
      };
    }));
  }

  private static void activate() {
    var system = new AL_PlagueExpulsionStats();
    system.apply(stats, "probe", State.ACTIVE, 1);
    system.apply(stats, "probe", State.ACTIVE, 1); // already toggled
  }

  public static void main(String[] args) throws Exception {
    original = args[0].equals("original");
    boolean observed = args[0].equals("on");
    Global.setCombatEngine(engine);
    Global.setSettings(mock(SettingsAPI.class));
    var sources = new ArrayList<Integer>();
    var effects = CombatEffects.open(new CombatSeeds(42, 1));
    if (observed) MagicEvents.observe(e -> sources.add(e.source()));
    var c = Class.forName("data.scripts.plugins.MagicRenderPlugin");
    var plugin = c.getConstructor().newInstance();
    var reference = c.getDeclaredMethod("render", CombatEngineLayers.class, ViewportAPI.class);
    reference.setAccessible(true);
    var step = CombatEffects.class.getDeclaredMethod("afterAdvance", CombatEngineAPI.class);
    step.setAccessible(true);
    var layer = CombatEngineLayers.JUST_BELOW_WIDGETS;

    CombatRegistry.added(first);
    activate();
    Vector2f prior = loc;
    for (int tick = 1; tick <= 100; tick++) {
      if (tick == 19) vel.y = 60;
      if (tick == 40) {
        if (loc.x != 40 || loc.y != 19 || original && draws != 35) throw new AssertionError(loc);
        // New live vectors invalidate a cached identity match. Old references must no longer match.
        loc = new Vector2f(-20, -40);
        vel = new Vector2f(60, 60);
        CombatRegistry.added(first);
        activate();
      }
      if (tick == 43) {
        ship = second;
        CombatRegistry.added(second);
        activate();
      }
      if (tick == 46) {
        // In-flight effects keep references to the original pair when the ship replaces them.
        prior = loc;
        loc = new Vector2f(99, 99);
        vel = new Vector2f(120, 0);
        ship = first;
        activate();
      }
      if (tick == 48) {
        // Numerically identical location with different identity. Only the private copy can move.
        org.magiclib.plugins.MagicRenderPlugin.addBattlespace(sprite, new Vector2f(loc), vel, null, 0, .2f, .2f, .6f,
            layer);
      }
      paused = tick >= 50 && tick <= 55;
      amount = tick >= 49 ? 2f / 60 : 1f / 60;
      if (original) reference.invoke(plugin, layer, null);
      else step.invoke(effects, engine);
      System.out.println("motion " + tick + " " + loc + " " + prior + " " + spawn);
    }
    if (!original && draws != 0) throw new AssertionError(draws);
    if (!sources.equals(observed ? List.of(1, 1, 2, 1, 0) : List.of())) throw new AssertionError(sources);
    System.out.println("Magic motion " + args[0] + " draws=" + draws + " sources=" + sources);
    if (!original) activate();
    MagicEvents.observe(null);
    effects.close();
    try (var next = CombatEffects.open(new CombatSeeds(42, 1))) {
      var before = new Vector2f(loc);
      step.invoke(next, engine);
      if (!loc.equals(before)) throw new AssertionError("Cross-battle move");
    }
    if (MagicProbe.failure != null) throw new AssertionError(MagicProbe.failure);
  }
}
