package com.starsector.prepatcher.headless;

import com.starsector.prepatcher.headless.CombatEvent.Effect;
import com.fs.starfarer.api.combat.*;
import org.lwjgl.util.vector.Vector2f;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

/** One instance per combat. All game objects are confined to the simulation thread. */
public final class CombatEffects implements AutoCloseable {
  private static volatile CombatEffects active;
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
  private final Thread owner = Thread.currentThread();
  private boolean claimed;
  private final IdentityHashMap<ShipAPI, Integer> ships = new IdentityHashMap<>();
  private final ArrayList<ShipAPI> registered = new ArrayList<>();
  private final IdentityHashMap<WeaponAPI, Streams> weapons = new IdentityHashMap<>();
  private final IdentityHashMap<ShipAPI, Streams> scripted = new IdentityHashMap<>();
  private Consumer<Effect> sink;

  public CombatEffects(CombatSeeds seeds) {
    this(seeds, null);
  }

  public CombatEffects(CombatSeeds seeds, StingerDraw draws) {
    this.seeds = seeds;
    this.draws = draws;
    synchronized (CombatEffects.class) {
      if (active != null) throw new IllegalStateException("Another combat is active");
      active = this;
    }
  }

  /** One authority for this battle, even if preparing it fails partway through. */
  void claim() {
    requireActive();
    if (claimed) throw new IllegalStateException("Combat session already claimed");
    claimed = true;
  }

  /** Registration runs even in a battle with no observer. IDs never come from the client. */
  public void register(List<ShipAPI> deployed) {
    requireActive();
    for (ShipAPI ship : deployed) registerShip(ship);
  }

  public static void added(ShipAPI ship) {
    var battle = active;
    if (battle == null) return;
    battle.requireActive();
    battle.registerShip(ship);
  }

  private int registerShip(ShipAPI ship) {
    if (ship == null) return 0;
    Integer value = ships.get(ship);
    if (value == null) {
      value = ships.size() + 1;
      ships.put(ship, value);
      registered.add(ship);
      MagicMotion.register(ship);
    }
    return value;
  }

  ShipAPI ship(int id) {
    if (id <= 0 || id > registered.size()) throw new IllegalArgumentException("Unknown ship " + id);
    return registered.get(id - 1);
  }

  void requireActive() {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Combat thread required");
    if (active != this) throw new IllegalStateException("Inactive combat");
  }

  /** Snapshot readers may only look up identities assigned by the authority. */
  public int id(ShipAPI ship) {
    requireActive();
    if (ship == null) return 0;
    var value = ships.get(ship);
    if (value == null) throw new IllegalStateException("Ship not registered by the simulation");
    return value;
  }

  /** A detached emitter may be obsolete or still pending deployment. Never assign an ID while observing. */
  public int knownId(ShipAPI ship) {
    requireActive();
    return ships.getOrDefault(ship, 0);
  }

  public static int registeredId(ShipAPI ship) {
    var battle = active;
    return battle == null ? 0 : battle.knownId(ship);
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
    return active.chance(shot, StingerDraw.CHANCE);
  }

  /** Stinger narrows this roll to float before indexing its one-element ENERGY array.
   * A double below 1 can round to 1f. Keep both draws and bound only the index roll. */
  public static double damageTypeRoll(DamagingProjectileAPI shot) {
    double roll = active.chance(shot, StingerDraw.DAMAGE_TYPE);
    return (float) roll == 1f ? Math.nextDown(1f) : roll;
  }

  public static float damage(float from, float to, DamagingProjectileAPI shot) {
    var battle = active;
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
    var battle = active;
    battle.requireActive();
    int source = entity instanceof ShipAPI ship ? battle.id(ship) : 0;
    if (battle.sink == null) return;
    var pos = entity.getLocation();
    var vel = entity.getVelocity();
    var speed = shot == null ? null : shot.getVelocity();
    battle.sink.accept(new Effect(kind, source, pos.x, pos.y, vel.x, vel.y, entity.getFacing(),
        entity.getCollisionRadius(), level, heading, hit == null ? 0 : hit.x, hit == null ? 0 : hit.y,
        speed == null ? 0 : speed.x, speed == null ? 0 : speed.y, shot == null ? 0 : shot.getFacing()));
  }

  @Override
  public void close() {
    requireActive();
    MagicMotion.reset();
    sink = null;
    ships.clear();
    registered.clear();
    weapons.clear();
    scripted.clear();
    active = null;
  }
}
