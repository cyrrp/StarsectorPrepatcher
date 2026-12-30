package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponGroupAPI;
import java.util.ArrayList;
import java.util.List;

/** Current player readout. No engine objects escape the simulation thread. */
public record Instruments(String hull, float maxHP, float maxFlux, float hardFlux, float speed, float angularVelocity,
    float turnDeceleration, int selected, List<Group> groups, Target target, boolean largeHull) {
  public Instruments {
    groups = List.copyOf(groups);
  }

  public record Group(String weapon, int ammo, float ready, boolean auto, boolean disabled) {
  }

  private static Group read(WeaponGroupAPI group) {
    String name = null;
    int ammo = -1;
    float ready = 0;
    boolean disabled = true;
    for (var weapon : group.getWeaponsCopy()) {
      if (name == null) name = weapon.getDisplayName();
      if (weapon.usesAmmo()) ammo = Math.max(0, ammo) + Math.max(0, weapon.getAmmo());
      if (weapon.isDisabled()) continue;
      disabled = false;
      if (weapon.usesAmmo() && weapon.getAmmo() == 0) continue;
      float cd = weapon.getCooldown();
      ready = Math.max(ready, cd <= 0 ? 1 : Math.clamp(1 - weapon.getCooldownRemaining() / cd, 0, 1));
    }
    return new Group(name == null ? "-" : name, ammo, ready, group.isAutofiring(), disabled);
  }

  public record Target(int id, String hull, float maxHP, float maxFlux, float radius, boolean overloaded, boolean venting) {
  }

  static Instruments read(ShipAPI ship, int targetId) {
    var t = ship.getShipTarget();
    var target = targetId == 0 ? null : new Target(targetId, t.getHullSpec().getHullName(), t.getMaxHitpoints(),
        t.getMaxFlux(), t.getCollisionRadius(), t.getFluxTracker().isOverloaded(), t.getFluxTracker().isVenting());
    var groups = ship.getWeaponGroupsCopy();
    var result = new ArrayList<Group>(groups.size());
    for (var group : groups) result.add(read(group));
    return new Instruments(ship.getHullSpec().getHullName(), ship.getMaxHitpoints(), ship.getMaxFlux(),
        ship.getFluxTracker().getHardFlux(), ship.getVelocity().length(), ship.getAngularVelocity(),
        ship.getTurnDeceleration(), groups.indexOf(ship.getSelectedGroupAPI()), result, target,
        ship.getHullSize().compareTo(ShipAPI.HullSize.CRUISER) >= 0);
  }
}
