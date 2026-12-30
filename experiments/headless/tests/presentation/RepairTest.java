import System_Marker.plugins.*;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.ShipEngineControllerAPI.ShipEngineAPI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;

/** Exercise the real marker lifetimes in advance without GL11 on the class path. */
public final class RepairTest {
  private boolean paused, permanent;
  private int engines, weapons, timings, angles;
  private final ShipAPI player = mock(ShipAPI.class);
  private final MissileAPI mine = mock(MissileAPI.class);
  private final Map<String, Object> data = new HashMap<>();
  private boolean fading;
  private int alarms;

  private <T> T mock(Class<T> type) {
    return type
        .cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> switch (m.getName()) {
          case "getMergedJSONForMod" -> throw new java.io.IOException("Test constructor defaults");
          case "hashCode" -> System.identityHashCode(p);
          case "getCustomData" -> data;
          case "getMissiles" -> List.of(mine);
          case "getSource" -> null;
          case "isMine", "isEntityInPlay" -> true;
          case "didDamage", "isGuided" -> false;
          case "isFading" -> fading;
          case "getProjectileSpecId" -> "mine";
          case "getMineExplosionRange" -> 100f;
          case "getCollisionRadius" -> 5f;
          case "getDamageAmount" -> 1250f;
          case "getAlphaMult" -> 1f;
          case "playLoop" -> {
            alarms++;
            yield null;
          }
          case "getColor" -> Color.WHITE;
          case "getInt" -> 1;
          case "getBoolean", "isShowingCommandUI", "isUIShowingDialog", "isHulk", "isDecorative" -> false;
          case "isDisabled", "isAlive", "isUIShowingHUD" -> true;
          case "isPermanentlyDisabled" -> permanent;
          case "isPaused" -> paused;
          case "getCombatUI" -> mock(CombatUIAPI.class);
          case "getViewport" -> mock(ViewportAPI.class);
          case "getShip", "getPlayerShip" -> player;
          case "getShipTarget" -> null;
          case "getAllWeapons" -> List.of(mock(WeaponAPI.class));
          case "getSlot" -> mock(WeaponSlotAPI.class);
          case "getSize" -> WeaponAPI.WeaponSize.SMALL;
          case "getEngineController" -> mock(ShipEngineControllerAPI.class);
          case "getShipEngines" -> List.of(mock(ShipEngineAPI.class));
          case "getEngineSlot" -> mock(EngineSlotAPI.class);
          case "getLocation", "getVelocity" -> new Vector2f(2, 1);
          case "getMutableStats" -> mock(MutableShipStatsAPI.class);
          case "getTimeMult" -> {
            timings++;
            yield new MutableStat(1.5f);
          }
          case "getHitpoints" -> {
            engines++;
            yield 3f;
          }
          case "getCurrHealth" -> {
            weapons++;
            yield 3f;
          }
          case "getAngle" -> {
            angles++;
            yield 45f;
          }
          case "getMaxHitpoints", "getMaxHealth" -> 4f;
          case "getLength", "getWidth" -> 20f;
          case "getElapsedInLastFrame", "getAngularVelocity", "getFacing", "getViewMult", "getFloat" -> 1f;
          default -> throw new AssertionError(m);
        }));
  }

  private void mineLifecycle(CombatEngineAPI engine) throws Exception {
    Global.setSoundPlayer(mock(SoundPlayerAPI.class));
    var plugin = new STM_TorpedoMarkerPlugin();
    plugin.init(engine);
    var state = data.get("STM_TorpedoMarkerPlugin");
    var field = state.getClass().getDeclaredField("mineData");
    field.setAccessible(true);
    var active = (Map<?, ?>) field.get(state);
    paused = false;
    plugin.advance(.125f, List.of());
    var marker = active.get(mine);
    var timer = marker.getClass().getDeclaredField("timer");
    timer.setAccessible(true);
    if (timer.getFloat(marker) != 1f || alarms != 1) throw new AssertionError("Mine activation");
    paused = true;
    plugin.advance(.125f, List.of());
    if (active.get(mine) != marker || timer.getFloat(marker) != 1f || alarms != 1)
      throw new AssertionError("Mine pause");
    paused = false;
    fading = true;
    plugin.advance(.125f, List.of());
    if (!active.isEmpty() || alarms != 1) throw new AssertionError("Mine removal");
    System.out.println("PASS: live mine timer, alarm, pause and removal without render");
  }

  private void run() throws Exception {
    Global.setSettings(mock(SettingsAPI.class));
    var engine = mock(CombatEngineAPI.class);
    var field = STM_EveryFramePlugin.class.getDeclaredField("engine");
    field.setAccessible(true);
    for (var marker : List.of(new STM_EngineRepairMarkerPlugin(), new STM_WeaponRepairMarkerPlugin())) {
      field.set(marker, engine);
      paused = permanent = false;
      marker.advance(.01f, List.of());
      paused = true;
      marker.advance(0f, List.of());
      permanent = true;
      marker.advance(.01f, List.of());
    }
    if (timings != 2 || engines != 2 || weapons != 2 || angles == 0)
      throw new AssertionError("Missing or repeated repair state reads");
    System.out.println("PASS: engine and weapon repairs during advance, pause and permanent damage");
    mineLifecycle(engine);
  }

  public static void main(String[] args) throws Exception {
    new RepairTest().run();
  }
}
