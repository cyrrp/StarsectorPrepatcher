import com.starsector.prepatcher.headless.core.DebrisEvents;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.CombatMission;
import com.starsector.prepatcher.headless.core.CampaignRoster;
import com.fs.starfarer.BaseGameState;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfig;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.ui.newui.O;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.core.CampaignCommands;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.compat.DivisionWaves;
import com.starsector.prepatcher.headless.core.CampaignSession.BattleResult;
import com.starsector.prepatcher.headless.core.InputClock;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** One scripted meeting in a disposable campaign. RC10 owns both fleet snapshots and applies its own results. */
final class CombatEncounter {
  private static final String RESULT = "campaign battle result";

  private static final class Contact extends FleetInteractionDialogPluginImpl {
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
      System.out.printf("[Encounter] result playerWon=%s ownDisabled=%d ownDestroyed=%d disabled=%d destroyed=%d%n",
          won, own.getDisabled().size(), own.getDestroyed().size(), opponent.getDisabled().size(),
          opponent.getDestroyed().size());
      super.backFromEngagement(result);
      verifyRemoval(player, playerBefore, friendlyLosses);
      verifyRemoval(other, enemyBefore, enemyLosses);
    }
  }

  private static CampaignFleetAPI spawn(CampaignFleetAPI player, String contactId) {
    var factory = Global.getFactory();
    String variant = System.getProperty("encounterEnemy");
    CampaignFleetAPI other;
    FleetMemberAPI member;
    if (contactId == null) {
      other = factory.createEmptyFleet("pirates", "Test contact", true);
      member = other.getFleetData().addFleetMember(variant);
    } else {
      // RC10's convenience overloads call plugins before returning. Mods derive fleet bonuses
      // from these IDs. Let the factory allocate IDs normally, then name only the test objects.
      other = factory.createEmptyFleet(Global.getSector().getFaction("pirates"), true);
      other.setId(contactId);
      other.setAI(factory.createFleetAI(other));
      other.setName("Test contact");
      other.getCommander().setFaction("pirates");
      member = factory.createFleetMember(FleetMemberType.SHIP, variant);
      member.setId(contactId + "_ship");
      other.getFleetData().addFleetMember(member);
    }
    member.getRepairTracker().setCR(0.7f);
    other.getCargo().addCrew((int) Math.ceil(member.getNeededCrew()));
    other.getFleetData().ensureHasFlagship();
    player.getContainingLocation().addEntity(other);
    var p = player.getLocation();
    other.setLocation(p.x + player.getRadius() + other.getRadius() + 10f, p.y);
    // Specify the test fleet's map seed by its actual ID before BattleCreationPluginImpl requests it.
    if (contactId != null) Misc.getSalvageSeed(other, true);
    return other;
  }

  private static Contact contact(CampaignFleetAPI player, CampaignFleetAPI enemy) {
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

  static BattleResult run() throws Exception {
    var driver = AppDriver.getInstance();
    if (!(driver.getCurrentState() instanceof CampaignState state) || state.isTransitioningToNextState()
        || state.getCurrentInteractionDialog() != null || driver.getSession().containsKey(RESULT))
      throw new IllegalStateException("Expected an idle campaign");
    var sector = Global.getSector();
    var player = sector.getPlayerFleet();
    long time = sector.getClock().getTimestamp();
    long frame = CampaignState.frame;
    if (player.getBattle() != null) throw new IllegalStateException("Already in a battle");
    CampaignFleetAPI enemy;
    if (SimulationRandom.ENCOUNTER) {
      long contactSeed = sector.getPlayerBattleSeed();
      enemy = CampaignRandom.contact(contactSeed, () -> spawn(player, "contact_" + Long.toUnsignedString(contactSeed, 16)));
    } else enemy = spawn(player, null);
    var contact = contact(player, enemy);
    player.setInteractionTarget(enemy);
    System.out.printf("[Encounter] begin before=%d timestamp=%d player=%d enemy=%d%n",
        Integer.getInteger("encounterTick"), time, contact.playerBefore.size(), contact.enemyBefore.size());
    if (!state.showInteractionDialog(contact, enemy) || state.getCurrentInteractionDialog() == null)
      throw new IllegalStateException("No fleet interaction");
    var dialog = state.getCurrentInteractionDialog();
    if (dialog.getPlugin() != contact || state.isTransitioningToNextState())
      throw new IllegalStateException("Unexpected pending battle");
    long seed = sector.getPlayerBattleSeed();
    int steps;
    if (SimulationRandom.ENCOUNTER) CampaignRandom.enterEncounter();
    try {
      DivisionWaves.reset();
      SimulationRandom.start(seed);
      try {
        InputClock.begin(CombatSession.TICKS_PER_SECOND);
        try {
          // This action creates the map and all combat plugins synchronously.
          select(dialog, OptionId.CONTINUE_INTO_BATTLE);
          if (!Objects.equals(state.getNextState(), CombatState.STATE_ID))
            throw new IllegalStateException("Missing native battle request, next=" + state.getNextState());
          var next = BaseGameState.class.getDeclaredField("nextState");
          next.setAccessible(true);
          next.set(state, null);
          // BaseGameState.traverse consumes nextState and releases focus.
          CombatMission.releaseFocus();
          steps = fight(CombatEngine.getInstance(), seed, Integer.getInteger("encounterLimit"), contact);
        } finally {
          InputClock.end();
        }
      } finally {
        SimulationRandom.report();
      }
    } finally {
      if (SimulationRandom.ENCOUNTER) CampaignRandom.leaveEncounter();
    }
    if (!driver.getSession().containsKey(RESULT)) throw new IllegalStateException("No engagement results");
    CombatMission.releaseFocus();
    GameResources.activate(state, GameState.CAMPAIGN);
    var prepare = CampaignState.class.getDeclaredMethod("prepare");
    prepare.setAccessible(true);
    prepare.invoke(state);
    if (contact.committed != 1 || driver.getSession().containsKey(RESULT))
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

  private static int fight(CombatEngine ce, long seed, int limit, Contact contact) throws Exception {
    var context = ce.getContext();
    if (!Objects.equals(ce.getStateToReturnTo(), CampaignState.STATE_ID) || context == null
        || context.getPlayerGoal() != FleetGoal.ATTACK || context.getOtherGoal() != FleetGoal.ATTACK
        || context.getInitialNumSteps() != 0f)
      throw new IllegalStateException("Expected a direct campaign engagement");
    return CombatRun.withObservers(seed, Path.of(".."), observers -> {
      var effects = observers.effects();
      CombatState ui = CombatSetup.shell(ce);
      EncounterDeployment.begin(ce, contact.playerBefore, contact.enemyBefore);
      CombatMission.completeDeployment(ce);
      SimulationRandom.deployed();
      EncounterDeployment.finish(ce, contact.playerBefore, contact.enemyBefore);
      DebrisEvents.requireInstalled();
      // Mirrors the player's explicit Deploy all and Autopilot choices.
      var flagship = ce.getPlayerShip();
      EncounterDeployment.verifyFlagship(ce.getPlayerFleetManager(), flagship, contact.flagship);
      ui.setPlayerShip(flagship);
      ui.setAutopilot(true);
      if (!ui.isAutopilotOn() || ce.getPlayerShip().getShipAI() == null)
        throw new IllegalStateException("Autopilot not enabled");
      System.out.printf("[Encounter] deploy live=%d paused=%s map=%s x %s%n", ce.getShips().size(), ce.isPaused(),
          ce.getMapWidth(), ce.getMapHeight());
      var battle = new CombatSession(ce, effects, Boolean.getBoolean("captureTextures"));
      observers.commit(battle, ce);
      while (!ce.isCombatOver() && battle.tick() < limit) {
        if (Boolean.getBoolean("traceCallers") && battle.tick() % 1200 == 0) {
          System.out
              .printf("[Contact] step=%d side=%d delay=%s block=%s ready=%s%n", battle.tick(),
                  ce.getSideWithShipsDeployed(), ce.getCombatNotOverFor(), ce.doNotEndCombat(), ce.getShips().stream()
                      .filter(s -> !s.isFighter()).limit(6).map(s -> s.getOwner() + " " + s.getHullSpec().getHullId()
                          + " " + s.getHitpoints() + " " + s.getLocation() + " ai=" + (s.getShipAI() != null))
                      .toList());
        }
        battle.step(List.of());
        observers.commit(battle, ce);
      }
      if (!ce.isCombatOver()) throw new IllegalStateException("Encounter timed out at " + battle.tick());
      observers.finish(battle, ce);
      var end = Arrays.stream(CombatState.class.getDeclaredMethods())
          .filter(m -> m.getName().equals("endCombatAndShowDialogIfMission") && m.getParameterCount() == 1).findFirst()
          .orElseThrow();
      end.setAccessible(true);
      end.invoke(ui, new Object[]{null});
      DivisionWaves.report();
      DivisionWaves.finish(ce);
      return battle.tick();
    });
  }
}
