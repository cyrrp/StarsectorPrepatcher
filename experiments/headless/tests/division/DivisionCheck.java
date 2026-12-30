package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.combat.*;
import divisionai.DivisionAICombatPlugin;
import divisionai.DivisionModel;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Compare the real 1.3 wave handler with the server hook in separate VMs. No layer or draw calls. */
public class DivisionCheck {
  public interface Engine extends CombatEngineAPI {
    void executeAdds();
  }

  private static final DivisionAICombatPlugin plugin = new DivisionAICombatPlugin();
  private static final Engine engine = mock(Engine.class);
  private static final CombatFleetManagerAPI fleet = mock(CombatFleetManagerAPI.class);
  private static final DeployedFleetMemberAPI deployed = mock(DeployedFleetMemberAPI.class);
  private static final ShipAPI first = mock(ShipAPI.class), second = mock(ShipAPI.class), third = mock(ShipAPI.class);
  private static final ShipAIPlugin ai = mock(ShipAIPlugin.class);
  private static final List<ShipAPI> ships = new ArrayList<>();
  private static final List<Float> headings = new ArrayList<>();
  private static final Map<Object, Vector2f> locations = new IdentityHashMap<>();
  private static int flushes, eligibility, observed;
  private static boolean paused, over, simulation, lost, reference;
  private static ShipAPI queued;
  private static float elapsed = 1f;

  private static <T> T mock(Class<T> type) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (p, method, args) -> switch (method.getName()) {
          case "hashCode" -> System.identityHashCode(p);
          case "equals" -> p == args[0];
          case "getCustomData" -> p == engine ? Map.of("divisionai_active_plugin", plugin) : Map.of();
          case "getShips" -> ships;
          case "getTotalElapsedTime" -> elapsed;
          case "isPaused" -> paused;
          case "isCombatOver" -> over;
          case "isSimulation" -> simulation;
          case "getFleetManager" -> fleet;
          case "getDeployedCopyDFM" -> queued != null ? List.of(deployed) : List.of();
          case "getAllEverDeployedCopy" -> {
            observed++;
            yield List.of();
          }
          case "isInCampaignSim", "isInMissionSim", "isFighterWing", "isFighter", "isHulk", "isExpired", "isPiece",
              "isStation", "isStationModule", "isAlly", "isDirectRetreat", "isPhased", "isRetreating", "isShuttlePod",
              "losesCRDuringCombat" ->
            false;
          case "getFullTimeDeployed", "getCollisionRadius", "getFacing", "getAcceleration", "getDeceleration",
              "getFluxLevel", "getMaxSpeed", "getMaxSpeedWithoutBoost", "getMaxTurnRate" ->
            0f;
          case "getHitpoints", "getMaxHitpoints", "getHullLevel" -> 1f;
          case "getMapHeight", "getMapWidth" -> 12000f;
          case "getShip" -> queued;
          case "isAlive" -> p != queued && (p != first || !lost);
          case "isDrone" -> {
            eligibility++;
            yield false;
          }
          case "getOwner" -> 1;
          case "getNumFighterBays" -> 0;
          case "getParentStation", "getHullSpec", "getVariant", "getCombatUI", "getCaptain", "getArmorGrid",
              "getContext", "getAiGridShips", "getShipGrid", "getTaskManager", "getFluxTracker", "getFogOfWar",
              "getMutableStats", "getShield", "getPlayerShip", "getShipTarget", "getEngineController", "getPhaseCloak",
              "getSystem", "getTravelDrive", "getAIFlags", "getGoal", "getFleetMember", "getFleetMemberId", "getName" ->
            null;
          case "getObjectives", "getDeployedCopy", "getReservesCopy", "getAllWeapons", "getAllWings",
              "getChildModulesCopy" ->
            List.of();
          case "getShipAI" -> ai;
          case "getId" -> p == first ? "first" : p == second ? "second" : "third";
          case "getHullSize" -> ShipAPI.HullSize.FRIGATE;
          case "getVelocity" -> new Vector2f();
          case "getLocation" -> locations.computeIfAbsent(p, key -> new Vector2f(123f, 4500f));
          case "setFacing" -> {
            check(p == (headings.isEmpty() ? second : third));
            headings.add((Float) args[0]);
            yield null;
          }
          case "executeAdds" -> {
            check(queued != null);
            flushes++;
            ships.add(queued);
            queued = null;
            yield null;
          }
          default -> throw new AssertionError(method);
        }));
  }

  private static void set(String name, Object value) throws Exception {
    var f = plugin.getClass().getDeclaredField(name);
    f.setAccessible(true);
    f.set(plugin, value);
  }

  private static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  private static void intercept() throws Exception {
    var m = plugin.getClass().getDeclaredMethod("interceptNewlyDeployedWaves", float.class);
    m.setAccessible(true);
    m.invoke(plugin, elapsed);
  }

  private static void boundary() throws Exception {
    if (reference) {
      // This original helper contains just the eligibility checks and interception.
      // It is not a draw callback. Only the independent reference VM invokes it.
      var m = plugin.getClass().getDeclaredMethod("interceptBeforeRender");
      m.setAccessible(true);
      m.invoke(plugin);
    } else DivisionWaves.afterAdvance(engine);
  }

  public static void main(String[] args) throws Exception {
    reference = args.length != 0;
    set("engine", engine);
    var group = new DivisionModel.BattleGroupState(1, null);
    group.formationSpawnHijackedShipIds.add("first");
    set("enemyGroup", group);
    set("playerGroup", new DivisionModel.BattleGroupState(0, null));
    set("alliedAiGroup", new DivisionModel.BattleGroupState(0, null));
    ships.add(first);
    boundary();
    set("initializedBattle", true);
    over = true;
    boundary();
    over = false;
    simulation = true;
    boundary();
    simulation = false;
    check(observed == 0 && eligibility == 0);

    // A deployment handled in advance cannot run again at the end of the same tick.
    intercept();
    int reads = eligibility;
    boundary();
    check(reads == 1 && eligibility == reads && flushes == 0 && headings.isEmpty());

    // The hull fingerprint is unchanged until the mod executes the pending engine additions.
    queued = second;
    boundary();
    check(queued == null && flushes == 1 && group.formationSpawnHijackedShipIds.contains("second"));
    check(headings.equals(List.of(270f)));
    System.out.println("Pending formation " + second.getLocation() + " " + headings);
    reads = eligibility;
    intercept();
    boundary();
    check(eligibility == reads && flushes == 1 && headings.size() == 1);

    // A death changes the fingerprint and updates orders without placing survivors again.
    lost = true;
    int before = observed;
    boundary();
    check(observed == before + 1 && headings.size() == 1);
    intercept();
    check(observed == before + 1);

    // The engine adds a live ship after the normal plugin pass. No pending flag this time.
    ships.add(third);
    boundary();
    check(headings.equals(List.of(270f, 270f)));
    check(group.formationSpawnHijackedShipIds.equals(Set.of("first", "second", "third")));
    System.out.println("Late formation " + third.getLocation() + " " + headings);
    intercept();
    check(headings.size() == 2);

    // After 5s a pending add is throttled for 0.25s unless paused. Preserve that policy.
    elapsed = 6f;
    intercept();
    ships.remove(second);
    queued = second;
    elapsed = 6.1f;
    boundary();
    check(queued == second && flushes == 1);
    paused = true;
    boundary();
    check(queued == null && flushes == 2 && headings.size() == 2);
    if (!reference) DivisionWaves.report();
    if (!reference) {
      var pending = plugin.getClass().getDeclaredField("pendingSummaryInstance");
      pending.setAccessible(true);
      set("pendingSummaryInstance", plugin);
      try {
        DivisionWaves.finish(mock(Engine.class));
        throw new AssertionError("Wrong combat engine accepted");
      } catch (IllegalStateException expected) {
        check(pending.get(null) == plugin);
      }
      DivisionWaves.finish(engine);
      check(pending.get(null) == null);
      DivisionWaves.finish(engine);
      check(pending.get(null) == null);
    }
    if (!reference && Boolean.getBoolean("divisionProbe")) {
      DivisionWaves.reset();
      over = true;
      boundary();
      try {
        DivisionWaves.report();
        throw new AssertionError("Previous battle supplied the missing active tick");
      } catch (IllegalStateException expected) {
        check(expected.getMessage().contains("tick coverage"));
      }
    }
    System.out.println("Division AI wave boundary OK");
  }
}
