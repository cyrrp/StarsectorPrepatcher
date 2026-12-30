package probe;

/** Shared by the loading progress thread, the render monitor and optional device diagnostics. */
public final class RunPhase {
  private RunPhase() {}
  public static volatile String current = "boot";
}
