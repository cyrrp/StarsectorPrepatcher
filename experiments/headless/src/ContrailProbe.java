package com.starsector.prepatcher.headless.core;

import java.lang.instrument.Instrumentation;

/** CLI selection and counts, including samples rejected by the ownership check. */
public final class ContrailProbe implements ContrailEvents.Probe {
  private long points;

  private ContrailProbe() {}

  public static void register(Instrumentation instrumentation) {
    if (!"engine".equals(System.getProperty("contrails", "engine"))) ContrailEvents.register(instrumentation);
  }

  public static void begin(String mode, boolean record) {
    if (mode.equals("engine")) return;
    if (!(mode.equals("trace") || mode.equals("defer"))) throw new IllegalStateException("Invalid contrail session");
    ContrailEvents.begin(mode.equals("defer"), record, new ContrailProbe());
  }

  @Override
  public void sample() {
    points++;
  }

  @Override
  public void report(boolean deferred, int sources) {
    System.out.printf("[Probe] contrails deferred=%s sources=%d samples=%d%n", deferred, sources, points);
  }
}
