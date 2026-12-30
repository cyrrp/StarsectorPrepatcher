import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.util.Misc;
import data.scripts.combat.hydrofoil.gunfx.PreComputedExplosionSet;
import data.scripts.combat.hydrofoil.gunfx.PreComputedProjectileExplosion;
import data.scripts.combat.hydrofoil.settings.ExplodableProjectileParam;
import data.visual.RigSec_NanoswarmVisual;
import java.awt.Color;
import java.util.*;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;

/** Exercise first-use and warm visual data without starting a game or invoking any render method. */
final class StaticVisualCheck {
  private static void settings() throws Exception {
    var colors = new JSONObject();
    for (var field : List.of("shieldInnerColor", "shieldRingColor", "engineColor", "contrailColor"))
      colors.put(field, new org.json.JSONArray("[20,30,40,255]"));
    var styles = new JSONObject();
    for (var key : List.of("LOW_TECH", "MIDLINE", "HIGH_TECH", "OMEGA", "ONSLAUGHT_MKI")) styles.put(key, colors);
    Global.setSettings(RandomChecks.stub(SettingsAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getModManager" -> RandomChecks.stub(method.getReturnType(), (o, m, a) -> false);
      case "getMergedJSONForMod" ->
        new JSONObject().put("settings", new JSONObject().put("renderArcs", true)).put("colors", new JSONObject());
      case "getMergedJSON" -> styles;
      case "getSprite" -> null;
      case "getBoolean" -> false;
      case "getColor" -> Color.WHITE;
      case "getInt" -> 1;
      case "getScreenScaleMult", "getFloat" -> 1f;
      default -> throw new AssertionError(method);
    }));
  }

  private static int table() throws Exception {
    var param = new ExplodableProjectileParam(null, null, null, null, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 1, 0,
        1, 500, 0, 0.5f, Color.RED, Color.BLUE, Color.BLACK, 20, 1, 1, 1, 0, 1, false, false, null, null);
    // Plus the sentinel constructed once in PreComputedExplosionSet.<clinit>.
    var set = new PreComputedExplosionSet(param, 1936, 1.5f, 1);
    var field = PreComputedProjectileExplosion.class.getDeclaredField("rand");
    field.setAccessible(true);
    var samples = new LinkedHashSet<Long>();
    int arcs = 0;
    for (var item : set.explosionArray) {
      RandomChecks.require(item == set.get() && item.param == param && item.shockRadius == 45f);
      if (item.hasArcEffect) arcs++;
      samples.add(((Random) field.get(item)).nextLong());
    }
    RandomChecks.require(arcs > 0 && arcs < 1936 && samples.size() == 1936);
    return new ArrayList<>(samples).hashCode();
  }

  private static List<?> group(Object instance, String name) throws ReflectiveOperationException {
    var f = instance.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return (List<?>) f.get(instance);
  }

  private static CombatEntityAPI at(float x) {
    return RandomChecks.stub(CombatEntityAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getLocation" -> new Vector2f(x, 100);
      case "getCollisionRadius" -> 50f;
      default -> throw new AssertionError(m);
    });
  }

  private static List<Integer> run(long seed, boolean cold) throws Exception {
    var data = new HashMap<String, Object>();
    boolean[] paused = {true};
    var engine = RandomChecks.stub(CombatEngineAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getCustomData" -> data;
      case "isPaused" -> paused[0];
      default -> throw new AssertionError(m);
    });
    Global.setCombatEngine(engine);
    Misc.random.setSeed(seed);
    SimulationRandom.start(seed);
    try {
      long before = SimulationRandom.fingerprint();
      if (cold) System.out.println("Explosion samples " + table());
      var plugin = new RigSec_NanoswarmVisual();
      plugin.init(null);
      RigSec_NanoswarmVisual.spawnParticles(engine, at(-500), at(0), 4f);
      var state = data.get(RigSec_NanoswarmVisual.ID);
      var group = group(state, "particleGroupData").getFirst();
      var rings = group(group, "particleRingDataTarget");
      var lines = group(group, "particleLineData");
      plugin.advance(2f);
      RandomChecks.require(rings.isEmpty() && lines.isEmpty());
      paused[0] = false;
      var samples = new ArrayList<Integer>();
      for (int tick = 1; tick <= 150; tick++) {
        int count = rings.size() + lines.size();
        plugin.advance(1f / 60);
        if (count != rings.size() + lines.size()) samples.add(tick * 100 + rings.size() * 10 + lines.size());
      }
      RandomChecks.require(rings.size() == 8 && lines.size() == 8);
      for (var particle : lines) {
        var field = particle.getClass().getDeclaredField("vibrateX");
        field.setAccessible(true);
        samples.add(Float.floatToIntBits(field.getFloat(particle)));
      }
      RandomChecks.require(Misc.random.nextLong() == new Random(seed).nextLong());
      RandomChecks.require(before == SimulationRandom.fingerprint());
      return samples;
    } finally {
      SimulationRandom.report();
      Global.setCombatEngine(null);
    }
  }

  public static void main(String[] args) throws Exception {
    settings();
    Class.forName("data.scripts.combat.hydrofoil.SettingsLoader");
    long seed = Long.parseLong(args[0]);
    var first = run(seed, true);
    RandomChecks.require(!first.equals(run(seed + 11, false)));
    RandomChecks.require(first.equals(run(seed, false)));
    System.out.println("Static particles A/B/A " + seed + " " + first.hashCode());
  }
}
