package com.starsector.prepatcher.headless.compat;

/** Preserve the CLI installation summaries without logging from the standalone host. */
public final class DamageProbe {
  private DamageProbe() {}

  public static void splinter() {
    if (DamageTrackers.SPLINTER.check()) System.out.println("[Probe] Vayra splinters advanced in simulation");
  }

  public static void trackers() {
    if (StakeTick.INSTANCE.check()) System.out.println("[Probe] Delayed damage on combat tick " + StakeTick.TARGET);
    if (VeritasTick.INSTANCE.check()) System.out.println("[Probe] Delayed damage on combat tick " + VeritasTick.TARGET);
  }
}
