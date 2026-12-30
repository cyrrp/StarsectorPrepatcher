package org.lwjgl;
public final class Sys {
  // Audio capability probes may initialize AL. No input, window or audio hardware exists in this process.
  public static void initialize() {
    probe.Counts.hit("Sys.initialize");
  }
  public static long getTime() {
    probe.Counts.hit("Sys.getTime");
    return System.nanoTime() / 1000000L;
  }
  public static long getTimerResolution() {
    probe.Counts.hit("Sys.getTimerResolution");
    return 1000L;
  }
}
