import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Stream separation across combat, first-load and mid-campaign reload. */
public final class CampaignReloadCheck {
  private static void reject(Runnable test) {
    try {
      test.run();
    } catch (IllegalStateException expected) {
      return;
    }
    throw new AssertionError("Invalid campaign reload accepted");
  }

  private static List<String> resume(boolean load) throws Exception {
    var table = Path.of("resumed-" + load);
    CampaignRandom.start(42L);
    try {
      reject(CampaignRandom::enterCheckpointReload);
      CampaignRandom.draw("same-site");
      CampaignRandom.enterSimulation();
      CampaignRandom.draw("same-site");
      CampaignRandom.enterEncounter();
      reject(CampaignRandom::enterCheckpointReload);
      CampaignRandom.leaveEncounter();
      if (load) {
        CampaignRandom.enterCheckpointReload();
        reject(CampaignRandom::enterCheckpointReload);
        for (int i = 0; i < 10; i++) CampaignRandom.draw("same-site");
        CampaignRandom.enterSimulation();
        reject(CampaignRandom::enterCheckpointReload);
      }
      CampaignRandom.draw("same-site");
    } finally {
      CampaignRandom.finish(table);
    }
    return Files.readAllLines(table);
  }

  private static List<String> streams(int draws) throws Exception {
    var table = Path.of("streams-" + draws);
    CampaignRandom.start(42L);
    try {
      CampaignRandom.draw("same-site");
      if (draws > 0) {
        CampaignRandom.enterReload();
        reject(CampaignRandom::enterReload);
        for (int i = 0; i < draws; i++) CampaignRandom.draw("same-site");
      }
      CampaignRandom.enterSimulation();
      reject(CampaignRandom::enterReload);
      CampaignRandom.draw("same-site");
    } finally {
      CampaignRandom.finish(table);
    }
    return Files.readAllLines(table);
  }

  private static long commander(int previous) throws Exception {
    var table = Path.of("contact-" + previous);
    CampaignRandom.start(42L);
    try {
      CampaignRandom.enterSimulation();
      for (int i = 0; i < previous; i++) CampaignRandom.nextSeed("officer");
      long result = CampaignRandom.contact(101L, () -> CampaignRandom.nextSeed("officer"));
      if (CampaignRandom.draws("contact/101/officer") != 2) throw new AssertionError("Wrong encounter stream");
      if (CampaignRandom.draws("officer") != previous * 2L) throw new AssertionError("Advanced ambient officers");
      reject(() -> CampaignRandom.contact(202L, () -> {
        throw new IllegalStateException("failed spawn");
      }));
      CampaignRandom.nextSeed("officer");
      if (CampaignRandom.draws("officer") != (previous + 1) * 2L) throw new AssertionError("Leaked contact scope");
      return result;
    } finally {
      CampaignRandom.finish(table);
    }
  }

  public static void main(String[] args) throws Exception {
    if (commander(0) != commander(21)) throw new AssertionError("Encounter depends on unrelated officer rolls");
    var uninterrupted = resume(false);
    var resumed = resume(true);
    if (resumed.size() != 4 || !resumed.get(2).startsWith("reload\tsame-site\t20\t")
        || !uninterrupted.equals(List.of(resumed.get(0), resumed.get(1), resumed.get(3))))
      throw new AssertionError("Checkpoint reset the live simulation streams");
    var original = streams(0);
    for (int draws : new int[]{1, 41}) {
      var loaded = streams(draws);
      // Random.nextDouble requests 26 bits and 27 bits for every draw.
      if (loaded.size() != 4 || !loaded.get(2).startsWith("reload\tsame-site\t" + 2 * draws + "\t")
          || !original.equals(List.of(loaded.get(0), loaded.get(1), loaded.get(3))))
        throw new AssertionError("Reload altered other phases " + loaded);
    }
    System.out.println("PASS reload stream separation");
  }
}
