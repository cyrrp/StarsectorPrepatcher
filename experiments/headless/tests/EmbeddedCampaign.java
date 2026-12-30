import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.procgen.StarAge;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.core.CampaignRandom;
import com.starsector.prepatcher.headless.core.CampaignCheckpoint;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.CampaignSession.Action;
import com.starsector.prepatcher.headless.core.CampaignSession.Command;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.StandaloneEncounter;
import java.nio.file.Files;
import java.nio.file.Path;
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
    String opponent = System.getProperty("encounterEnemy");
    int ticks = Integer.getInteger("campaignSteps", opponent == null ? 600 : 60);
    var orders = new CampaignOrders(ticks, parse);
    var order = Files.readAllLines(Path.of("../order.txt"));
    var session = HeadlessAgent.loadCampaign(order, 123456L, cc -> character(cc, order.contains("nexerelin")),
        Path.of("/lab/set"));
    try (var writer = new SectorWriter(Path.of("../sector.tsv"))) {
      start.accept(session);
      int beforeTick = Integer.getInteger("encounterTick", 12);
      int saveAt = Integer.getInteger("saveAt", 0);
      CampaignCheckpoint reload = null;
      String action = "initial";
      var now = session.snapshot();
      while (true) {
        long before = CampaignRandom.draws();
        writer.commit(session.view(), action);
        if (CampaignRandom.draws() != before) throw new AssertionError("Sector view changed a stream");
        if (reload != null) {
          report.run();
          long draws = CampaignRandom.draws();
          session = reload.resume(session);
          if (!CampaignRandom.simulating() || CampaignRandom.draws() != draws)
            throw new AssertionError("Reload changed simulation streams by " + (CampaignRandom.draws() - draws));
          reload = null;
          start.accept(session);
          now = session.snapshot();
          action = "reload";
          continue;
        }
        if (now.stop() != CampaignSession.Stop.READY) {
          var reply = orders.reply(Action.CONFIRM_MESSAGE.accepts(now.stop(), now.dialog(), now.plugin())
              && orders.acknowledge(session.message()));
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
        now = session.step(orders.move(now.tick() + 1));
        if (saveAt == now.tick()) {
          var point = HeadlessAgent.checkpoint();
          now = point.save(session);
          saveAt = 0;
          if (Boolean.getBoolean("campaignReload")) reload = point;
        }
      }
      if (saveAt != 0) throw new AssertionError("Campaign stopped before the checkpoint");
      if (opponent != null) throw new AssertionError("Campaign stopped before the encounter");
      orders.finish();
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
