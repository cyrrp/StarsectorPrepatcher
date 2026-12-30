import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import java.awt.Color;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lazywizard.lazylib.MathUtils;
import org.lwjgl.util.vector.Vector2f;
import originem.al.scripts.plugins.AL_CombatPlugins;
import originem.al.scripts.plugins.AL_CombatPlugins.HiggsManager;
import originem.al.scripts.plugins.AL_CombatPlugins.HiggsMirror;
import originem.al.scripts.plugins.AL_DataContainer.LocalData;
import originem.utils.al.MyMath;

final class HiggsAgent {
  public static void premain(String unused, Instrumentation inst) {
    inst.addTransformer(new CombatAdapters());
  }
}

/** Real Appro-Light combat plugin, mirror orbit and damage calculation. No game bootstrap. */
public final class HiggsCheck {
  private static boolean paused;
  private static int tick, arcs, draws;
  private static final Map<String, Object> engineData = new HashMap<>();
  private static final Map<String, Object> shipData = new HashMap<>();
  private static final ShipAPI source = mock(ShipAPI.class), target = mock(ShipAPI.class);
  private static final CombatEngineAPI engine = mock(CombatEngineAPI.class);

  private static void check(boolean value) {
    if (!value) throw new AssertionError("tick=" + tick + " arcs=" + arcs);
  }

  private static <T> T mock(Class<T> type) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (obj, method, args) -> {
      return switch (method.getName()) {
        case "hashCode" -> System.identityHashCode(obj);
        case "equals" -> obj == args[0];
        case "getCustomData" -> obj == engine ? engineData : shipData;
        case "setCustomData" -> shipData.put((String) args[0], args[1]);
        case "addLayeredRenderingPlugin" -> null;
        case "isPaused" -> paused;
        case "getShips" -> List.of(source);
        case "getPlayerShip" -> target;
        case "getShipTarget" -> target;
        case "getHullSpec" -> mock(ShipHullSpecAPI.class);
        case "getHullId" -> "AL_boss_higgs";
        case "getLocation" -> obj == target ? new Vector2f(280f, 20f) : new Vector2f(0, 0);
        case "getFacing" -> 0f;
        case "getVelocity" -> new Vector2f();
        case "getCollisionRadius" -> obj == target ? 15f : 100f;
        case "getExactBounds", "getFleetMember" -> null;
        case "getHitpoints", "getMaxHitpoints" -> 10000f;
        case "getFluxTracker" -> mock(FluxTrackerAPI.class);
        case "getFluxLevel" -> 0.5f;
        case "isAlive" -> true;
        case "isHulk", "isPiece" -> false;
        case "getAllWeapons" -> List.of();
        case "getFloat" -> 1f;
        case "getInt" -> 1;
        case "getColor" -> Color.WHITE;
        case "getBoolean" -> false;
        case "getSprite", "getSpriteAPI" -> mock(SpriteAPI.class);
        case "setSize", "setAlphaMult", "setAngle", "setColor", "setAdditiveBlend", "setJitter", "addSmoothParticle" ->
          null;
        case "renderAtCenter" -> {
          draws++;
          yield null;
        }
        case "spawnEmpArc" -> {
          check(!paused && args[0] == source && args[3] == target && args[4] == DamageType.ENERGY);
          check((float) args[5] == 168.75f);
          arcs++;
          System.out.println("ARC " + tick + " " + args[1] + " " + ((CombatEntityAPI) args[2]).getLocation() + " "
              + Arrays.toString(Arrays.copyOfRange(args, 4, args.length)));
          yield null;
        }
        default -> throw new AssertionError(method);
      };
    }));
  }

  private static java.lang.reflect.Field field(Object obj, String name) throws ReflectiveOperationException {
    var field = obj.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  private static void addMirror(HiggsManager manager) {
    var mirror = new HiggsMirror(manager, source);
    mirror.setAnchorRange(300f);
    manager.addAnotherMirror(mirror);
  }

  private static String snapshot(HiggsManager manager) throws ReflectiveOperationException {
    float mid = field(manager, "midlineAngle").getFloat(manager);
    var line = new StringBuilder().append(mid);
    for (var mirror : manager.getMirrors()) {
      float anchor = field(mirror, "anchorAngleOffSet").getFloat(mirror);
      line.append(" / ").append(anchor).append(" ").append(mirror.getCurrAngleOffSet()).append(" ")
          .append(mirror.getCurrFacing()).append(" ").append(mirror.getCurrRange()).append(" ")
          .append(mirror.getProperLoc()).append(" ").append(mirror.getEntity().getLocation());
    }
    return line.toString();
  }

  public static void main(String[] args) throws Exception {
    int renders = Integer.parseInt(args[0]);
    boolean adapted = args.length == 2;
    Global.setCombatEngine(engine);
    Global.setSettings(mock(SettingsAPI.class));
    MyMath.RANDOM.setSeed(56445L);
    MathUtils.getRandom().setSeed(7964L);
    var plugin = new AL_CombatPlugins();
    field(plugin, "engine").set(plugin, engine);
    float dt = 1f / 60f;
    plugin.advance(dt, List.of());
    CombatAdapters.report(false);
    var manager = LocalData.getCurrent(engine).higgsMaps.get(source);
    check(manager != null && manager.getMirrors().isEmpty());
    // Add/remove mirrors explicitly. The automatic creation path initializes unrelated shader resources.
    field(manager, "regenCDFraction").setFloat(manager, 100f);
    for (var name : List.of("targetChecker", "flareCounter")) {
      var timer = (IntervalUtil) field(manager, name).get(manager);
      timer.setRandom(new Random(name.hashCode()));
      timer.nextInterval();
    }
    addMirror(manager);
    addMirror(manager);
    for (tick = 1; tick <= 420; tick++) {
      if (tick == 30) addMirror(manager);
      if (tick == 300) manager.getMirrors().get(1).setChained(false);
      paused = tick >= 80 && tick < 95;
      var before = snapshot(manager);
      int drawn = draws;
      plugin.advance(dt, List.of());
      check(draws == drawn);
      var after = snapshot(manager);
      if (paused) check(before.equals(after));
      for (int i = 0; i < renders; i++) plugin.renderInWorldCoords(null);
      var result = snapshot(manager);
      if (adapted) check(after.equals(result));
      System.out.println("STEP " + tick + " " + result);
    }
    check((draws > 0) == (renders > 0));
    if (renders > 0 || adapted) check(arcs > 0 && arcs % 2 == 0);
    System.out.println("RNG " + MathUtils.getRandom().nextLong() + " " + MyMath.RANDOM.nextLong());
    CombatAdapters.report(false);
  }
}
