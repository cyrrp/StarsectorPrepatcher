package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.lwjgl.util.vector.Vector2f;

public final class CaptureCheck {
  private static int reads;

  private static <T> T mock(Class<T> type, Map<String, Object> values) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (o, m, args) -> {
      if (!values.containsKey(m.getName())) throw new AssertionError(m);
      reads++;
      return values.get(m.getName());
    }));
  }

  private static void frozen(List<?> list) {
    try {
      list.clear();
      throw new AssertionError("Published mutable collection");
    } catch (UnsupportedOperationException expected) {}
  }

  private static void reject(Runnable op) {
    try {
      op.run();
      throw new AssertionError("Expected owner guard");
    } catch (IllegalStateException expected) {}
  }

  public static void main(String[] args) {
    var location = new Vector2f(18f, 20f);
    var velocity = new Vector2f(2f, 4f);
    var values = new HashMap<String, Object>(Map.of("getWidth", 10f, "getHeight", 12f, "getCenterX", 6f, "getCenterY",
        9f, "getTextureId", 7, "getTexX", 0.125f, "getTexY", 0.25f, "getTexWidth", 0.5f, "getTexHeight", 0.75f));
    var sprite = mock(SpriteAPI.class, values);
    var guns = new ArrayList<WeaponAPI>();
    var gun = new HashMap<String, Object>(Map.of("getId", "a", "getLocation", location, "getCurrAngle", 31f,
        "getChargeLevel", .5f, "getCooldownRemaining", 2f, "getAmmo", 3, "isDisabled", false));
    gun.put("getSlot", null);
    guns.add(mock(WeaponAPI.class, gun));
    var shipData =
        new HashMap<String, Object>(Map.of("getOwner", 1, "getLocation", location, "getVelocity", velocity, "getFacing",
            4f, "getHitpoints", 80f, "getCurrFlux", 5f, "isPhased", true, "getSpriteAPI", sprite, "getHullSpec",
            mock(ShipHullSpecAPI.class, Map.of("getHullId", "test", "getSpriteName", "path")), "getAllWeapons", guns));
    shipData.put("getShield", null);
    var ship = mock(ShipAPI.class, shipData);
    var missile = mock(MissileAPI.class, Map.of("getProjectileSpecId", "x", "getLocation", location, "getVelocity",
        velocity, "getOwner", 0, "getFacing", 33f));
    var beam =
        mock(BeamAPI.class, Map.of("getFrom", location, "getTo", velocity, "getWidth", 4f, "getBrightness", .7f));
    var shots = new ArrayList<>(List.of(missile));
    var engine = mock(CombatEngineAPI.class, Map.of("getShips", List.of(ship), "getProjectiles", shots, "getMissiles",
        shots, "getBeams", List.of(beam), "getTotalElapsedTime", .5f));
    var effects = CombatEffects.open(new CombatSeeds(42L, 7L));
    CombatRegistry registry = effects;
    try (effects) {
      CompletableFuture.runAsync(() -> {
        reject(() -> registry.claim(engine));
        reject(() -> effects.register(List.of(ship)));
        reject(() -> CombatEffects.added(ship));
        reject(() -> effects.observe(null));
        reject(effects::close);
      }).join();
      registry.claim(engine);
      reject(() -> registry.claim(engine));
      reject(() -> CombatEffects.open(new CombatSeeds(42L, 8L)));
      effects.register(List.of(ship));
      CompletableFuture.runAsync(() -> {
        reject(() -> effects.id(ship));
        reject(() -> CombatEffects.registeredId(ship));
      }).join();
      var reader = new CombatCapture(effects, true);
      var original = reader.read(engine, 0);
      int after = reads;
      location.set(32f, 40f);
      velocity.set(11f, 20f);
      values.put("getTextureId", 11);
      guns.clear();
      if (reader.read(engine, 0) != original || reads != after)
        throw new AssertionError("Second reader touched live state");
      var second = reader.read(engine, 1);
      if (second.shots().size() != 1 || second.shots().getFirst().id() != original.shots().getFirst().id()
          || !second.shots().getFirst().missile() || second.shots().getFirst().x() != 32f
          || !second.ships().getFirst().mounts().isEmpty() || second.ships().getFirst().surface().id() != 11
          || second.beams().getFirst().id() != original.beams().getFirst().id())
        throw new AssertionError("Invalid next frame");
      shots.clear();
      shipData.put("getSpriteAPI", null);
      var third = reader.read(engine, 2);
      if (!third.shots().isEmpty() || third.ships().getFirst().surface() != CombatView.Surface.EMPTY)
        throw new AssertionError("Shot or sprite survived retirement");
      shots.add(missile);
      shipData.put("getSpriteAPI", sprite);
      var fourth = reader.read(engine, 3);
      var later = reader.read(engine, 6);
      if (fourth.ships().getFirst().surface().id() != 11
          || fourth.shots().getFirst().id() == second.shots().getFirst().id()
          || later.shots().getFirst().id() == fourth.shots().getFirst().id())
        throw new AssertionError("Reused shot after disappearance or a gap");
      int finalReads = reads;
      CompletableFuture.runAsync(() -> {
        frozen(original.ships());
        frozen(original.shots());
        frozen(original.beams());
        var old = original.ships().getFirst();
        frozen(old.mounts());
        if (old.x() != 18f || old.vx() != 2f || old.surface().id() != 7 || old.asset().cy() != 9f
            || old.mounts().getFirst().ammo() != 3 || original.shots().getFirst().x() != 18f
            || original.beams().getFirst().toX() != 2f)
          throw new AssertionError("Published state changed");
      }).join();
      if (reads != finalReads) throw new AssertionError("Worker read the engine");
    }
    reject(() -> registry.claim(engine));
    reject(effects::close);
    class BrokenRules extends CombatRegistry {
      BrokenRules(boolean fail) {
        if (fail) throw new IllegalStateException("constructor");
      }

      @Override
      protected void onClose() {
        throw new IllegalStateException("cleanup");
      }
    }
    reject(() -> CombatRegistry.activate(new BrokenRules(true)));
    var broken = CombatRegistry.activate(new BrokenRules(false));
    var other = mock(CombatEngineAPI.class, Map.of());
    reject(() -> broken.claim(engine));
    broken.claim(other);
    reject(broken::close);
    CompletableFuture.runAsync(() -> {
      try (var reopened = CombatRegistry.open()) {
        reject(() -> reopened.claim(engine));
        reject(() -> reopened.claim(other));
      }
    }).join();
    try (var next = CombatRegistry.open()) {
      next.claim(mock(CombatEngineAPI.class, Map.of()));
      reject(() -> CombatEffects.chance(null));
    }
    System.out.println("PASS session ownership, immutable views, independent readers, dynamic UV and shot lifetime");
  }
}
