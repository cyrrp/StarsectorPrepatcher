package com.fs.starfarer.api;

import static com.fs.starfarer.api.StarsectorPrepatcherHooks.*;
import static com.fs.starfarer.api.StarsectorPrepatcherScratch.campaignLifecycleReset;
import static com.fs.starfarer.api.StarsectorPrepatcherScratch.currentFrame;
import static com.fs.starfarer.api.StarsectorPrepatcherScratch.trimCurrentScratch;

import com.starsector.prepatcher.agent.PrepatcherConfig;
import java.util.*;

/** Runtime half of MapRenderEntityListTest, with direct access to the scratch lifecycle. */
public final class MapRenderListChecks {
  private static final Object A = new Object(), B = new Object();
  private static final ArrayList<Object> SOURCE = new ArrayList<>(Arrays.asList(A, null, A, B));

  public static void run(PrepatcherConfig enabled, PrepatcherConfig disabled) throws Exception {
    var previous = config;
    var clock = StarsectorPrepatcherCampaignCaches.NANO_CLOCK;
    try {
      campaignLifecycleReset();
      config = disabled;
      beginScratchScope();
      try {
        check(borrowRenderEntityList(SOURCE).getClass() == ArrayList.class, "disabled");
      } finally {
        endScratchScope();
      }
      config = enabled;
      check(borrowRenderEntityList(SOURCE).getClass() == ArrayList.class, "unscoped");
      StarsectorPrepatcherCampaignCaches.NANO_CLOCK = () -> 0L;
      copyAndReconcile();
      trimAndReset(enabled);
      check(!StarsectorPrepatcherScratch.hasOpenScope(), "leaked scope");
    } finally {
      campaignLifecycleReset();
      config = previous;
      StarsectorPrepatcherCampaignCaches.NANO_CLOCK = clock;
    }
  }

  private static void copyAndReconcile() throws Exception {
    var source = new ArrayList<>(SOURCE);
    var mod = new ModList();
    List<Object> list;
    beginScratchScope();
    try {
      ArrayList<?> legacy = borrowEntityList(source);
      check(legacy.getClass() == ArrayList.class && legacy.equals(source), "legacy ABI");
      check(borrowRenderEntityList(mod) == legacy && mod.calls == 1, "mod collection");
      list = borrowRenderEntityList(source);
      source.clear();
      check(list instanceof RandomAccess && list.getClass() != ArrayList.class && list.equals(SOURCE), "snapshot");
      check(list.addAll(mod) && mod.calls == 2 && !list.addAll(List.of()), "bulk append");
      var key = new String("equal");
      list.add(key);
      Object[] expected = {A, null, A, B, B, null, key};
      Object[] exported = list.toArray();
      Arrays.fill(exported, null);
      int i = 0;
      for (Object value : list) {
        check(value == expected[i] && list.get(i) == value, "order or reference");
        i++;
      }
      check(i == expected.length, "size");
      var icons = new LinkedHashMap<Object, Integer>();
      for (Object value : Arrays.asList(B, new Object(), new String("equal"), null, A)) icons.put(value, 1);
      check(retainAllFast(icons.keySet(), list, icons)
          && new ArrayList<>(icons.keySet()).equals(Arrays.asList(B, key, null, A)), "ordered equality");
      mod.failure = new IllegalStateException();
      try {
        list.addAll(mod);
        throw new AssertionError("missing exception");
      } catch (IllegalStateException failure) {
        check(failure == mod.failure && Arrays.equals(expected, list.toArray()), "callback failure");
      }
      var it = list.iterator();
      list.add(A);
      try {
        it.next();
        throw new AssertionError("stale iterator");
      } catch (ConcurrentModificationException expectedFailure) {}
    } finally {
      endScratchScope();
    }
    check(list.isEmpty() && Arrays.stream(storage(list)).allMatch(Objects::isNull), "retained entity");
  }

  private static void trimAndReset(PrepatcherConfig c) throws Exception {
    int limit = c.scratchTrimMaxListCapacity;
    long grace = c.scratchTrimGraceMs * 1_000_000L;
    var source = new ArrayList<>(Collections.nCopies(limit, A));
    var frame = currentFrame();
    beginScratchScope();
    var list = borrowRenderEntityList(source);
    Object[] data = storage(list);
    long before = frame.retainedListCapacityEstimate();
    check(list.size() == limit && data.length == limit, "copy capacity");
    endScratchScope();
    beginScratchScope();
    try {
      check(borrowRenderEntityList(SOURCE) == list && storage(list) == data, "warm reuse");
      list.addAll(source);
      list.add(B);
      check(list.get(limit + SOURCE.size()) == B && list.get(limit) == A, "growth");
      trimCurrentScratch(c, grace);
      check(currentFrame() == frame && frame.retainedListCapacityEstimate() - before == storage(list).length - limit,
          "active frame or capacity gauge");
      list.clear();
      list.add(B);
      retainAllFast(null, list, null);
      throw new AssertionError("missing reconciliation exception");
    } catch (NullPointerException expected) {
      check(list.size() == 1 && list.get(0) == B, "premature release");
    } finally {
      endScratchScope();
    }
    check(Arrays.stream(storage(list)).allMatch(Objects::isNull), "exceptional exit");
    trimCurrentScratch(c, grace - 1);
    check(currentFrame() == frame, "early trim");
    trimCurrentScratch(c, grace);
    check(currentFrame() != frame, "oversized append did not trim");

    beginScratchScope();
    try {
      var interrupted = borrowRenderEntityList(SOURCE);
      campaignLifecycleReset();
      var fresh = borrowRenderEntityList(source);
      check(interrupted != fresh && interrupted.equals(SOURCE) && fresh.equals(source), "generation isolation");
    } finally {
      endScratchScope();
    }
  }

  private static Object[] storage(List<?> list) throws Exception {
    var field = list.getClass().getDeclaredField("elements");
    field.setAccessible(true);
    return (Object[]) field.get(list);
  }

  private static final class ModList extends ArrayList<Object> {
    int calls;
    RuntimeException failure;
    @Override public int size() { throw new AssertionError("mod size"); }
    @Override public <T> T[] toArray(T[] dst) { throw new AssertionError("exposed buffer"); }
    @Override public Object[] toArray() {
      calls++;
      beginScratchScope();
      try {
        check(borrowRenderEntityList(SOURCE).equals(SOURCE), "nested scope");
      } finally {
        endScratchScope();
      }
      if (failure != null) throw failure;
      return new Object[]{B, null};
    }
  }

  private static void check(boolean ok, String detail) {
    if (!ok) throw new AssertionError(detail);
  }
}
