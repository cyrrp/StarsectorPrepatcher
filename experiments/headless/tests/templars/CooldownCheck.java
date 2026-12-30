package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.*;
import data.scripts.everyframe.TEM_PriwenBurstPlugin;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.*;

final class CooldownCheck {
  private static final Map<String, Object> data = new HashMap<>();
  private static final List<ShipAPI> ships = new ArrayList<>();
  private static final List<Map<ShipAPI, Float>> tables = new ArrayList<>();
  private static float clock;

  private static <T> T api(Class<T> type, java.util.function.Function<String, Object> calls) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (p, method, args) -> switch (method.getName()) {
          case "hashCode" -> System.identityHashCode(p);
          case "equals" -> p == args[0];
          default -> calls.apply(method.getName());
        }));
  }

  private static ShipAPI ship(String id, String parent, boolean alive) {
    var spec = api(ShipHullSpecAPI.class, method -> switch (method) {
      case "getHullId" -> id;
      case "getDParentHullId" -> parent;
      default -> throw new AssertionError(method);
    });
    return api(ShipAPI.class, method -> switch (method) {
      case "getHullSpec" -> spec;
      case "isAlive" -> alive;
      default -> throw new AssertionError(method);
    });
  }

  @SuppressWarnings("unchecked")
  private static void table(String key, String owner, boolean both) throws Exception {
    Object state = data.get(key);
    if (state == null) {
      var ctor = Class.forName("data.scripts." + owner + "$LocalData").getDeclaredConstructor();
      ctor.setAccessible(true);
      state = ctor.newInstance();
      data.put(key, state);
    }
    for (String name : both ? List.of("coolingDown", "trueCoolingDown") : List.of("coolingDown")) {
      var field = state.getClass().getDeclaredField(name);
      field.setAccessible(true);
      var map = (Map<ShipAPI, Float>) field.get(state);
      for (var ship : ships) map.put(ship, 0f);
      tables.add(map);
    }
  }

  private static List<String> snapshot() {
    var rows = new ArrayList<String>();
    for (var map : tables) {
      var bits = new StringBuilder();
      for (var ship : ships) bits.append(map.containsKey(ship) ? '1' : '0');
      rows.add(bits.toString());
    }
    return rows;
  }

  private static List<List<String>> exercise(CombatEngineAPI engine, boolean reference) throws Exception {
    tables.clear();
    data.clear();
    var plugin = new TEM_PriwenBurstPlugin();
    plugin.init(engine);
    table("TEM_PriwenBurst", "everyframe.TEM_PriwenBurstPlugin", true);
    table("TEM_AlmaceBurst", "everyframe.TEM_AlmaceBurstPlugin", true);
    table("TEM_HeavySchismDrive", "shipsystems.TEM_HeavySchismDriveStats", false);
    table("TEM_HolyCharge", "shipsystems.TEM_HolyChargeStats", false);
    var results = new ArrayList<List<String>>();
    for (float seconds : new float[]{4.3f, 9.3f, 15f, 27f}) {
      for (float time : new float[]{Math.nextDown(seconds), seconds, seconds, Math.nextUp(seconds)}) {
        clock = time;
        // Only this test invokes the original renderer, on a separate fresh combat state.
        if (reference) plugin.renderInWorldCoords(null);
        else TemplarCooldown.afterAdvance(engine);
        results.add(snapshot());
      }
    }
    return results;
  }

  public static void main(String[] args) throws Exception {
    Global.setSettings(api(SettingsAPI.class, m -> {
      if (m.equals("getColor")) return Color.WHITE;
      throw new AssertionError(m);
    }));
    var engine = api(CombatEngineAPI.class, m -> switch (m) {
      case "getShips" -> ships;
      case "getCustomData" -> data;
      case "getTotalElapsedTime" -> clock;
      default -> throw new AssertionError(m);
    });
    Global.setCombatEngine(engine);
    ships.addAll(List.of(ship("tem_paladin", null, true), ship("tem_boss_paladin", "", true),
        ship("tem_teuton", null, true), ship("tem_martyr", null, true), ship("tem_normal", null, true),
        ship("tem_skin", "tem_boss_paladin", true), ship("tem_teuton", null, false), ship("other", "tem_martyr", true),
        ship("tem_skin_d", "tem_martyr", true)));
    TemplarCooldown.afterAdvance(engine);
    var expected = exercise(engine, true);
    var updated = exercise(engine, false);
    if (!expected.equals(updated) || !updated.getLast()
        .equals(List.of("001100111", "001100111", "110011110", "110011110", "101110111", "011111111")))
      throw new AssertionError(expected + " vs " + updated);
    System.out.println("Templars OK: 16 boundaries, 9 ships, 6 cooldown tables");
  }
}
