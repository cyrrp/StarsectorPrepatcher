import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.CombatRandom.Domain;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.FutureTask;

/** Exercise the core RC10 slots without a game, mod or runner on the class path. */
public final class CombatRandomCheck {
  private static void reject(Runnable op) {
    try {
      op.run();
      throw new AssertionError("Expected ownership or clock error");
    } catch (IllegalStateException expected) {}
  }

  private static void inactive() {
    var original = new Random(41);
    if (!CombatRandom.buildArc() || CombatRandom.active() || CombatRandom.splitSource(original) != original
        || CombatRandom.gameSeed(47, 0) != 47) throw new AssertionError("Fallback");
    CombatRandom.draw(0);
    CombatRandom.gameId();
    CombatRandom.engineGlowPhase();
    CombatRandom.shuffle(new ArrayList<>(List.of(1, 2, 3)), 0);
  }

  private static long sample(long seed) {
    CombatRandom.start(seed);
    try {
      if (!CombatRandom.buildArc()) throw new AssertionError("Inherited arc mode");
      if (CombatRandom.engineGlowPhase() != SimulationRandomStream.named(seed, "ENGINE").nextDouble())
        throw new AssertionError("Setup glow");
      CombatRandom.deployed();
      if (CombatRandom.engineGlowPhase() != SimulationRandomStream.named(seed, "ENGINE_GLOW").nextDouble())
        throw new AssertionError("Deployed glow");
      CombatRandom.gameId();
      CombatRandom.splitSource(null).nextFloat();
      for (var domain : Domain.values()) {
        if (domain.ordinal() > Domain.ENGINE_GLOW.ordinal()) continue; // Preserve the v16 test vector.
        int slot = domain.ordinal();
        CombatRandom.draw(slot);
        CombatRandom.nextSeed(slot);
        CombatRandom.gameSeed(12, slot);
        CombatRandom.shuffle(new ArrayList<>(List.of(1, 2, 3)), slot);
      }
      return CombatRandom.fingerprint();
    } finally {
      CombatRandom.finish();
    }
  }

  public static void main(String[] args) throws Exception {
    inactive();
    CombatRandom.start(42);
    reject(() -> CombatRandom.start(99));
    reject(CombatRandom::resume);
    CombatRandom.deferArcs();
    if (CombatRandom.buildArc()) throw new AssertionError("Unexpected arc geometry");
    long before = CombatRandom.fingerprint();
    var worker = new FutureTask<Void>(() -> {
      inactive();
      reject(CombatRandom::finish);
      reject(CombatRandom::deferArcs);
      reject(CombatRandom::fingerprint);
      return null;
    });
    Thread.ofPlatform().start(worker);
    worker.get();
    CombatRandom.pause();
    CombatRandom.pause();
    CombatRandom.resume();
    inactive();
    if (before != CombatRandom.fingerprint()) throw new AssertionError("Paused draw");
    CombatRandom.resume();
    if (!CombatRandom.active()) throw new AssertionError("Not resumed");
    double brightness = CombatRandom.draw(Domain.DAMAGE_LIGHT.ordinal());
    if (brightness != SimulationRandomStream.named(42, "DAMAGE_LIGHT").nextDouble()
        || CombatRandom.fingerprint() == before
        || CombatRandom.draw(Domain.RENDER.ordinal()) != SimulationRandomStream.named(42, "RENDER").nextDouble())
      throw new AssertionError("Damage brightness must be counted separately from the EMP timer");
    CombatRandom.pause();
    reject(CombatRandom::finish);
    // Compare against the original v16 runner with the same sequence of RC10 channel names.
    long first = sample(42);
    if (first != 0x1eb65abcad2a6e53L || sample(79) != 0xf09a203bd891137bL || sample(42) != first)
      throw new AssertionError("RC10 stream mismatch");
  }
}
