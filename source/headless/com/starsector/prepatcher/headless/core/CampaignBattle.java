package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.BaseGameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfig;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.ui.newui.O;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.core.CampaignSession.BattleResult;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/** A single direct engagement. RC10 owns the fleet snapshots and applies the result on return. */
public abstract class CampaignBattle {
  static final String RESULT = "campaign battle result";

  @FunctionalInterface
  protected interface Fight {
    int run(CombatRegistry registry) throws Exception;
  }

  /** Enter combat before RC10 creates the map. Restore campaign state before processing the result. */
  protected abstract int withCombat(long seed, Callable<Integer> action) throws Exception;

  /** Open the registry after the encounter creates the engine, and release it after endCombat. */
  protected abstract int withRegistry(CombatEngine engine, long seed, Fight fight) throws Exception;

  protected CombatState initialize(CombatEngine engine) throws ReflectiveOperationException {
    return CombatMission.initialize(engine);
  }

  protected CombatSession createSession(CombatEngine engine, CombatRegistry registry) throws Exception {
    return new CombatSession(engine, registry);
  }

  protected void begin(long time, int player, int enemy) {}
  protected void selection(int count, int cost, int available) {}
  protected void result(boolean won, int ownDisabled, int ownDestroyed, int disabled, int destroyed) {}
  protected void beforeStep(CombatSession session, CombatEngine engine) {}
  protected void commit(CombatSession session, CombatEngine engine) throws Exception {}
  protected void finish(CombatSession session, CombatEngine engine) throws Exception {}

  public final CampaignSession.Encounter attack(CampaignFleetAPI enemy, int limit) {
    Objects.requireNonNull(enemy);
    return attack(() -> enemy, limit);
  }

  /** Resolve the target on the owner thread only after the campaign is ready. */
  public final CampaignSession.Encounter attack(Supplier<CampaignFleetAPI> target, int limit) {
    Objects.requireNonNull(target);
    if (limit < 1) throw new IllegalArgumentException("Expected a positive battle limit");
    return () -> engage(target, limit);
  }

  private final class Contact extends FleetInteractionDialogPluginImpl {
    int committed;
    private final CampaignFleetAPI player;
    private final CampaignFleetAPI other;
    private final List<FleetMemberAPI> playerBefore;
    private final List<FleetMemberAPI> enemyBefore;
    private final FleetMemberAPI flagship;

    private static List<FleetMemberAPI> sourceMembers(CampaignFleetAPI fleet) {
      return CampaignRoster.members((com.fs.starfarer.campaign.fleet.FleetData) fleet.getFleetData())
          .<FleetMemberAPI>map(member -> member).toList();
    }

    Contact(FIDConfig config, CampaignFleetAPI player, CampaignFleetAPI other) {
      super(config);
      this.player = player;
      this.other = other;
      playerBefore = sourceMembers(player);
      enemyBefore = sourceMembers(other);
      flagship = CampaignRoster.flagship(playerBefore);
    }

    private static void verifyRemoval(CampaignFleetAPI fleet, List<FleetMemberAPI> before,
        List<FleetMemberAPI> losses) {
      var remaining = sourceMembers(fleet);
      if (before.size() != losses.size() + remaining.size() || before.stream()
          .anyMatch(ship -> (losses.stream().filter(m -> m == ship).count()
              + remaining.stream().filter(m -> m == ship).count()) != 1L))
        throw new IllegalStateException("Mismatch between engagement losses and source fleet");
    }

    @Override
    public void backFromEngagement(EngagementResultAPI result) {
      if (++committed != 1) throw new IllegalStateException("Duplicate engagement callback");
      boolean won = result.didPlayerWin();
      var own = won ? result.getWinnerResult() : result.getLoserResult();
      var opponent = won ? result.getLoserResult() : result.getWinnerResult();
      var friendlyLosses =
          java.util.stream.Stream.concat(own.getDisabled().stream(), own.getDestroyed().stream()).toList();
      var enemyLosses =
          java.util.stream.Stream.concat(opponent.getDisabled().stream(), opponent.getDestroyed().stream()).toList();
      if (!own.isPlayer() || opponent.isPlayer() || friendlyLosses.isEmpty() && enemyLosses.isEmpty())
        throw new IllegalStateException("Expected a complete campaign engagement");
      result(won, own.getDisabled().size(), own.getDestroyed().size(), opponent.getDisabled().size(),
          opponent.getDestroyed().size());
      super.backFromEngagement(result);
      verifyRemoval(player, playerBefore, friendlyLosses);
      verifyRemoval(other, enemyBefore, enemyLosses);
    }
  }

  private Contact contact(CampaignFleetAPI player, CampaignFleetAPI enemy) {
    var config = new FIDConfig();
    config.straightToEngage = true;
    config.alwaysAttackVsAttack = true;
    config.pullInAllies = false;
    config.pullInEnemies = false;
    config.pullInStations = false;
    config.withSalvage = false;
    config.delegate = new FleetInteractionDialogPluginImpl.BaseFIDDelegate() {
      @Override
      public void battleContextCreated(InteractionDialogAPI dialog, BattleCreationContext context) {
        context.objectivesAllowed = false;
        context.aiRetreatAllowed = false;
        context.enemyDeployAll = true;
        context.fightToTheLast = true;
      }
    };
    return new Contact(config, player, enemy);
  }

  private static void select(InteractionDialogAPI dialog, OptionId choice) {
    if (!(dialog.getOptionPanel() instanceof O options) || dialog.isBeingDismissed2()
        || options.getOptionBeingConfirmed() != null)
      throw new IllegalStateException("Encounter not ready for " + choice);
    var choices = options.getButtonToItemMap();
    var matched = choices.entrySet().stream().filter(e -> e.getValue().Ò00000() == choice).toList();
    if (matched.size() != 1) throw new IllegalStateException(
        "Missing or repeated choice " + choice + " among " + choices.values().stream().map(O.Oo::Ò00000).toList());
    var action = matched.getFirst();
    var item = action.getValue();
    if (!action.getKey().isEnabled() || item.ø00000 != null || item.Ò00000 != null || item.ö00000)
      throw new IllegalStateException("Expected an enabled plain choice " + choice);
    options.actionPerformed(null, action.getKey());
  }

  private BattleResult engage(Supplier<CampaignFleetAPI> target, int limit) throws Exception {
    var driver = AppDriver.getInstance();
    if (!(driver.getCurrentState() instanceof CampaignState state) || state.isTransitioningToNextState()
        || state.getCurrentInteractionDialog() != null || driver.getSession().containsKey(RESULT))
      throw new IllegalStateException("Expected an idle campaign");
    var sector = Global.getSector();
    var player = sector.getPlayerFleet();
    long time = sector.getClock().getTimestamp();
    long frame = CampaignState.frame;
    if (player.getBattle() != null) throw new IllegalStateException("Already in a battle");
    var enemy = Objects.requireNonNull(target.get());
    // A host can retain a pre-reload fleet. Even its location and fleet IDs can match the new ones.
    var location = sector.getCurrentLocation();
    if (Global.getSector() != sector || sector.getPlayerFleet() != player || location == null
        || player.getContainingLocation() != location || enemy == player || enemy.getContainingLocation() != location
        || location.getFleets().stream().noneMatch(fleet -> fleet == enemy))
      throw new IllegalArgumentException("Expected an opposing fleet in the current location");
    if (player.getBattle() != null || enemy.getBattle() != null)
      throw new IllegalStateException("Fleet already in a battle");
    var contact = contact(player, enemy);
    player.setInteractionTarget(enemy);
    begin(time, contact.playerBefore.size(), contact.enemyBefore.size());
    if (!state.showInteractionDialog(contact, enemy) || state.getCurrentInteractionDialog() == null)
      throw new IllegalStateException("No fleet interaction");
    var dialog = state.getCurrentInteractionDialog();
    if (dialog.getPlugin() != contact || state.isTransitioningToNextState())
      throw new IllegalStateException("Unexpected pending battle");
    long seed = sector.getPlayerBattleSeed();
    int steps = withCombat(seed, () -> {
      InputClock.begin(CombatSession.TICKS_PER_SECOND);
      try {
        // This action creates the map and all combat plugins synchronously.
        select(dialog, OptionId.CONTINUE_INTO_BATTLE);
        enterCombat(state);
        return fight(CombatEngine.getInstance(), seed, limit, contact);
      } finally {
        InputClock.end();
      }
    });
    returnToCampaign(state);
    if (contact.committed != 1)
      throw new IllegalStateException("Uncommitted campaign result");
    if (state.getCurrentInteractionDialog() == dialog) {
      for (var option : List.of(OptionId.RECOVERY_CONTINUE, OptionId.LEAVE, OptionId.CONTINUE_LEAVE)) {
        if (state.getCurrentInteractionDialog() != dialog || dialog.isBeingDismissed2()) break;
        if (dialog.getOptionPanel().hasOption(option)) select(dialog, option);
      }
      if (state.getCurrentInteractionDialog() == dialog && dialog.isBeingDismissed2())
        CampaignCommands.finishDismissal(state, dialog);
    }
    if (state.getCurrentInteractionDialog() != null || state.isTransitioningToNextState() || player.getBattle() != null
        || enemy.getBattle() != null)
      throw new IllegalStateException("Encounter did not end after a single battle");
    if (sector != Global.getSector() || player != sector.getPlayerFleet() || time != sector.getClock().getTimestamp()
        || CampaignState.frame != frame)
      throw new IllegalStateException("Sector changed during battle");
    return new BattleResult(steps, time, contact.committed, CampaignRoster.memberCount(player),
        CampaignRoster.memberCount(enemy));
  }

  private int fight(CombatEngine ce, long seed, int limit, Contact contact) throws Exception {
    var context = ce.getContext();
    if (!Objects.equals(ce.getStateToReturnTo(), CampaignState.STATE_ID) || context == null
        || context.getPlayerGoal() != FleetGoal.ATTACK || context.getOtherGoal() != FleetGoal.ATTACK
        || context.getInitialNumSteps() != 0f)
      throw new IllegalStateException("Expected a direct campaign engagement");
    return withRegistry(ce, seed, registry -> {
      CombatState ui = initialize(ce);
      EncounterDeployment.begin(ce, contact.playerBefore, contact.enemyBefore);
      CombatMission.completeDeployment(ce);
      CombatRandom.deployed();
      EncounterDeployment.finish(ce, contact.playerBefore, contact.enemyBefore, this);
      DebrisEvents.requireInstalled();
      // Mirrors the player's explicit Deploy all and Autopilot choices.
      var flagship = ce.getPlayerShip();
      EncounterDeployment.verifyFlagship(ce.getPlayerFleetManager(), flagship, contact.flagship);
      ui.setPlayerShip(flagship);
      ui.setAutopilot(true);
      if (!ui.isAutopilotOn() || ce.getPlayerShip().getShipAI() == null)
        throw new IllegalStateException("Autopilot not enabled");
      var battle = createSession(ce, registry);
      commit(battle, ce);
      while (!ce.isCombatOver() && battle.tick() < limit) {
        beforeStep(battle, ce);
        battle.step(List.of());
        commit(battle, ce);
      }
      if (!ce.isCombatOver()) throw new IllegalStateException("Encounter timed out at " + battle.tick());
      finish(battle, ce);
      endCombat(ui);
      return battle.tick();
    });
  }

  static void enterCombat(CampaignState state) throws ReflectiveOperationException {
    if (!Objects.equals(state.getNextState(), CombatState.STATE_ID))
      throw new IllegalStateException("Missing native battle request, next=" + state.getNextState());
    // BaseGameState.traverse consumes nextState and releases focus.
    var next = BaseGameState.class.getDeclaredField("nextState");
    next.setAccessible(true);
    next.set(state, null);
    CombatMission.releaseFocus();
  }

  static void endCombat(CombatState ui) throws ReflectiveOperationException {
    var end = Arrays.stream(CombatState.class.getDeclaredMethods())
        .filter(m -> m.getName().equals("endCombatAndShowDialogIfMission") && m.getParameterCount() == 1).findFirst()
        .orElseThrow();
    end.setAccessible(true);
    end.invoke(ui, new Object[]{null});
  }

  static void returnToCampaign(CampaignState state) throws Exception {
    var session = AppDriver.getInstance().getSession();
    if (!session.containsKey(RESULT)) throw new IllegalStateException("No engagement results");
    CombatMission.releaseFocus();
    NewCampaign.Rc10.prepare(state);
    if (session.containsKey(RESULT)) throw new IllegalStateException("Uncommitted campaign result");
  }
}
