import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.client.FrameSampler;
import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import com.starsector.prepatcher.headless.core.TextureCapture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Run one fight and publish its latest pose and visible hull materials to an independent client. */
public final class Publish {
  public static void main(String[] args) {
    try {
      long seed = args.length == 0 ? 42 : Long.parseLong(args[0]);
      boolean trails = args.length > 1;
      if (trails && (args.length != 2 || !args[1].equals("trails")))
        throw new IllegalArgumentException("Usage: Publish [seed [trails]]");
      var out = Path.of("../output");
      ShipMaterials.select();
      HeadlessAgent.loadCombat(Files.readAllLines(Path.of("../order.txt")));
      TextureCapture.publishLive(out.resolve("textures"));
      var ships = List.of(new Placement(0, "lasher_Standard", "A", 0, -400, 90),
          new Placement(1, "hammerhead_Balanced", "B", 0, 400, 270));
      try (var scope = StandaloneBattle.open(); var signals = new CombatSignals(new CombatSeeds(seed, 1));
          var sampler = trails ? FrameSampler.liveTrails(out, 1, ShipMaterials::publish, Set.of())
              : FrameSampler.live(out, 1, true, ShipMaterials::publish)) {
        var battle = scope.start(seed, 8000, ships, true).session();
        for (int step = 0; step <= 1200; step++) {
          if (step > 0) battle.step(List.of());
          battle.events().forEach(signals::add);
          sampler.publish(signals.commit(battle.view(), CombatRandom.fingerprint()));
        }
        sampler.complete(battle.tick());
        System.out.printf("Completed seed=%d tick=%d rng=%016x%n", seed, battle.tick(), CombatRandom.fingerprint());
      }
      HeadlessAgent.check();
      TextureCapture.export(out.resolve("textures"));
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
