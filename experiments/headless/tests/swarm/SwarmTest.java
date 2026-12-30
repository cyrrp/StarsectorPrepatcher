import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.impl.combat.threat.RoilingSwarmEffect;
import com.fs.starfarer.api.impl.combat.threat.VoltaicDischargeOnFireEffect;
import com.fs.starfarer.api.util.FaderUtil;
import java.awt.Color;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.function.Function;
import org.lwjgl.util.vector.Vector2f;

public final class SwarmTest {
  private static <T> T mock(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  private static final VoltaicDischargeOnFireEffect effect = new VoltaicDischargeOnFireEffect();
  private static Boolean disabled;
  private static RoilingSwarmEffect swarm;
  private static WeaponAPI gun;

  private static void stage(String name, int expected) {
    disabled = null;
    effect.advance(1f / 60, Global.getCombatEngine(), gun);
    int actual = swarm.getNumActiveMembers();
    System.out.printf("%s count=%d disabled=%s%n", name, actual, disabled);
    if (actual != expected || disabled == null || disabled != (expected < 10)) throw new AssertionError(name);
  }

  public static void main(String[] args) {
    check(RoilingSwarmEffect::new, false);
  }

  static void check(Function<ShipAPI, RoilingSwarmEffect> build, boolean countFading) {
    var sprite = mock(SpriteAPI.class, (p, m, a) -> switch (m.getName()) {
      case "setTexWidth", "setTexHeight", "setTexX", "setTexY", "setNormalBlend" -> null;
      default -> throw new AssertionError(m);
    });
    Global.setSettings(mock(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getSprite" -> sprite;
      case "getCurrentState" -> com.fs.starfarer.api.GameState.COMBAT;
      case "getBoolean" -> false;
      case "getInt" -> 0;
      case "getFloat" -> 0f;
      case "getColor" -> Color.WHITE;
      default -> throw new AssertionError(m);
    }));
    var ship = mock(ShipAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getLocation", "getVelocity" -> new Vector2f();
      case "getFacing", "getCollisionRadius" -> 0f;
      case "hashCode" -> 1;
      default -> throw new AssertionError(m);
    });
    var data = new HashMap<String, Object>();
    Global.setCombatEngine(mock(CombatEngineAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getCustomData" -> data;
      case "addLayeredRenderingPlugin" -> ship;
      case "getPlayerShip" -> null;
      default -> throw new AssertionError(m);
    }));
    gun = mock(WeaponAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getShip" -> ship;
      case "setForceDisabled" -> {
        disabled = (Boolean) a[0];
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    SimulationRandom.start(42L);
    swarm = build.apply(ship);
    stage("empty", 0);
    for (int i = 0; i < 10; i++) {
      var member = new RoilingSwarmEffect.SwarmMember(new Vector2f(), swarm.getParams(), ship);
      member.fader = new FaderUtil(1f, 1f);
      swarm.getMembers().add(member);
    }
    stage("active", 10);
    swarm.despawnMembers(1, true);
    if (swarm.getMembers().size() != 10 || swarm.getPicker(false, false).getItems().size() != 9)
      throw new AssertionError("Only active fragments should be selectable");
    stage("fading", countFading ? 10 : 9);
    swarm.getMembers().forEach(m -> m.fader.advance(2f));
    stage("faded", countFading ? 10 : 9);
    swarm.getMembers().removeIf(m -> m.fader.isFadedOut());
    stage("removed", 9);
    SimulationRandom.report();
  }
}
