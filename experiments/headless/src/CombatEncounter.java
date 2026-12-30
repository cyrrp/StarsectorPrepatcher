import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.starsector.prepatcher.headless.compat.DivisionWaves;
import com.starsector.prepatcher.headless.core.CampaignBattle;
import com.starsector.prepatcher.headless.core.CampaignSession.BattleResult;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.core.CombatSession;
import java.nio.file.Path;
import java.util.concurrent.Callable;

/** CLI streams, observation and diagnostics for the direct campaign engagement. */
final class CombatEncounter extends CampaignBattle {
  private CombatRun.Observers observers;

  static BattleResult run() throws Exception {
    return new CombatEncounter().attack(
        () -> TestContact.create(System.getProperty("encounterEnemy"), SimulationRandom.ENCOUNTER),
        Integer.getInteger("encounterLimit")).run();
  }

  @Override
  protected int withCombat(long seed, Callable<Integer> action) throws Exception {
    if (SimulationRandom.ENCOUNTER) CampaignRandom.enterEncounter();
    try {
      DivisionWaves.reset();
      SimulationRandom.start(seed);
      try {
        return action.call();
      } finally {
        SimulationRandom.report();
      }
    } finally {
      if (SimulationRandom.ENCOUNTER) CampaignRandom.leaveEncounter();
    }
  }

  @Override
  protected int withRegistry(CombatEngine ce, long seed, Fight fight) throws Exception {
    return CombatRun.withObservers(seed, Path.of(".."), current -> {
      observers = current;
      try {
        int ticks = fight.run(current.effects());
        DivisionWaves.report();
        DivisionWaves.finish(ce);
        return ticks;
      } finally {
        observers = null;
      }
    });
  }

  @Override
  protected CombatState initialize(CombatEngine ce) throws ReflectiveOperationException {
    return CombatSetup.shell(ce);
  }

  @Override
  protected void begin(long time, int player, int enemy) {
    System.out.printf("[Encounter] begin before=%d timestamp=%d player=%d enemy=%d%n",
        Integer.getInteger("encounterTick"), time, player, enemy);
  }

  @Override
  protected void selection(int count, int cost, int available) {
    System.out.printf("[Deployment] selected=%d cost=%d available=%d%n", count, cost, available);
  }

  @Override
  protected void result(boolean won, int ownDisabled, int ownDestroyed, int disabled, int destroyed) {
    System.out.printf("[Encounter] result playerWon=%s ownDisabled=%d ownDestroyed=%d disabled=%d destroyed=%d%n",
        won, ownDisabled, ownDestroyed, disabled, destroyed);
  }

  @Override
  protected CombatSession createSession(CombatEngine ce, CombatRegistry registry) throws ReflectiveOperationException {
    System.out.printf("[Encounter] deploy live=%d paused=%s map=%s x %s%n", ce.getShips().size(), ce.isPaused(),
        ce.getMapWidth(), ce.getMapHeight());
    return new CombatSession(ce, registry, Boolean.getBoolean("captureTextures"));
  }

  @Override
  protected void beforeStep(CombatSession battle, CombatEngine ce) {
    if (Boolean.getBoolean("traceCallers") && battle.tick() % 1200 == 0) {
      System.out
          .printf("[Contact] step=%d side=%d delay=%s block=%s ready=%s%n", battle.tick(),
              ce.getSideWithShipsDeployed(), ce.getCombatNotOverFor(), ce.doNotEndCombat(), ce.getShips().stream()
                  .filter(s -> !s.isFighter()).limit(6).map(s -> s.getOwner() + " " + s.getHullSpec().getHullId()
                      + " " + s.getHitpoints() + " " + s.getLocation() + " ai=" + (s.getShipAI() != null))
                  .toList());
    }
  }

  @Override
  protected void commit(CombatSession battle, CombatEngine ce) throws Exception {
    observers.commit(battle, ce);
  }

  @Override
  protected void finish(CombatSession battle, CombatEngine ce) throws Exception {
    observers.finish(battle, ce);
  }
}
