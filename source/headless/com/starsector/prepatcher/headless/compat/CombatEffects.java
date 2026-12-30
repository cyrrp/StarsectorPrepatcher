package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.combat.*;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatEvent.Effect;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.CombatSeeds;
import java.util.IdentityHashMap;
import java.util.Random;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;

/** One instance per combat. All game objects are confined to the simulation thread. */
public final class CombatEffects extends CombatRegistry {
  public static final int TRAIL = Effect.TRAIL, JET = Effect.JET, IMPACT = Effect.IMPACT;

  /** Optional synchronous accounting of raw Stinger draws, before scaling or narrowing. */
  @FunctionalInterface
  public interface StingerDraw {
    int CHANCE = 1, DAMAGE = 2, DAMAGE_TYPE = 3;
    void record(long mount, int kind, long bits);
  }

  private record Streams(long mount, Random chance, Random damage) {
  }
  private final CombatSeeds seeds;
  private final StingerDraw draws;
  private final IdentityHashMap<WeaponAPI, Streams> weapons = new IdentityHashMap<>();
  private final IdentityHashMap<ShipAPI, Streams> scripted = new IdentityHashMap<>();
  private Consumer<Effect> sink;

  public static CombatEffects open(CombatSeeds seeds) {
    return open(seeds, null);
  }

  public static CombatEffects open(CombatSeeds seeds, StingerDraw draws) {
    return activate(new CombatEffects(seeds, draws));
  }

  private CombatEffects(CombatSeeds seeds, StingerDraw draws) {
    this.seeds = seeds;
    this.draws = draws;
  }

  @Override
  protected void onRegistered(ShipAPI ship) {
    MagicMotion.register(ship);
  }

  @Override
  protected void beforeStep(CombatEngineAPI engine) {
    DelayedDamage.beforeStep(engine);
  }

  @Override
  protected void afterAdvance(CombatEngineAPI engine) throws ReflectiveOperationException {
    DivisionWaves.afterAdvance(engine);
    MagicMotion.afterAdvance(engine);
    TemplarCooldown.afterAdvance(engine);
  }

  private Streams streams(DamagingProjectileAPI shot) {
    requireActive();
    var weapon = shot.getWeapon();
    var ship = shot.getSource();
    if (weapon == null) {
      // Scripted shots without a mount have one explicit stream per source.
      var stream = scripted.get(ship);
      if (stream == null) {
        stream = create((long) id(ship) << 32);
        scripted.put(ship, stream);
      }
      return stream;
    }
    var stream = weapons.get(weapon);
    if (stream != null) return stream;
    var owner = weapon.getShip();
    if (owner == null) owner = ship;
    if (owner == null) throw new IllegalStateException("Stinger has a weapon without a ship");
    var list = owner.getAllWeapons();
    for (int i = 0; i < list.size(); i++) {
      if (list.get(i) != weapon) continue;
      stream = create(((long) id(owner) << 32) | (i + 1L));
      weapons.put(weapon, stream);
      return stream;
    }
    throw new IllegalStateException("Stinger mount missing from ship");
  }

  private Streams create(long mount) {
    return new Streams(mount, seeds.chance(mount), seeds.damage(mount));
  }

  private double chance(DamagingProjectileAPI shot, int kind) {
    var stream = streams(shot);
    double roll = stream.chance.nextDouble();
    if (draws != null) draws.record(stream.mount, kind, Double.doubleToRawLongBits(roll));
    return roll;
  }

  public static double chance(DamagingProjectileAPI shot) {
    return current(CombatEffects.class).chance(shot, StingerDraw.CHANCE);
  }

  /** Stinger narrows this roll to float before indexing its one-element ENERGY array.
   * A double below 1 can round to 1f. Keep both draws and bound only the index roll. */
  public static double damageTypeRoll(DamagingProjectileAPI shot) {
    double roll = current(CombatEffects.class).chance(shot, StingerDraw.DAMAGE_TYPE);
    return (float) roll == 1f ? Math.nextDown(1f) : roll;
  }

  public static float damage(float from, float to, DamagingProjectileAPI shot) {
    var battle = current(CombatEffects.class);
    var stream = battle.streams(shot);
    float roll = stream.damage.nextFloat();
    if (battle.draws != null)
      battle.draws.record(stream.mount, StingerDraw.DAMAGE, Integer.toUnsignedLong(Float.floatToRawIntBits(roll)));
    return roll * (to - from) + from;
  }

  public void observe(Consumer<Effect> sink) {
    requireActive();
    this.sink = sink;
  }

  @Override
  protected void onObservation(Consumer<CombatEvent> events) {
    SplinterEvents.identifyWith(events == null ? null : this::id);
    SplinterEvents.observe(events == null ? null : events::accept);
    MagicEvents.observe(events == null ? null : events::accept);
    observe(events == null ? null : events::accept);
  }

  public static void trail(ShipAPI ship, float level) {
    emit(TRAIL, ship, level, 0, null, null);
  }

  public static void jet(ShipAPI ship, float level, float angle) {
    emit(JET, ship, level, angle, null, null);
  }

  public static void hit(DamagingProjectileAPI shot, CombatEntityAPI target, Vector2f point) {
    emit(IMPACT, target, 0, 0, shot, point);
  }

  private static void emit(int kind, CombatEntityAPI entity, float level, float heading, DamagingProjectileAPI shot,
      Vector2f hit) {
    var battle = current(CombatEffects.class);
    if (battle.sink == null) return;
    int source = entity instanceof ShipAPI ship ? battle.knownId(ship) : 0;
    var pos = entity.getLocation();
    var vel = entity.getVelocity();
    var speed = shot == null ? null : shot.getVelocity();
    battle.sink.accept(new Effect(kind, source, pos.x, pos.y, vel.x, vel.y, entity.getFacing(),
        entity.getCollisionRadius(), level, heading, hit == null ? 0 : hit.x, hit == null ? 0 : hit.y,
        speed == null ? 0 : speed.x, speed == null ? 0 : speed.y, shot == null ? 0 : shot.getFacing()));
  }

  @Override
  protected void onClose() {
    DelayedDamage.reset();
    MagicMotion.reset();
    sink = null;
    weapons.clear();
    scripted.clear();
  }
}
