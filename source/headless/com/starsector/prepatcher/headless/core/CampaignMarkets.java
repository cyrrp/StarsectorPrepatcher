package com.starsector.prepatcher.headless.core;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Entry points exist only in the temporary agent built by source/headless/campaign/build.sh. */
final class CampaignMarkets {
  private final Method runGroup;
  private long extraTicks;
  private final long token;
  private final Number groups, ticks, fast, nested, failures, capture, inputs, full;
  private final long initialGroups, initialTicks, initialInputs, initialFull, initialFast, initialNested;

  private record Hooks(Method claim, Method run) {
  }

  private static Hooks hooks() throws ReflectiveOperationException {
    var type =
        Class.forName("com.fs.starfarer.api.StarsectorPrepatcherHooks", false, CampaignMarkets.class.getClassLoader());
    return new Hooks(type.getMethod("claimCampaignMarketGroups", Object.class),
        type.getMethod("runCampaignMarketGroup", long.class, int.class, Runnable.class));
  }

  // Check the private Prepatcher build before the host pays for asset and sector generation.
  static void requireHooks(Instrumentation inst) throws ReflectiveOperationException {
    try {
      Class.forName("com.fs.starfarer.api.StarsectorPrepatcherHooks$Campaign")
          .getMethod("start", Instrumentation.class).invoke(null, inst);
    } catch (ClassNotFoundException baseline) {
      // The unoptimized oracle only supplies the market scheduler.
    }
    // Enumerating the hook signatures can itself load stock submarket plugins.
    hooks();
  }

  CampaignMarkets(Object engine) throws ReflectiveOperationException {
    var hooks = hooks();
    runGroup = hooks.run();
    token = (long) hooks.claim().invoke(null, engine);
    groups = counter("RENDER_BATCHES");
    ticks = counter("SIMULATION_TICKS");
    fast = counter("FAST_FORWARD_TICKS");
    nested = counter("NESTED_TICKS");
    capture = counter("FRAME_CAPTURE_FAILURES");
    failures = counter("ADVANCE_FAILURES");
    inputs = counter("CALLS");
    full = counter("FULL_ADVANCES");
    initialGroups = groups.longValue();
    initialTicks = ticks.longValue();
    initialFast = fast.longValue();
    initialNested = nested.longValue();
    initialInputs = inputs.longValue();
    initialFull = full.longValue();
    check(0);
  }

  private static Number counter(String name) throws ReflectiveOperationException {
    var metrics = Class.forName("com.fs.starfarer.api.StarsectorPrepatcherMetrics");
    var field = metrics.getDeclaredField("MARKET_SCHEDULER_" + name);
    field.setAccessible(true);
    return (Number) field.get(null);
  }

  void advance(int step, Runnable advance) throws Exception {
    try {
      runGroup.invoke(null, token, 1, advance);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof Exception cause) throw cause;
      if (e.getCause() instanceof Error cause) throw cause;
      throw e;
    }
    check(step);
  }

  // RC10 closes its group on the last setFastForwardIteration(false) inside CampaignState.advance.
  // Each additional engine call in that group is a fast iteration, even if the sector is paused.
  void acceptFrame(int frame) {
    extraTicks = fast.longValue() - initialFast;
    check(frame);
  }

  void check(int step) {
    if (groups.longValue() - initialGroups != step || ticks.longValue() - initialTicks != step + extraTicks
        || fast.longValue() - initialFast != extraTicks || nested.longValue() != initialNested || capture.longValue() != 0
        || failures.longValue() != 0) {
      throw new IllegalStateException("Unexpected campaign counters after step " + step + " " + this + " nested="
          + (nested.longValue() - initialNested) + " captureFailures=" + capture + " advanceFailures=" + failures);
    }
  }

  long inputs() {
    return inputs.longValue() - initialInputs;
  }

  long deliveries() {
    return full.longValue() - initialFull;
  }

  long generation() {
    return token;
  }

  record Debt(long steps, long runs, long flushed, long errors) {
    static Debt read() throws ReflectiveOperationException {
      long failures = counter("STATE_FAILURES").longValue();
      var scheduler = Class.forName("com.fs.starfarer.api.StarsectorPrepatcherMarketScheduler");
      var snapshot = scheduler.getDeclaredMethod("marketSchedulerGaugeSnapshot");
      snapshot.setAccessible(true);
      Object value = snapshot.invoke(null);
      if (counter("STATE_FAILURES").longValue() != failures)
        throw new IllegalStateException("Could not inspect deferred market work");
      return new Debt(read(value, "pendingMarketStepsCurrent"), read(value, "pendingMarketRunsCurrent"),
          counter("SAVE_FLUSHES").longValue(), counter("SAVE_FLUSH_FAILURES").longValue());
    }

    private static long read(Object value, String name) throws ReflectiveOperationException {
      Method m = value.getClass().getDeclaredMethod(name);
      m.setAccessible(true);
      return (long) m.invoke(value);
    }

    void verify(Debt after) {
      if (after.steps != 0 || after.runs != 0 || after.errors != errors || after.flushed < flushed)
        throw new IllegalStateException("Incomplete market flush: " + this + " to " + after);
      System.out.printf("[SaveMarkets] steps=%d runs=%d flushed=%d pending=%d errors=%d%n", steps, runs,
          after.flushed - flushed, after.steps, after.errors - errors);
    }
  }

  String totals(int priorTicks, long priorInputs, long priorDeliveries) {
    return "generation=" + token + " groups=" + (priorTicks + groups.longValue() - initialGroups) + " ticks="
        + (priorTicks + ticks.longValue() - initialTicks) + " inputs=" + (priorInputs + inputs()) + " full="
        + (priorDeliveries + deliveries());
  }

  public String toString() {
    return totals(0, 0, 0);
  }
}
