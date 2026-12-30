import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class EmptyStreamCheck {
  public static void main(String[] args) throws Exception {
    var table = Path.of("shuffle.tsv");
    CampaignRandom.start(42L);
    try {
      CampaignRandom.shuffle(List.of(), "no-draw");
      CampaignRandom.enterReload();
      CampaignRandom.shuffle(List.of(1), "singleton");
      CampaignRandom.enterSimulation();
      CampaignRandom.shuffle(List.of(), "empty");
      CampaignRandom.shuffle(List.of(), "combat");
      CampaignRandom.shuffle(new ArrayList<>(List.of(1, 2)), "combat");
      CampaignRandom.shuffle(List.of(3), "combat");
    } finally {
      CampaignRandom.finish(table);
    }
    var lines = Files.readAllLines(table);
    if (lines.size() != 2 || !lines.getLast().matches("simulation\tcombat\t1\t[0-9a-f]{1,16}"))
      throw new AssertionError(lines);
    System.out.println("PASS empty/singleton shuffles request no random bits");
  }
}
