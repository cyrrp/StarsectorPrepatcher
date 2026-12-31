package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.SimulationRandomStream;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/** RC10 battle streams. Start before mission construction, mark deployment and finish on the same thread. */
public class CombatRandom {
  public enum Domain {
    ENGINE, AI, WEAPON, TIMER, PICKER, RENDER, ID, MINE, SHARD, SIGN, SHIP_EXPLOSION, SHARD_FX,
    RIFT_OFFSET, HULL_SPLIT, ARC_ENDPOINT, ARC_GEOMETRY, BOMB_DRIFT, ENGINE_GLOW, DAMAGE_LIGHT, DRONE_IMPACT
  }

  private static final String[] KINDS = {"", ".seed", ".shuffle"};
  private static volatile CombatRandom current;
  private final Thread owner = Thread.currentThread();
  private final Enum<?>[] domains;
  private final int engine, glow, id, split;
  private int suspended;
  private boolean deployed, deferArcs;
  protected final long seed;
  protected final SimulationRandomStream[] streams;

  /** A host with additional channels supplies its complete enum, in the order used by its injected calls. */
  protected <D extends Enum<D>> CombatRandom(long seed, Class<D> channels) {
    this.seed = seed;
    domains = channels.getEnumConstants();
    // Names determine the random sequence. Slot numbers are local to the installed adapter.
    engine = Enum.valueOf(channels, Domain.ENGINE.name()).ordinal();
    glow = Enum.valueOf(channels, Domain.ENGINE_GLOW.name()).ordinal();
    id = Enum.valueOf(channels, Domain.ID.name()).ordinal();
    split = Enum.valueOf(channels, Domain.HULL_SPLIT.name()).ordinal();
    streams = new SimulationRandomStream[domains.length * KINDS.length];
    for (int i = 0; i < streams.length; i++) streams[i] = SimulationRandomStream.named(seed, name(i));
  }

  protected final String name(int index) {
    return domains[index % domains.length].name() + KINDS[index / domains.length];
  }

  public static void start(long seed) {
    begin(new CombatRandom(seed, Domain.class));
  }

  protected static synchronized void begin(CombatRandom battle) {
    if (current != null) throw new IllegalStateException("A simulation is already active");
    if (battle.owner != Thread.currentThread()) throw new IllegalStateException("Wrong simulation thread");
    current = battle;
  }

  protected static CombatRandom local() {
    var battle = current;
    return battle != null && battle.owner == Thread.currentThread() ? battle : null;
  }

  protected static CombatRandom owner() {
    var battle = local();
    if (battle == null) throw new IllegalStateException("No simulation on this thread");
    return battle;
  }

  public static boolean active() {
    var battle = local();
    return battle != null && battle.suspended == 0;
  }

  /** Select before deployment. This battle still advances arc lifetime, flicker and damage. */
  public static void deferArcs() {
    owner().deferArcs = true;
  }

  public static boolean buildArc() {
    var battle = local();
    return battle == null || battle.suspended != 0 || !battle.deferArcs;
  }

  public static void pause() {
    owner().suspended++;
  }

  public static void resume() {
    var battle = owner();
    if (battle.suspended == 0) throw new IllegalStateException("Unbalanced simulation resume");
    battle.suspended--;
  }

  public static void deployed() {
    owner().deployed = true;
  }

  public static synchronized void finish() {
    var battle = owner();
    current = null;
    if (battle.suspended != 0) throw new IllegalStateException("Simulation left paused");
  }

  public static long fingerprint() {
    return owner().digest();
  }

  /** Hosts can mix counters for draws that depend on a particular mount or projectile. */
  protected long digest() {
    long result = SimulationRandomStream.mix(seed);
    for (var stream : streams)
      if (stream.calls() != 0) result ^= SimulationRandomStream.mix(stream.digest() + stream.calls());
    return result;
  }

  public static Random stream(int slot) {
    return owner().streams[slot];
  }

  public static double draw(int slot) {
    var battle = local();
    return battle == null || battle.suspended != 0 ? Math.random() : battle.streams[slot].nextDouble();
  }

  public static long nextSeed(int slot) {
    var battle = owner();
    return battle.streams[battle.domains.length + slot].nextLong();
  }

  public static void shuffle(List<?> list, int slot) {
    var battle = local();
    if (battle == null || battle.suspended != 0) Collections.shuffle(list);
    else Collections.shuffle(list, battle.streams[2 * battle.domains.length + slot]);
  }

  // The original Misc.genRandomSeed() must run first, including its seedUniquifier update.
  public static long gameSeed(long original, int slot) {
    return active() ? nextSeed(slot) : original;
  }

  // Only the UUID fallback inside Misc.genUID().
  public static UUID gameId() {
    var battle = local();
    return battle == null || battle.suspended != 0 ? UUID.randomUUID() : battle.streams[battle.id].entityId();
  }

  public static Random splitSource(Random original) {
    var battle = local();
    return battle == null || battle.suspended != 0 ? original : battle.streams[battle.split];
  }

  // A missile can first request its glow during rendering or advancement. Keep the setup
  // sequence, then isolate that lazy draw from weapon timers and the EMP decal timer.
  protected static int glowSlot() {
    var battle = owner();
    return battle.deployed ? battle.glow : battle.engine;
  }

  public static double engineGlowPhase() {
    return active() ? draw(glowSlot()) : Math.random();
  }
}
