package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Sprite;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.combat.entities.terrain.Asteroid;
import com.starsector.prepatcher.headless.CombatView.*;
import com.starsector.prepatcher.headless.CombatView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Owner-thread reader. No references to live game objects are present in its public result. */
final class CombatCapture {
  private final CombatRegistry registry;
  private final boolean textures;
  private final Map<Integer, Asset> assets = new HashMap<>();
  private IdentityHashMap<Object, Long> previous = new IdentityHashMap<>();
  private IdentityHashMap<Object, Long> current = new IdentityHashMap<>();
  private long next = 1;
  private CombatView latest;

  CombatCapture(CombatRegistry registry, boolean textures) {
    this.registry = registry;
    this.textures = textures;
  }

  private long transientId(Object object) {
    Long id = previous.get(object);
    if (id == null) id = next++;
    current.put(object, id);
    return id;
  }

  private Ship ship(ShipAPI ship) {
    int id = registry.id(ship);
    Asset asset = assets.get(id);
    var sprite = textures || asset == null ? ship.getSpriteAPI() : null;
    if (asset == null) {
      asset = sprite == null ? new Asset(null, 0, 0, 0, 0) : new Asset(ship.getHullSpec().getSpriteName(),
          sprite.getWidth(), sprite.getHeight(), sprite.getCenterX(), sprite.getCenterY());
      assets.put(id, asset);
    }
    Surface surface = null;
    if (textures) {
      surface = sprite == null ? Surface.EMPTY
          : new Surface(sprite.getTextureId(), sprite.getWidth(), sprite.getHeight(), sprite.getCenterX(),
              sprite.getCenterY(), sprite.getTexX(), sprite.getTexY(), sprite.getTexWidth(), sprite.getTexHeight());
    }
    var p = ship.getLocation();
    var v = ship.getVelocity();
    var s = ship.getShield();
    return new Ship(id, ship.getOwner(), ship.getHullSpec().getHullId(), asset, surface, p.x, p.y, v.x, v.y,
        ship.getFacing(), ship.getHitpoints(), ship.getCurrFlux(), ship.isPhased(), s != null && s.isOn(),
        s == null ? 0f : s.getFacing(), s == null ? 0f : s.getActiveArc(), s == null ? 0f : s.getRadius(),
        mounts(ship));
  }

  private static List<Mount> mounts(ShipAPI ship) {
    var weapons = ship.getAllWeapons();
    var result = new ArrayList<Mount>(weapons.size());
    for (var weapon : weapons) {
      var slot = weapon.getSlot();
      var pos = weapon.getLocation();
      result.add(new Mount(slot == null ? null : slot.getId(), weapon.getId(), pos.x, pos.y, weapon.getCurrAngle(),
          weapon.getChargeLevel(), weapon.getCooldownRemaining(), weapon.getAmmo(), weapon.isDisabled()));
    }
    return result;
  }

  private void shot(List<Shot> shots, DamagingProjectileAPI shot) {
    if (current.containsKey(shot)) return;
    var p = shot.getLocation();
    var v = shot.getVelocity();
    shots.add(new Shot(transientId(shot), shot instanceof MissileAPI, shot.getOwner(), shot.getProjectileSpecId(), p.x,
        p.y, v.x, v.y, shot.getFacing()));
  }

  List<ShotSprite> shotSprites(com.fs.starfarer.combat.CombatEngine engine, List<EngineJet> jets) {
    return ShotSprites.read(engine, latest, previous, registry, jets);
  }

  // Asteroid.render sets the sprite angle just before renderAtCenter. Read the
  // entity's facing without changing the sprite or culling against the host camera.
  static List<OverlaySprite> asteroids(CombatEngineAPI engine) {
    var rocks = engine.getAsteroids();
    if (rocks.isEmpty()) return List.of();
    var result = new ArrayList<OverlaySprite>(rocks.size());
    for (var entity : rocks) {
      if (entity.getClass() != Asteroid.class) continue;
      var sprite = ((Asteroid) entity).getSprite();
      if (sprite == null || sprite.getClass() != Sprite.class || sprite.getTexture() == null) continue;
      int id = sprite.getTexture().getTextureID(), blend = sprite.getBlendDest();
      if (id <= 0 || sprite.getBlendSrc() != 770 || (blend != 1 && blend != 771)) continue;
      float w = sprite.getWidth(), h = sprite.getHeight();
      var color = sprite.getColor();
      if (!(w > 0 && h > 0) || color == null || color.getClass() != java.awt.Color.class) continue;
      int alpha = (int) (color.getAlpha() * Math.clamp(sprite.getAlphaMult(), 0, 1));
      if (alpha == 0) continue;
      var surface = new Surface(id, w, h, w * .5f, h * .5f,
          sprite.getTexX(), sprite.getTexY(), sprite.getTexWidth(), sprite.getTexHeight());
      var p = entity.getLocation();
      result.add(new OverlaySprite(alpha << 24 | color.getRGB() & 0xffffff,
          blend == 1, p.x, p.y, entity.getFacing(), surface));
    }
    return result;
  }

  CombatView read(CombatEngineAPI engine, int tick) {
    registry.requireActive();
    if (latest != null) {
      if (tick == latest.tick()) return latest;
      if (tick < latest.tick()) throw new IllegalStateException("Cannot capture an earlier tick");
      // Object reuse across a gap cannot establish continuity. Never interpolate unrelated shots.
      if (tick != latest.tick() + 1) previous.clear();
    }
    current.clear();
    float elapsed = engine.getTotalElapsedTime(false);
    var ships = new ArrayList<Ship>();
    for (var ship : engine.getShips()) ships.add(ship(ship));
    var projectiles = engine.getProjectiles();
    var shots = new ArrayList<Shot>(projectiles.size());
    for (var projectile : projectiles) shot(shots, projectile);
    for (var missile : engine.getMissiles()) shot(shots, missile);
    var beams = new ArrayList<Beam>();
    for (var beam : engine.getBeams()) {
      var a = beam.getFrom();
      var b = beam.getTo();
      beams.add(new Beam(transientId(beam), a.x, a.y, b.x, b.y, beam.getWidth(), beam.getBrightness()));
    }
    latest = new CombatView(tick, elapsed, ships, shots, beams);
    previous.clear();
    var empty = previous;
    previous = current;
    current = empty;
    return latest;
  }
}
