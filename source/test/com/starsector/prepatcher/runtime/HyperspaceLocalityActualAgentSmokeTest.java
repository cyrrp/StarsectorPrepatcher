package com.starsector.prepatcher.runtime;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.StarsectorPrepatcherCursorRadar;
import com.fs.starfarer.api.StarsectorPrepatcherHooks;
import com.fs.starfarer.api.StarsectorPrepatcherPointGroups;
import com.fs.starfarer.api.StarsectorPrepatcherPointSleep;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.BaseLocation.LocationToken;
import com.fs.starfarer.campaign.CampaignAsteroid;
import com.fs.starfarer.campaign.CampaignClock;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.campaign.StarSystem;
import com.fs.starfarer.campaign.StarSystem.UpdateFromHyperspaceLocation;
import com.fs.starfarer.campaign.StarSystem.UpdateFromSystemLocationOrbit;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.rules.Memory;
import com.fs.starfarer.combat.CombatViewport;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import org.lwjgl.util.vector.Vector2f;

/** Exercise the packaged hooks with real RC10 objects without starting a renderer or campaign. */
public final class HyperspaceLocalityActualAgentSmokeTest {
  private static void check(boolean ok, String label) {
    if (!ok) throw new AssertionError(label);
  }

  private static <T> T blank(Class<T> type) throws Exception {
    var f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
    f.setAccessible(true);
    return type.cast(f.getType().getMethod("allocateInstance", Class.class).invoke(f.get(null), type));
  }

  private static void set(Class<?> owner, Object instance, String name, Object value) throws Exception {
    var f = owner.getDeclaredField(name);
    f.setAccessible(true);
    f.set(instance, value);
  }

  private static LocationToken token(float x) throws Exception {
    var token = blank(LocationToken.class);
    set(LocationToken.class, token, "loc", new Vector2f(x, 0));
    return token;
  }

  private static <T extends BaseCampaignEntity> T point(Class<T> type, BaseLocation where, float x) throws Exception {
    var point = blank(type);
    set(BaseCampaignEntity.class, point, "loc", new Vector2f(x, 0));
    set(BaseCampaignEntity.class, point, "vel", new Vector2f());
    set(BaseCampaignEntity.class, point, "scripts", new ArrayList<>());
    point.setContainingLocation(where);
    return point;
  }

  public static void main(String[] args) throws Exception {
    var engine = blank(CampaignEngine.class);
    var hyper = blank(Hyperspace.class);
    var system = blank(StarSystem.class);
    var player = point(CampaignFleet.class, hyper, 0);
    var view = blank(CombatViewport.class);
    set(CampaignEngine.class, null, "instance", engine);
    set(CampaignEngine.class, engine, "clock", new CampaignClock());
    set(CampaignEngine.class, engine, "currentLocation", hyper);
    set(CampaignEngine.class, engine, "playerFleet", player);
    set(CampaignEngine.class, engine, "viewport", view);
    set(CombatViewport.class, view, "center", new Vector2f());
    set(CombatViewport.class, view, "visibleWidth", 1000f);
    set(CombatViewport.class, view, "visibleHeight", 1000f);
    set(BaseLocation.class, hyper, "hyperspaceMode", true);
    Global.setSector(engine);
    Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
        new Class<?>[]{SettingsAPI.class}, (proxy, method, params) -> switch (method.getName()) {
          case "getFloat" -> "campaignRadarRadius".equals(params[0]) ? 6000f : 1f;
          case "getBoolean" -> false;
          default -> throw new AssertionError(method);
        }));
    set(BaseLocation.class, system, "location", new Vector2f(20000, 0));
    var focus = token(20000);
    focus.setOrbit(new UpdateFromHyperspaceLocation(system, focus));
    var source = token(1);
    var well = point(NascentGravityWell.class, hyper, 20000);
    set(NascentGravityWell.class, well, "radius", 50f);
    set(Memory.class, well.getMemoryWithoutUpdate(), "restored", true);
    var orbit = new UpdateFromSystemLocationOrbit(focus, null, source, well, 120f);
    well.setOrbit(orbit);
    orbit.advance(0f);
    var near = point(JumpPoint.class, hyper, 100);
    var list = new ArrayList<BaseCampaignEntity>(Collections.nCopies(1023, near));
    list.add(well);
    check(StarsectorPrepatcherPointGroups.filter(list, hyper, 1, false) == list, "no active generation");
    StarsectorPrepatcherHooks.completeCampaignEngineChange(engine, StarsectorPrepatcherHooks.beginCampaignEngineChange(engine));

    var active = StarsectorPrepatcherPointGroups.filter(list, hyper, 1, false);
    check(active.size() == 1023 && !active.contains(well) && list.size() == 1024, "private ordered snapshot");
    // A script waking the point must not start a second 16-step timer on top of the first.
    source.getLocation().set(0, 1);
    for (int step = 1; step <= 14; step++) StarsectorPrepatcherPointGroups.filter(list, hyper, 1, false);
    well.addScript(new com.fs.starfarer.api.EveryFrameScript() {
      public boolean isDone() { return false; }
      public boolean runWhilePaused() { return false; }
      public void advance(float dt) {}
    });
    check(StarsectorPrepatcherPointGroups.filter(list, hyper, 1, false).contains(well), "script wake");
    check(well.getLocation().equals(orbit.computeCurrentLocation()), "wake without compounded orbit delay");
    well.getScripts().clear();
    var other = point(JumpPoint.class, hyper, 200);
    list.set(0, other);
    var rebuilt = StarsectorPrepatcherPointGroups.filter(list, hyper, 1, true);
    check(rebuilt.iterator().next() == other && !rebuilt.contains(well), "same-size replacement");
    source.setLocation(1, 0);
    StarsectorPrepatcherPointGroups.filter(list, hyper, 1, true);
    check(well.getLocation().equals(orbit.computeCurrentLocation()), "source movement");
    var replacement = new Memory();
    set(Memory.class, replacement, "restored", true);
    well.setMemory(replacement);
    check(!StarsectorPrepatcherPointGroups.filter(list, hyper, 1, true).contains(well), "rebound memory");
    replacement.set("$temporary", true, .001f);
    check(StarsectorPrepatcherPointGroups.filter(list, hyper, 1, true).contains(well), "expiry wake");

    var icons = new LinkedHashMap<>();
    var mouse = new Vector2f();
    var local = StarsectorPrepatcherCursorRadar.pick(list, hyper, mouse, 1);
    check(local.size() == 1023 && local.get(0) == other && local.get(1) == near, "ordered cursor subset");
    check(StarsectorPrepatcherCursorRadar.radar(list, true, false, icons) == local, "radar shared cursor list");
    icons.put(well, new Object());
    check(StarsectorPrepatcherCursorRadar.radar(list, true, false, icons).contains(well), "retained icon");
    check(!local.contains(well), "nested pick retained its own list");
    check(StarsectorPrepatcherCursorRadar.radar(list, false, false, icons) == list, "full map");
    check(StarsectorPrepatcherCursorRadar.pick(list, hyper, well.getLocation(), 1).contains(well), "panned cursor");
    list.set(0, near);
    check(!StarsectorPrepatcherCursorRadar.pick(list, hyper, mouse, 1).contains(other), "current cursor source");
    // A mod can teleport a point by assigning its coordinates without replacing it in the list.
    StarsectorPrepatcherCursorRadar.radar(list, false, false, icons);
    check(!StarsectorPrepatcherCursorRadar.pick(list, hyper, mouse, 1).contains(well), "far well");
    well.setLocation(0, 0);
    for (int i = 0; i < 11; i++) StarsectorPrepatcherCursorRadar.pick(list, hyper, mouse, 1);
    check(StarsectorPrepatcherCursorRadar.pick(list, hyper, mouse, 1).contains(well), "bounded UI age");
    set(CampaignEngine.class, engine, "paused", true);
    check(StarsectorPrepatcherPointGroups.filter(list, hyper, 1, true) == list, "paused snapshot");
    check(StarsectorPrepatcherCursorRadar.pick(list, hyper, mouse, 1) == list, "paused pick");
    set(CampaignEngine.class, engine, "paused", false);

    var asteroid = point(CampaignAsteroid.class, system, 100);
    asteroid.setCircularOrbit(near, 18f, 250f, 33f);
    asteroid.setFacing(90);
    asteroid.setRotation(-4f);
    var memory = asteroid.getMemoryWithoutUpdate();
    memory.set("$short", true, .00001f);
    check(StarsectorPrepatcherPointSleep.sleepPointOrAsteroid(false, system, asteroid, .25f), "remote rock");
    check(!memory.contains("$short") && asteroid.getFacing() == 89f, "asteroid clock and facing");
    set(CampaignEngine.class, engine, "currentLocation", system);
    check(!StarsectorPrepatcherPointSleep.sleepAsteroid(false, system, asteroid, .25f), "current rock");
    System.out.println("OK hyperspace groups, hand-off, events, UI and remote asteroid");
  }
}
