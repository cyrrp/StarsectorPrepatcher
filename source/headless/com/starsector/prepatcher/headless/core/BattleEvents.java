package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.CombatEvent;
import java.util.ArrayList;
import java.util.List;

/** One subscribed battle. Only value objects cross the tick boundary. */
public final class BattleEvents implements AutoCloseable {
  private final CombatRegistry registry;
  private final Runnable stop = this::close;
  private final ArrayList<CombatEvent> pending = new ArrayList<>();

  public BattleEvents(CombatRegistry registry) {
    registry.requireActive();
    if (registry.stopRecording != null) throw new IllegalStateException("Duplicate event recorder");
    this.registry = registry;
    registry.onObservation(this::add);
    DebrisEvents.observe(this::add);
    ArcGeometry.recording(true);
    registry.stopRecording = stop;
  }

  /** Also used when a diagnostic temporarily intercepts a hit. */
  public void add(CombatEvent event) {
    check();
    pending.add(event);
  }

  private void check() {
    registry.requireActive();
    if (registry.stopRecording != stop) throw new IllegalStateException("Inactive event recorder");
  }

  /** Geometry producers resolve live anchors at the end of the tick, in this order. */
  public List<CombatEvent> finishTick() {
    check();
    ContrailEvents.drain(pending::add);
    ArcGeometry.drain(pending::add);
    var events = List.copyOf(pending);
    pending.clear();
    return events;
  }

  @Override
  public void close() {
    check();
    registry.stopRecording = null;
    DebrisEvents.observe(null);
    ArcGeometry.recording(false);
    pending.clear();
    registry.onObservation(null);
  }
}
