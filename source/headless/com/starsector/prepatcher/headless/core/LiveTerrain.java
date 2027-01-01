package com.starsector.prepatcher.headless.core;

import java.util.IdentityHashMap;
import java.util.function.IntUnaryOperator;

/** One live battle. Retain only the asteroids drawn last time, even if a publication was dropped. */
public final class LiveTerrain {
  private static final ScopedValue<LiveTerrain> CURRENT = ScopedValue.newInstance();
  private IdentityHashMap<Object, Integer> last = new IdentityHashMap<>(), now = new IdentityHashMap<>();
  private int next;
  private int[] keys;

  public <T, X extends Throwable> T capture(ScopedValue.CallableOp<T, X> read) throws X {
    keys = null;
    T result = ScopedValue.where(CURRENT, this).call(read);
    last.clear();
    var free = last;
    last = now;
    now = free;
    return result;
  }

  static LiveTerrain begin(int size) {
    if (!CURRENT.isBound()) return null;
    var tracker = CURRENT.get();
    tracker.keys = new int[size];
    return tracker;
  }

  void visible(Object rock, int index) {
    Integer id = last.get(rock);
    if (id == null) id = next = Math.incrementExact(next);
    now.put(rock, id);
    keys[index] = id;
  }

  // The sender receives just this frame's primitive array, never the tracker or live objects.
  public IntUnaryOperator keys() {
    var frame = keys;
    return i -> frame != null && i < frame.length ? frame[i] : 0;
  }
}
