import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.compat.CampaignBudget;
import com.starsector.prepatcher.headless.compat.CampaignDialogs;
import com.starsector.prepatcher.headless.compat.CampaignTrade;
import com.starsector.prepatcher.headless.core.CampaignSession.Action;
import com.starsector.prepatcher.headless.core.CampaignSession.Command;
import com.starsector.prepatcher.headless.core.CampaignSession.Encounter;
import com.starsector.prepatcher.headless.core.CampaignSession.Move;
import com.starsector.prepatcher.headless.core.CampaignSession.Stop;
import java.lang.instrument.Instrumentation;
import java.util.ArrayDeque;
import java.util.Locale;
import probe.RunPhase;

/** Command-line driver. The live campaign can also be stepped directly by its owner. */
public final class CampaignTicks {
  private CampaignTicks() {}

  public static void register(Instrumentation instrumentation) {
    instrumentation.addTransformer(new CampaignGuards());
    CampaignGenerators.register(instrumentation);
    CampaignChanges.register(instrumentation);
    if (Boolean.getBoolean("worldStreams"))
      instrumentation.addTransformer(
          Boolean.getBoolean("traceCallers") ? new CampaignTradeInputs() : new CampaignTrade(), true);
    CampaignBudget.register(instrumentation);
  }

  static int run(int steps, Encounter encounter) throws Exception {
    if (steps < 1) throw new IllegalArgumentException("Expected a positive campaign tick limit");
    boolean streams = Boolean.getBoolean("worldStreams");
    if (streams) CampaignRandom.start(Long.getLong("seed", 123456L));
    try {
      int result = runCampaign(steps, streams, encounter);
      CampaignTrade.check();
      return result;
    } finally {
      CampaignWorldIds.stop();
      CampaignChanges.stop();
      if (streams) CampaignRandom.finish(java.nio.file.Path.of("../world-streams.tsv"));
    }
  }

  private static void publish(CampaignSession session, SectorWriter output, String action) throws java.io.IOException {
    if (output == null) return;
    long before = CampaignRandom.draws();
    output.commit(session.view(), action);
    if (CampaignRandom.draws() != before) throw new IllegalStateException("Recording consumed sector RNG");
  }

  private static int runCampaign(int steps, boolean streams, Encounter encounter) throws Exception {
    int battleTicks = 0;
    int beforeTick = Integer.getInteger("encounterTick", 0);
    var commands = new ArrayDeque<Command>();
    var moves = new ArrayDeque<Move>();
    String movement = System.getProperty("campaignMoves");
    if (movement != null) for (var entry : movement.split(";", -1)) {
      var args = entry.split(",", -1);
      if (args.length != 3) throw new IllegalArgumentException("Invalid movement order");
      var move = new Move(Integer.parseInt(args[0]), Float.parseFloat(args[1]), Float.parseFloat(args[2]));
      if (move.tick() > steps || !moves.isEmpty() && moves.getLast().tick() >= move.tick())
        throw new IllegalArgumentException("Invalid movement tick " + move.tick());
      moves.add(move);
    }
    var plan = System.getProperty("campaignCommands");
    if (plan != null) for (String id : plan.split(",", -1)) commands.addLast(CampaignDialogs.parse(id));
    RunPhase.current = "setup";
    var clock = java.lang.management.ManagementFactory.getThreadMXBean();
    boolean timeCpu = clock.isCurrentThreadCpuTimeSupported() && clock.isThreadCpuTimeEnabled();
    long start = System.nanoTime(), startCpu = timeCpu ? clock.getCurrentThreadCpuTime() : 0;
    var setup = new CampaignSetup();
    CampaignSession session = setup.generate();
    long created = System.nanoTime(), createdCpu = timeCpu ? clock.getCurrentThreadCpuTime() : 0;
    if (streams) CampaignRandom.enterSimulation();
    CampaignBudget.start(session);
    System.out.println(
        "[Campaign] scheduler components=" + System.getProperty("starsector.prepatcher.marketSchedulerCapabilityMask"));
    System.out.println("[Campaign] claimed " + session.marketCounters());
    RunPhase.current = "advance";
    var snapshot = session.snapshot();
    boolean notices = Boolean.getBoolean("acknowledgeNotices");
    int saveAt = CampaignGenerators.SAVE_AT;
    try (var view = Boolean.getBoolean("scene") ? new SectorWriter(java.nio.file.Path.of("../sector.tsv")) : null) {
      publish(session, view, "initial");
      while (true) {
        if (snapshot.stop() != Stop.READY) {
          boolean acknowledge = false;
          if (Action.CONFIRM_MESSAGE.accepts(snapshot.stop(), snapshot.dialog(), snapshot.plugin())) {
            var prompt = session.message();
            // Diagnostic text is data. Keep it on one line and separate from the decision.
            var text = String.valueOf(prompt.text()).replaceAll("[\\p{Cntrl}]+", " ");
            System.out.printf("[Campaign] message step=%d notice=%s text=%s%n", snapshot.tick(), prompt.notice(),
                text.substring(0, Math.min(256, text.length())));
            acknowledge = notices && prompt.notice() && commands.peekFirst() != Action.CONFIRM_MESSAGE
                && commands.peekFirst() != Action.CANCEL_MESSAGE;
          }
          if (!acknowledge && commands.isEmpty()) break;
          var decision = acknowledge ? Action.CONFIRM_MESSAGE : commands.removeFirst();
          var previous = snapshot;
          snapshot = session.respond(decision);
          System.out.printf("[Campaign] command=%s step=%d dialogBefore=%s dialogAfter=%s paused=%s notice=%s%n",
              decision.id(), snapshot.tick(), previous.dialog(), snapshot.dialog(), snapshot.paused(), acknowledge);
          publish(session, view, decision.id());
          continue;
        }
        if (snapshot.tick() >= steps) break;
        if (encounter != null && snapshot.tick() + 1 == beforeTick && battleTicks == 0) {
          var result = session.engage(encounter);
          battleTicks = result.ticks();
          snapshot = session.snapshot();
          System.out.printf("[Encounter] returned steps=%d timestamp=%d callbacks=%d player=%d enemy=%d paused=%s%n",
              battleTicks, result.timestamp(), result.callbacks(), result.playerRemaining(), result.enemyRemaining(),
              snapshot.paused());
          publish(session, view, "encounter");
          continue;
        }
        var move = moves.peekFirst();
        CampaignWorldIds.step(snapshot.tick() + 1);
        if (move != null && move.tick() == snapshot.tick() + 1) {
          snapshot = session.step(moves.removeFirst());
          System.out.printf("[Campaign] move=%d x=%08x y=%08x%n", snapshot.tick(), Float.floatToRawIntBits(move.x()),
              Float.floatToRawIntBits(move.y()));
        } else snapshot = session.step();
        CampaignWorldIds.stop();
        if (snapshot.tick() == 3) CampaignChanges.stop();
        boolean reload = saveAt == snapshot.tick() && CampaignGenerators.RELOAD;
        var checkpoint = saveAt == snapshot.tick() ? new CampaignCheckpoint() : null;
        if (checkpoint != null) {
          var before = snapshot;
          snapshot = session.save(checkpoint);
          System.out.printf("[Checkpoint] tick=%d elapsedMs=%d inputs=%d fullBefore=%d fullAfter=%d%n", snapshot.tick(),
              snapshot.elapsedMs(), snapshot.marketInputs(), before.marketDeliveries(), snapshot.marketDeliveries());
          saveAt = 0;
        }
        publish(session, view, "advance");
        if (streams) CampaignRandom.checkpoint(snapshot.tick());
        if (snapshot.tick() == 1 || snapshot.tick() % 60 == 0)
          System.out.println("[Campaign] elapsedMs=" + snapshot.elapsedMs() + " " + session.marketCounters());
        if (reload) {
          System.out.println("[Resume] leaving " + session.marketCounters());
          CampaignBudget.report();
          RunPhase.current = "setup";
          session = session.reload(() -> setup.reload(checkpoint));
          if (streams) CampaignRandom.enterSimulation();
          CampaignBudget.start(session);
          RunPhase.current = "advance";
          snapshot = session.snapshot();
          System.out.println("[Resume] claimed " + session.marketCounters());
          publish(session, view, "reload");
        }
      }
    }
    if (saveAt != 0) throw new IllegalStateException("Campaign ended before save tick " + saveAt);
    if (!commands.isEmpty())
      throw new IllegalStateException("Campaign limit reached with pending commands " + commands);
    if (!moves.isEmpty())
      throw new IllegalStateException("Campaign stopped before an ordered move " + moves.getFirst());
    if (encounter != null && battleTicks == 0) throw new IllegalStateException("Campaign stopped before encounter");
    RunPhase.current = "after";
    System.out.printf(Locale.ROOT,
        "[Campaign time] creationMs=%.1f creationCpuMs=%.1f sessionMs=%.1f sessionCpuMs=%.1f%n",
        (created - start) / 1e6, timeCpu ? (createdCpu - startCpu) / 1e6 : -1, (System.nanoTime() - created) / 1e6,
        timeCpu ? (clock.getCurrentThreadCpuTime() - createdCpu) / 1e6 : -1);
    CampaignGuards.require(com.fs.starfarer.campaign.CampaignState.class);
    CampaignBudget.report();
    var stop = snapshot.stop();
    System.out.printf("[Campaign] stop=%s awaitingInput=%s paused=%s dialog=%s plugin=%s elapsedMs=%d %s%n",
        stop == Stop.READY ? "limit" : stop.name().toLowerCase(Locale.ROOT),
        stop != Stop.READY && stop != Stop.TRANSITION, snapshot.paused(), snapshot.dialog(),
        snapshot.plugin() == null ? "none" : snapshot.plugin(), snapshot.elapsedMs(), session.marketCounters());
    return battleTicks;
  }
}
