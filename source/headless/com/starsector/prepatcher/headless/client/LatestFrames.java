package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatFrame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * One optional link per battle and consumer. The simulation owns publication and close.
 * The reader can poll at any cadence. A stalled reader retains at most capacity committed
 * snapshots here and cannot block the next tick. No rendering, game or archive calls.
 */
public final class LatestFrames implements AutoCloseable {
  /**
   * Advance effects through frames in order, then display latest(). Its signals already
   * occur in frames. The consumer may keep that state for redraws without replaying them.
   * After lostTicks > 0, break old trails. A point with an attached START can begin a new one.
   * previousElapsed is the clock immediately before the first retained tick, even after
   * overflow. Texture bindings belong to this battle's separately supplied resources.
   */
  public record Batch(List<CombatFrame> frames, long lostTicks, long lostSignals, float previousElapsed) {
    public Batch {
      frames = List.copyOf(frames);
      if (frames.isEmpty()) throw new IllegalArgumentException("Empty batch");
    }

    public CombatFrame latest() {
      return frames.getLast();
    }
  }

  private record Entry(CombatFrame frame, long signalsBefore, float previousElapsed) {
    int tick() {
      return frame.view().tick();
    }
    long signalsThrough() {
      return signalsBefore + frame.events().size();
    }
  }

  private final AtomicReferenceArray<Entry> slots;
  private final AtomicReference<Entry> newest = new AtomicReference<>();
  private final long owner = Thread.currentThread().threadId();
  private final AtomicLong reader = new AtomicLong();
  private volatile boolean closed;
  // The writer and reader each own their cursors. Use longs past the final int tick.
  private long nextTick, publishedSignals;
  private float elapsed;
  private long consumedTicks, consumedSignals;

  public LatestFrames(int capacity) {
    if (capacity < 1) throw new IllegalArgumentException("Positive frame capacity required");
    slots = new AtomicReferenceArray<>(capacity);
  }

  private void requireOwner() {
    if (owner != Thread.currentThread().threadId()) throw new IllegalStateException("Frame producer required");
  }

  private void requireReader() {
    long id = Thread.currentThread().threadId();
    if (reader.get() != id && !reader.compareAndSet(0, id))
      throw new IllegalStateException("Single frame reader required");
  }

  /** Publish the same immutable object as the optional archive, once per tick starting at zero. */
  public void publish(CombatFrame frame) {
    requireOwner();
    if (closed) throw new IllegalStateException("Stream closed");
    var entry = new Entry(frame, publishedSignals, elapsed);
    if (entry.tick() != nextTick) throw new IllegalArgumentException("Expected tick " + nextTick);
    nextTick++;
    publishedSignals = entry.signalsThrough();
    elapsed = frame.view().elapsed();
    slots.set(entry.tick() % slots.length(), entry);
    newest.set(entry);
  }

  /** Claim the newest available commit, or return null immediately if none is pending. */
  public Batch poll() {
    requireReader();
    if (newest.get() == null) return null;
    var end = newest.getAndSet(null);
    var frames = new ArrayList<CombatFrame>();
    var first = end;
    // A producer can lap this walk. Keep the claimed end even if its slot has
    // wrapped, and stop at the first missing predecessor. Never erase a newer entry.
    for (;;) {
      frames.add(first.frame());
      slots.compareAndSet(first.tick() % slots.length(), first, null);
      if (first.tick() == consumedTicks || frames.size() == slots.length()) break;
      int tick = first.tick() - 1;
      var prior = slots.get(tick % slots.length());
      if (prior == null || prior.tick() != tick) break;
      first = prior;
    }
    var batch = new Batch(frames.reversed(), first.tick() - consumedTicks, first.signalsBefore() - consumedSignals,
        first.previousElapsed());
    consumedTicks = end.tick() + 1L;
    consumedSignals = end.signalsThrough();
    return batch;
  }

  /** Reader-side end of stream. A close racing an empty poll preserves any final commit. */
  public boolean finished() {
    requireReader();
    return closed && newest.get() == null;
  }

  @Override
  public void close() {
    requireOwner();
    closed = true;
  }
}
