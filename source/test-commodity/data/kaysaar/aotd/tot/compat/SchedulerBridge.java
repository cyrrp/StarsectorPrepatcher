package data.kaysaar.aotd.tot.compat;

import java.util.function.Consumer;

/** Only this fixture JVM sees the fork-shaped stubs. The javaagent must link the actual calls. */
public final class SchedulerBridge {
  public static final int BRIDGE_SCHEMA = 11;
  public static final String BRIDGE_MARKER = "AOTD_SCHEDULER_BRIDGE_V11";

  public enum State { UNAVAILABLE, ACTIVE }

  public static State initialize() { return State.UNAVAILABLE; }
  public static State activateFromPrepatcher(long mask) {
    return mask == PrepatcherContract.PRODUCTION_CAPABILITIES ? State.ACTIVE : State.UNAVAILABLE;
  }
  public static Consumer<Object> deliverySignalConsumer() { return ignored -> {}; }
  public static Runnable economyRestoreCompleteSignal() { return () -> {}; }
  public static void acceptMarketMutation(Object market, int reason, long domains, long generation) {}
  public static long getDeliveredMarketGeneration(Object market) { return 0L; }
  public static long getLastMarketDeliverySequence(Object market) { return 0L; }
  public static float getLastMarketDeliveredAmount(Object market) { return 0f; }
  public static long getMarketStructuralGeneration(Object market) { return 0L; }
  public static long beforeMarketMutation(Object market, int reason) { return 0L; }
  public static void afterMarketMutation(long token, Object market, int reason, long domains) {}
  public static void publishRuntimeEpoch(long campaign, long economy) {}
  public static long getRuntimeCapabilities() { return 0L; }
  public static long beforeGlobalBoundary(int phase, boolean mutation) { return 0L; }
  public static void afterGlobalBoundary(long token, long domains) {}
  public static void setCommodityTemporalWorkActive(Object stat, boolean active) {}
}
