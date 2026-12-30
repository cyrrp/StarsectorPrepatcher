package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.CombatView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Collect events in arrival order for one battle, starting with the initial state at tick zero.
 * Only the creating thread may record or commit. Published frames can outlive the collector.
 */
public final class CombatSignals implements AutoCloseable {
  private final Thread owner = Thread.currentThread();
  private final CombatSeeds seeds;
  private final List<CombatFrame.Signal> events = new ArrayList<>();
  private final Map<Long, Integer> occurrences = new HashMap<>();
  private int tick;
  private boolean closed;

  public CombatSignals(CombatSeeds seeds) {
    this.seeds = Objects.requireNonNull(seeds);
  }

  private void checkOwner() {
    if (owner != Thread.currentThread() || closed) throw new IllegalStateException("Recording owner required");
  }

  /** Check the boundary before draining a producer's pending events. */
  public int nextTick() {
    checkOwner();
    return tick;
  }

  /** Ordinals count earlier events with the same source and code in this tick. */
  public void add(CombatEvent payload) {
    checkOwner();
    int source = payload.source();
    int kind = payload.code();
    long key = ((long) source << 32) | Integer.toUnsignedLong(kind);
    int serial = occurrences.merge(key, 1, Integer::sum) - 1;
    long seed = seeds.effectSeed(tick, source, kind, serial);
    events.add(new CombatFrame.Signal(serial, seed, payload));
  }

  /** Commit exactly the next tick, including ticks without events. A rejected view consumes nothing. */
  public CombatFrame commit(CombatView view, long fingerprint) {
    checkOwner();
    if (view.tick() != tick) throw new IllegalStateException("Out-of-order frame");
    var frame = new CombatFrame(view, fingerprint, events);
    events.clear();
    occurrences.clear();
    tick++;
    return frame;
  }

  /** Discard any events still waiting for a view. */
  @Override
  public void close() {
    checkOwner();
    closed = true;
    events.clear();
    occurrences.clear();
  }
}
