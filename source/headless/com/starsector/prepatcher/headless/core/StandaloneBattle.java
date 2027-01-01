package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.state.AppDriver;
import com.fs.state.AppState;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Owns the RC10 singleton for one title scene or independent mission. Campaigns consume their own engagement results. */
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
  private boolean seeded;
  private boolean trails;
  private CombatRegistry registry;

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
    CollisionQueries.mission(active.owner);
    return active;
  }

  private void requireOwner() {
    if (Thread.currentThread() != owner || active != this || busy)
      throw new IllegalStateException("Active mission on the owning thread required");
  }

  /** IDs for control commands, in placement order. Modules and reinforcements can have intervening IDs. */
  public record Deployment(CombatSession session, List<Integer> shipIds) {
    public Deployment {
      shipIds = List.copyOf(shipIds);
    }
  }

  /** Use the installed profile. Closing this scope also releases the registry and RNG. */
  public Deployment start(long seed, int size, List<CombatMission.Placement> placements)
      throws ReflectiveOperationException {
    return start(seed, size, placements, false);
  }

  /** Include sprite bindings only for views that request them. No capture is taken until a reader asks. */
  public Deployment start(long seed, int size, List<CombatMission.Placement> placements, boolean textureBindings)
      throws ReflectiveOperationException {
    return start(seed, size, placements, textureBindings, null);
  }

  /** Optional RC10 variant JSON for the first player ship. The buffer position is preserved. */
  public Deployment start(long seed, int size, List<CombatMission.Placement> placements, boolean textureBindings,
      ByteBuffer refit) throws ReflectiveOperationException {
    var events = begin(seed);
    var mission = prepare(size, placements, refit);
    var ships = mission.deploy();
    HeadlessAgent.checkDeployment();
    // Look up IDs before constructing the session. Its initial scan must not hide a missing registration hook.
    var ids = ships.stream().map(registry::id).toList();
    return new Deployment(new CombatSession(mission.engine(), registry, textureBindings, events), ids);
  }

  private BattleEvents begin(long seed) {
    requireOwner();
    if (prepared || seeded || !input) throw new IllegalStateException("Mission already started or stopped");
    HeadlessAgent.profile().startRandom(seed);
    seeded = true;
    registry = HeadlessAgent.profile().openRegistry(seed);
    var events = HeadlessAgent.recording() ? new BattleEvents(registry) : null;
    trails = HeadlessAgent.beginGeometry();
    return events;
  }

  /** Begin before constructing the menu. RC10 prepares the demonstration engine itself. */
  public TitleScene title(long seed) throws ClassNotFoundException {
    var events = begin(seed);
    // The title can close before its first ship spawns. Still verify the existing emitter hook on close.
    if (trails) Class.forName(ContrailEvents.EMITTER.replace('/', '.'), false, StandaloneBattle.class.getClassLoader());
    prepared = true;
    return new TitleScene(registry, events);
  }

  /** Accept the installed title screen's mission. Its opening deployment may still need player input. */
  public FleetMission mission(long seed, MissionSelection selection) throws ReflectiveOperationException {
    var events = begin(seed);
    prepared = true;
    busy = true;
    try {
      var engine = selection.load();
      initialize(engine);
      return new FleetMission(engine, registry, events);
    } finally {
      busy = false;
    }
  }

  private void initialize(CombatEngine engine) throws ReflectiveOperationException {
    HeadlessAgent.profile().beforeInit(engine);
    beforeInit.accept(engine);
    CombatMission.initialize(engine);
  }

  /** Load once and initialize the logical UI. Call deploy on the returned mission before stepping. */
  public CombatMission prepare(int size, List<CombatMission.Placement> placements) throws ReflectiveOperationException {
    return prepare(size, placements, null);
  }

  private CombatMission prepare(int size, List<CombatMission.Placement> placements, ByteBuffer refit)
      throws ReflectiveOperationException {
    requireOwner();
    if (prepared || !input) throw new IllegalStateException("Mission already started or stopped");
    prepared = true;
    busy = true;
    try {
      var mission = CombatMission.load(size, placements, refit);
      initialize(mission.engine());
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

  private void releaseBindings() {
    try {
      if (registry != null) registry.close();
    } finally {
      try {
        try {
          endClock();
        } finally {
          if (trails) ContrailEvents.end();
        }
      } finally {
        if (seeded) CombatRandom.finish();
      }
    }
  }

  private void finish() throws ReflectiveOperationException {
    try {
      releaseBindings();
    } finally {
      if (registry != null) HeadlessAgent.profile().finishBattle();
    }
  }

  private void restore() throws ReflectiveOperationException {
    try {
      driver.getSession().remove(RESULT);
      GameResources.restore(previous);
      beforeDestroy.run();
    } finally {
      try {
        HeadlessAgent.profile().beforeDestroy();
      } finally {
        CombatEngine.destroyInstance();
      }
    }
  }

  @Override
  public void close() throws ReflectiveOperationException {
    requireOwner();
    busy = true;
    try {
      try {
        try {
          finish();
        } finally {
          CombatMission.releaseFocus();
        }
      } finally {
        restore();
      }
      if (CombatEngine.hasInstance() || Global.getCombatEngine() != null || driver.getCurrentState() != previous)
        throw new IllegalStateException("Combat survived teardown");
    } finally {
      CollisionQueries.mission(null);
      active = null;
    }
  }
}
