import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.characters.CharacterCreationData;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Random;

/** RC10 and Wide Horizons both skip Random.setSeed when CharacterCreationData.getSeed() <= 0. */
record CampaignSeed(long value) {
  CampaignSeed {
    if (value <= 0) throw new IllegalArgumentException("Expected a positive campaign seed");
  }

  void configure(CharacterCreationData cc) {
    cc.setSeed(value);
    cc.setSeedString("MN-" + value);
    if (cc.getSeed() != value || !cc.getSeedString().equals("MN-" + value))
      throw new IllegalStateException("Campaign seed did not reach character creation");
  }

  // The generator is shared by the entry point, mod callbacks and constellation generator.
  // Compare its state without drawing a value or assuming a particular private JDK field.
  static String fingerprint(Random random) {
    if (random == null || random.getClass() != Random.class) return "unknown";
    var bytes = new ByteArrayOutputStream();
    try (var stream = new ObjectOutputStream(bytes)) {
      stream.writeObject(random);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return Integer.toHexString(Arrays.hashCode(bytes.toByteArray()));
  }

  void report(String stage, CharacterCreationData cc, SectorAPI sector, Random random) {
    var systems = sector.getStarSystems();
    long generated = systems.stream().filter(StarSystemAPI::isProcgen).count();
    System.out.printf("[Campaign] stage=%s seed=%d ccSeed=%d seedString=%s whSeed=%s starRng=%s procgen=%d other=%d%n",
        stage, value, cc.getSeed(), sector.getSeedString(), sector.getPersistentData().get("$wh_seed"),
        fingerprint(random), generated, systems.size() - generated);
  }
}
