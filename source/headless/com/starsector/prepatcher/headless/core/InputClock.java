package com.starsector.prepatcher.headless.core;

/** Milliseconds on the local combat input timeline. Independent of game speed and rendering. */
public final class InputClock {
  private static final ThreadLocal<InputClock> CURRENT = new ThreadLocal<>();
  // Zero means "never pressed" to QuickStrafe. Even the first input must be outside its window.
  private static final long ORIGIN = 86_400_000L;
  private final int rate;
  private int tick;

  private InputClock(int rate) {
    this.rate = rate;
  }

  /** Enter before setup: some mods initialize previous-press state in a constructor. */
  public static void begin(int ticksPerSecond) {
    if (ticksPerSecond <= 0) throw new IllegalArgumentException("Invalid input tick rate");
    if (CURRENT.get() != null) throw new IllegalStateException("Combat input clock already active");
    CURRENT.set(new InputClock(ticksPerSecond));
  }

  /** Publish the tick before applying its commands. Never accumulate rounded frame deltas. */
  public static void advance(int next) {
    var clock = CURRENT.get();
    if (clock == null || next != Math.incrementExact(clock.tick))
      throw new IllegalStateException("Missing or out-of-order input clock");
    clock.tick = next;
  }

  public static long millis() {
    var clock = CURRENT.get();
    return clock == null ? System.currentTimeMillis() : ORIGIN + clock.tick * 1000L / clock.rate;
  }

  public static void end() {
    if (CURRENT.get() == null) throw new IllegalStateException("No active combat input clock");
    CURRENT.remove();
  }
}
