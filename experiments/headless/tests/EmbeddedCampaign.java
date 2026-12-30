import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.procgen.StarAge;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.core.CampaignRandom;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.CampaignSession.Action;
import com.starsector.prepatcher.headless.core.CampaignSession.Command;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.StandaloneEncounter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.function.Consumer;
import java.util.function.Function;

/** Host a new RC10 sector with only the library agent and the private Prepatcher build. */
public final class EmbeddedCampaign {
  private static void character(CharacterCreationData cc, boolean nex) {
    cc.getPerson().getName().setFirst("Test");
    cc.setSectorSize(nex ? "normal" : "small");
    cc.setSectorAge(nex ? StarAge.OLD : StarAge.AVERAGE);
    cc.setWithTimePass(false);
    cc.setCampaignHelpEnabled(false);
    cc.addStartingFleetMember("lasher_Standard", FleetMemberType.SHIP);
    cc.getStartingCargo().addCrew(100);
    cc.getStartingCargo().addFuel(100);
    cc.getStartingCargo().addSupplies(100);
  }

  private static void fight(CampaignSession session, String opponent) throws Exception {
    try (var trace = new StateTrace(Path.of("../state.tsv"))) {
      var runner = new StandaloneEncounter() {
        @Override
        protected void commit(CombatSession battle, CombatEngine engine) throws Exception {
          trace.commit(engine, battle.tick());
        }
      };
      var result = session.engage(runner.attack(() -> TestContact.create(opponent, true), 24000));
      System.out.println("Encounter " + result);
    }
  }

  private static void simulate(Function<String, Command> parse, Consumer<CampaignSession> start, Runnable report)
      throws Exception {
    var commands = new ArrayDeque<Command>();
    String plan = System.getProperty("campaignCommands");
    if (plan != null) for (String id : plan.split(",", -1)) commands.add(parse.apply(id));
    boolean notices = Boolean.getBoolean("acknowledgeNotices");
    var order = Files.readAllLines(Path.of("../order.txt"));
    var session = HeadlessAgent.loadCampaign(order, 123456L, cc -> character(cc, order.contains("nexerelin")));
    try (var writer = new SectorWriter(Path.of("../sector.tsv"))) {
      start.accept(session);
      String opponent = System.getProperty("encounterEnemy");
      int beforeTick = Integer.getInteger("encounterTick", 12);
      int ticks = Integer.getInteger("campaignSteps", opponent == null ? 600 : 60);
      String action = "initial";
      var now = session.snapshot();
      while (true) {
        long before = CampaignRandom.draws();
        writer.commit(session.view(), action);
        if (CampaignRandom.draws() != before) throw new AssertionError("Sector view changed a stream");
        if (now.stop() != CampaignSession.Stop.READY) {
          boolean notice = notices && commands.peek() != Action.CONFIRM_MESSAGE
              && commands.peek() != Action.CANCEL_MESSAGE
              && Action.CONFIRM_MESSAGE.accepts(now.stop(), now.dialog(), now.plugin()) && session.message().notice();
          var reply = notice ? Action.CONFIRM_MESSAGE : commands.poll();
          if (reply == null) break;
          action = reply.id();
          now = session.respond(reply);
          continue;
        }
        if (now.tick() == ticks) break;
        if (opponent != null && now.tick() + 1 == beforeTick) {
          fight(session, opponent);
          opponent = null;
          now = session.snapshot();
          action = "encounter";
          continue;
        }
        action = "advance";
        now = session.step();
      }
      if (opponent != null) throw new AssertionError("Campaign stopped before the encounter");
      if (!commands.isEmpty()) throw new AssertionError("Unused commands " + commands);
      report.run();
      HeadlessAgent.check();
      if (now.elapsedMs() != now.tick() * 144000L) throw new AssertionError("Sector clock");
      System.out.printf("Sector tick=%d stop=%s elapsedMs=%d inputs=%d full=%d draws=%d%n", now.tick(), now.stop(),
          now.elapsedMs(), now.marketInputs(), now.marketDeliveries(), CampaignRandom.draws());
    } finally {
      HeadlessAgent.finishCampaign();
    }
  }

  public static void main(String[] args) {
    run(Action::parse, session -> {}, () -> {});
  }

  static void run(Function<String, Command> parse, Consumer<CampaignSession> start, Runnable report) {
    try {
      simulate(parse, start, report);
      System.exit(0);
    } catch (Throwable ex) {
      ex.printStackTrace();
      System.exit(1);
    }
  }
}
