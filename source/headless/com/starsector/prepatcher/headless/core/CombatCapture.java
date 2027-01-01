package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.combat.entities.BattleObjective;
import com.fs.starfarer.combat.entities.terrain.Asteroid;
import com.starsector.prepatcher.headless.CombatView.*;
import com.starsector.prepatcher.headless.CombatView;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;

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

  // Pose readers need only the API. Resolve RC10's concrete fields on the first terrain capture.
  private static final class Objective {
    private static final VarHandle SPRITE = field("sprite"), TIME = field("capTime"),
        PROGRESS = field("capProgress"), FLASH = field("flashFader");

    private static VarHandle field(String name) {
      try {
        return MethodHandles.privateLookupIn(BattleObjective.class, MethodHandles.lookup())
            .unreflectVarHandle(BattleObjective.class.getDeclaredField(name));
      } catch (ReflectiveOperationException e) {
        throw new ExceptionInInitializerError(e);
      }
    }
  }

  // RC10's BELOW_SHIPS_LAYER precedes ASTEROIDS_LAYER. The local camera culls both.
  static List<OverlaySprite> terrain(CombatEngineAPI engine) {
    var objectives = engine.getObjectives();
    var rocks = engine.getAsteroids();
    if (objectives.isEmpty() && rocks.isEmpty()) return List.of();
    var result = new ArrayList<OverlaySprite>(objectives.size() + rocks.size());
    for (var objective : objectives) {
      if (objective.getClass() != BattleObjective.class) continue;
      var sprite = (Sprite) Objective.SPRITE.get(objective);
      if (sprite == null || sprite.getClass() != Sprite.class) continue;
      // BattleObjective.render sets alpha immediately before each draw. Do not mutate the source sprite.
      float progress = (float) Objective.PROGRESS.get(objective) / (float) Objective.TIME.get(objective);
      float alpha = .25f + .75f * (progress * .75f);
      float flash = ((Fader) Objective.FLASH.get(objective)).getBrightness();
      centered(result, sprite, objective.getLocation(), sprite.getAngle(), alpha, flash);
    }
    var tracker = LiveTerrain.begin(result.size() + rocks.size());
    for (var entity : rocks) {
      if (entity.getClass() != Asteroid.class) continue;
      var sprite = ((Asteroid) entity).getSprite();
      if (sprite == null || sprite.getClass() != Sprite.class) continue;
      // Asteroid.render sets the sprite angle just before renderAtCenter.
      int index = result.size();
      centered(result, sprite, entity.getLocation(), entity.getFacing(), sprite.getAlphaMult(), 0);
      if (tracker != null && result.size() != index) tracker.visible(entity, index);
    }
    return result;
  }

  private static void centered(List<OverlaySprite> result, Sprite sprite, Vector2f p, float angle,
      float opacity, float flash) {
    if (sprite.getTexture() == null) return;
    int id = sprite.getTexture().getTextureID(), blend = sprite.getBlendDest();
    if (id <= 0 || sprite.getBlendSrc() != 770 || (blend != 1 && blend != 771)) return;
    float w = sprite.getWidth(), h = sprite.getHeight();
    var color = sprite.getColor();
    if (!(w > 0 && h > 0) || color == null || color.getClass() != java.awt.Color.class) return;
    int alpha = (int) (color.getAlpha() * Math.clamp(opacity, 0, 1));
    if (alpha == 0) return;
    var surface = new Surface(id, w, h, w * .5f, h * .5f,
        sprite.getTexX(), sprite.getTexY(), sprite.getTexWidth(), sprite.getTexHeight());
    int rgb = color.getRGB() & 0xffffff;
    result.add(new OverlaySprite(alpha << 24 | rgb, blend == 1, p.x, p.y, angle, surface));
    if (flash > 0) {
      int glow = (int) (color.getAlpha() * (flash * opacity));
      if (glow > 0) result.add(new OverlaySprite(glow << 24 | rgb, true, p.x, p.y, angle, surface));
    }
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
