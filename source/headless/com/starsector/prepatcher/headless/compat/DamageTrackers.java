package com.starsector.prepatcher.headless.compat;

import java.lang.instrument.Instrumentation;

/** Install the timer moves before Prepatcher and the combat RNG hooks. */
public final class DamageTrackers {
  static final SplinterTick SPLINTER = new SplinterTick();

  private DamageTrackers() {}

  public static void register(Instrumentation inst) {
    inst.addTransformer(SPLINTER);
    inst.addTransformer(StakeTick.INSTANCE);
    inst.addTransformer(VeritasTick.INSTANCE);
  }

  public static void check() {
    SPLINTER.check();
    StakeTick.INSTANCE.check();
    VeritasTick.INSTANCE.check();
  }
}
