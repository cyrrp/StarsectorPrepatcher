package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.state.AppDriver;
import com.fs.state.AppState;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Owns the RC10 singleton for one independent mission. Campaigns consume their own engagement results. */
public final class StandaloneBattle implements AutoCloseable {
  private static final String RESULT = "campaign battle result";
  private static volatile StandaloneBattle active;
  private final Thread owner = Thread.currentThread();
  private final AppDriver driver = AppDriver.getInstance();
  private final AppState previous = driver.getCurrentState();
  private final Consumer<CombatEngine> beforeInit;
  private final Runnable beforeDestroy;
  private boolean busy;
  private boolean prepared;
  private boolean input = true;

  private StandaloneBattle(Consumer<CombatEngine> beforeInit, Runnable beforeDestroy) {
    this.beforeInit = Objects.requireNonNull(beforeInit);
    this.beforeDestroy = Objects.requireNonNull(beforeDestroy);
    if (previous instanceof CampaignState || previous instanceof CombatState || driver.getSession().containsKey(RESULT))
      throw new IllegalStateException("Cannot replace an active game or pending campaign result");
    InputClock.begin(CombatSession.TICKS_PER_SECOND);
  }

  public static StandaloneBattle open() {
    return open(engine -> {}, () -> {});
  }

  /** Optional bindings for process-wide mod caches. Open before any combat plugin constructors. */
  public static synchronized StandaloneBattle open(Consumer<CombatEngine> beforeInit, Runnable beforeDestroy) {
    if (active != null) throw new IllegalStateException("Another mission is active");
    active = new StandaloneBattle(beforeInit, beforeDestroy);
    return active;
  }

  private void requireOwner() {
    if (Thread.currentThread() != owner || active != this || busy)
      throw new IllegalStateException("Active mission on the owning thread required");
  }

  /** Load once and initialize the logical UI. Call deploy on the returned mission before stepping. */
  public CombatMission prepare(int size, List<CombatMission.Placement> placements) throws ReflectiveOperationException {
    requireOwner();
    if (prepared || !input) throw new IllegalStateException("Mission already started or stopped");
    prepared = true;
    busy = true;
    try {
      var mission = CombatMission.load(size, placements);
      beforeInit.accept(mission.engine());
      CombatMission.initialize(mission.engine());
      return mission;
    } finally {
      busy = false;
    }
  }

  /** End the input timeline before optional post-battle callbacks. Otherwise close ends it. */
  public void finishInput() {
    requireOwner();
    endClock();
  }

  private void endClock() {
    if (input) {
      InputClock.end();
      input = false;
    }
  }

  private void restore() throws ReflectiveOperationException {
    try {
      driver.getSession().remove(RESULT);
      GameResources.restore(previous);
      beforeDestroy.run();
    } finally {
      CombatEngine.destroyInstance();
    }
  }

  @Override
  public void close() throws ReflectiveOperationException {
    requireOwner();
    busy = true;
    try {
      try {
        try {
          endClock();
        } finally {
          CombatMission.releaseFocus();
        }
      } finally {
        restore();
      }
      if (CombatEngine.hasInstance() || Global.getCombatEngine() != null || driver.getCurrentState() != previous)
        throw new IllegalStateException("Combat survived teardown");
    } finally {
      active = null;
    }
  }
}
