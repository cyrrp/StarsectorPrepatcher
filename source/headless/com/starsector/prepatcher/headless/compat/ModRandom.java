package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import java.util.Random;

/** One combat with the additional random channels used by mod scripts. */
public class ModRandom extends CombatRandom {
  public enum Domain {
    ENGINE, AI, WEAPON, TIMER, PICKER, RENDER, MOD, MOD_AI, MOD_WEAPON, MOD_FX, CHATTER, ARC, SMOKE, DESTRUCTION, LAZY, TRACKER, VENT, STEERING, ID, TRAIL, OVERLOAD, SPLINTER_ARC, SPLINTER_MUZZLE, MINE, SHARD, SIGN, SHIP_EXPLOSION, STAKE_ARC, SHARD_FX, RIFT_OFFSET, HULL_SPLIT, ARC_ENDPOINT, ARC_GEOMETRY, EXCELSIOR_TARGET, JADEITE_SLIP, JADEITE_STONE, JADEITE_CHARGE, JADEITE_PLATING, JADEITE_ARMOR, JADEITE_FIRE, FDS_QUANTUM, BOMB_DRIFT, ENGINE_GLOW, DEU_RING, DAMAGE_LIGHT, DRONE_IMPACT
  }

  private IntervalUtil queueClock;
  protected int surroundWarheads;
  protected long surroundDigest;
  protected long stingerDraws, stingerDigest;
  private ModRandomVisuals visuals;

  protected ModRandom(long seed) {
    super(seed, Domain.class);
  }

  public static void start(long seed) {
    begin(new ModRandom(seed));
  }

  private static ModRandom requireOwner() {
    return (ModRandom) owner();
  }

  // Stinger owns separate per-mount generators. Keep their history here across CombatEffects.close(),
  // including the independent pre-tick fixtures and any accidental draw while other hooks are paused.
  public static void stingerDraw(long mount, int kind, long bits) {
    var battle = requireOwner();
    long digest = SimulationRandomStream.mix(battle.stingerDigest + mount);
    digest = SimulationRandomStream.mix(digest + kind);
    battle.stingerDigest = SimulationRandomStream.mix(digest + bits);
    battle.stingerDraws++;
  }

  @Override
  protected long digest() {
    long result = super.digest();
    if (surroundWarheads != 0) result ^= SimulationRandomStream.mix(surroundDigest + surroundWarheads);
    if (stingerDraws != 0) result ^= SimulationRandomStream.mix(stingerDigest + stingerDraws);
    return result;
  }

  // RC10 missiles have no ship id. Number only Farsight Proliferation AI creations.
  // The mod stores the key in missileId, including for all subsequent target changes.
  public static int surroundMissile(Object missile, ShipAPI source) {
    if (!active()) return missile.hashCode();
    var battle = requireOwner();
    var id = source == null ? null : source.getId();
    long owner = id == null || id.isEmpty() ? battle.seed : id.hashCode();
    int key = (int) SimulationRandomStream.mix(owner ^ ((long) ++battle.surroundWarheads << 32));
    battle.surroundDigest = Long.rotateLeft(battle.surroundDigest, 19) ^ Integer.toUnsignedLong(key);
    return key;
  }

  public static int surroundTarget(Object target) {
    if (active() && target instanceof ShipAPI ship) {
      var id = ship.getId();
      if (id != null && !id.isEmpty()) return id.hashCode();
    }
    return target.hashCode();
  }

  static ModRandomVisuals visuals() {
    var battle = requireOwner();
    if (battle.visuals == null) battle.visuals = new ModRandomVisuals(battle.seed);
    return battle.visuals;
  }

  /** ARC creates a static timer while the plug-in repository loads, before the battle has a seed.
   * Keep its range and cadence, but give this battle its own first and subsequent intervals. */
  public static IntervalUtil queueClock(IntervalUtil original) {
    if (!active()) return original;
    var battle = requireOwner();
    if (battle.queueClock == null) battle.queueClock = battle.newQueueClock(original);
    return battle.queueClock;
  }

  protected IntervalUtil newQueueClock(IntervalUtil original) {
    return new IntervalUtil(original.getMinInterval(), original.getMaxInterval());
  }

  // Hydrofoil initializes its static coordinate tables on first use. All ten have
  // distinct parameters. The load order and tick must not consume a gameplay seed.
  public static long hydrofoilCoords(int length, float minRadius, float minSize, float regionSize, float delayMult) {
    long key = SimulationRandomStream.mix(requireOwner().seed ^ 0x485944524f474658L); // HYDROGFX
    key = SimulationRandomStream.mix(key + length);
    key = SimulationRandomStream.mix(key + Float.floatToRawIntBits(minRadius));
    key = SimulationRandomStream.mix(key + Float.floatToRawIntBits(minSize));
    key = SimulationRandomStream.mix(key + Float.floatToRawIntBits(regionSize));
    return SimulationRandomStream.mix(key + Float.floatToRawIntBits(delayMult));
  }

  // Static defaults survive every battle. Only objects from plain new Random() are registered.
  private static final java.util.concurrent.CopyOnWriteArrayList<Random> defaults =
      new java.util.concurrent.CopyOnWriteArrayList<>();

  public static void registerDefault(Random original) {
    defaults.addIfAbsent(original);
  }

  public static Random battleSource(Random original, int slot) {
    // Exact type first. Never call a mod's equals() or replace its own Random subclass.
    return active() && original != null && original.getClass() == Random.class && defaults.contains(original)
        ? stream(slot) : original;
  }

  public static Random lazy(Random original, int slot) {
    return active() && original != null ? stream(slot) : original;
  }

  public static int excelsiorTarget(Random original, int bound) {
    return lazy(original, Domain.EXCELSIOR_TARGET.ordinal()).nextInt(bound);
  }
}
