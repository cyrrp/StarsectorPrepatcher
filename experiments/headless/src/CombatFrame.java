package com.starsector.prepatcher.headless;

import java.util.List;
import java.util.Objects;

/**
 * A committed state and all signals emitted since the preceding tick. No engine references.
 * A consumer can keep the entire frame on another thread, including after a session closes.
 */
public record CombatFrame(CombatView view, long fingerprint, List<Signal> events) {
  public CombatFrame {
    Objects.requireNonNull(view);
    events = List.copyOf(events);
  }

  /** The archive and live readers share the value, including its original per-source seed. */
  public record Signal(int ordinal, long seed, CombatEvent payload) {
    public Signal {
      Objects.requireNonNull(payload);
    }
    public int source() {
      return payload.source();
    }
  }
}
