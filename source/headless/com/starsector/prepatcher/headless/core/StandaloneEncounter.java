package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.combat.CombatEngine;
import com.fs.state.AppDriver;
import java.util.concurrent.Callable;

/**
 * Fleet encounter for a sector loaded with campaign,encounters. RC10 owns the result and consumes
 * it when returning to the sector. Only the combat bindings are scoped to this encounter.
 */
public class StandaloneEncounter extends CampaignBattle {
  private final boolean textureBindings;
  private BattleEvents recording;

  public StandaloneEncounter() {
    this(false);
  }

  public StandaloneEncounter(boolean textureBindings) {
    HeadlessAgent.requireEncounters();
    this.textureBindings = textureBindings;
  }

  @Override
  protected final int withCombat(long seed, Callable<Integer> action) throws Exception {
    return combat(() -> HeadlessAgent.profile().startRandom(seed), action);
  }

  static <T> T combat(Runnable start, Callable<T> action) throws Exception {
    CampaignRandom.enterEncounter();
    try {
      start.run();
      try {
        return action.call();
      } finally {
        CombatRandom.finish();
      }
    } finally {
      CampaignRandom.leaveEncounter();
    }
  }

  @Override
  protected final int withRegistry(CombatEngine engine, long seed, Fight fight) throws Exception {
    var profile = HeadlessAgent.profile();
    CollisionQueries.mission(Thread.currentThread());
    try (var registry = profile.openRegistry(seed)) {
      boolean geometry = false;
      try {
        if (HeadlessAgent.recording()) recording = new BattleEvents(registry);
        geometry = HeadlessAgent.beginGeometry();
        profile.beforeInit(engine);
        return fight.run(registry);
      } finally {
        try {
          if (geometry) ContrailEvents.end();
        } finally {
          profile.finishBattle();
        }
      }
    } finally {
      recording = null;
      try {
        profile.beforeDestroy();
      } finally {
        CollisionQueries.mission(null);
      }
    }
  }

  void fly(CombatEngine engine, long seed, CampaignSession.Flight flight) throws Exception {
    withRegistry(engine, seed, registry -> {
      var ui = initialize(engine);
      flight.run(seed, new FleetMission(engine, registry, recording));
      // Claim Victory may already have handed this engagement to the campaign.
      if (!AppDriver.getInstance().getSession().containsKey(RESULT)) endCombat(ui);
      return 0;
    });
  }

  @Override
  protected final CombatSession createSession(CombatEngine engine, CombatRegistry registry)
      throws ReflectiveOperationException {
    HeadlessAgent.checkDeployment();
    return new CombatSession(engine, registry, textureBindings, recording);
  }
}
