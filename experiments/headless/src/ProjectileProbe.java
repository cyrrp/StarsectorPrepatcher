package com.starsector.prepatcher.headless.compat;

import java.lang.instrument.Instrumentation;

/** Keep installation messages and per-battle counts in the diagnostics runner. */
public final class ProjectileProbe extends ProjectileScan {
  public static void register(Instrumentation inst) {
    register(inst, new ProjectileProbe());
  }

  @Override
  void record(String name, String unknownHash) {
    if (unknownHash == null) System.out.println("[ProjectileScan] installed " + name);
    else System.out.printf("[ProjectileScan] unchanged %s unknown bytes %s%n", name, unknownHash);
  }

  @Override
  Stats counters() {
    return new Stats();
  }

  @Override
  void report(Stats scan) {
    System.out.printf("[ProjectileScan] calls=%d skipped=%d rowsSkipped=%d scans=%d unsupported=%d missiles=%d%n",
        scan.calls, scan.skipped, scan.rowsSkipped, scan.scans, scan.unsupported, scan.missileReads);
  }
}
