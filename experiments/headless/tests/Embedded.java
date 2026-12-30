import com.fs.starfarer.api.Global;
import com.starsector.prepatcher.headless.core.*;
import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Minimal RC10 host. Only this test and its state reader accompany the core JAR. */
public final class Embedded {
  @FunctionalInterface
  interface Trial {
    void run(long seed, Path out) throws Exception;
  }

  static int run(long seed, Path out, Consumer<CombatSession> reader) throws Exception {
    int last;
    try (var scope = StandaloneBattle.open(); var trace = new StateTrace(out.resolve("state.tsv"))) {
      var deployment = scope.start(seed, 8000, List.of(new Placement(0, "lasher_Standard", "A", 0, -400, 90),
          new Placement(1, "hammerhead_Balanced", "B", 0, 400, 270)), reader != null);
      var ids = deployment.shipIds();
      if (ids.size() != 2 || ids.get(0).equals(ids.get(1))) throw new AssertionError("Deployment IDs");
      var battle = deployment.session();
      int events = 0;
      for (int step = 0; step <= 1200; step++) {
        if (step > 0) battle.step(List.of());
        if (battle.tick() != step) throw new AssertionError("Incomplete step");
        events += battle.events().size();
        trace.commit(Global.getCombatEngine(), step);
        if (reader != null) reader.accept(battle);
      }
      last = battle.tick();
      System.out.printf("Completed seed=%d tick=%d rng=%016x events=%d%n", seed, battle.tick(),
          CombatRandom.fingerprint(), events);
    }
    HeadlessAgent.check();
    return last;
  }

  public static void main(String[] args) {
    sequence(false, (seed, out) -> run(seed, out, null));
  }

  static void sequence(boolean materials, Trial trial) {
    try {
      var root = Path.of("..");
      if (materials) ShipMaterials.select();
      HeadlessAgent.loadCombat(Files.readAllLines(root.resolve("order.txt")));
      if (materials) TextureCapture.publishLive(root.resolve("textures"));
      trial.run(42, root);
      trial.run(99, Files.createDirectory(root.resolve("battle-2")));
      trial.run(42, Files.createDirectory(root.resolve("battle-3")));
      if (materials) TextureCapture.export(root.resolve("textures"));
      System.exit(0);
    } catch (Throwable ex) {
      ex.printStackTrace();
      System.exit(1);
    }
  }
}
