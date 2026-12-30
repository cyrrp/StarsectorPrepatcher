import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.campaign.*;
import java.util.*;
import originem.utils.al.MyMath;

public final class WorldRelationsCheck {
  private static final String AGUSTIN = "originem.al.scripts.world.systems.Agustin";

  public static void main(String[] args) throws Exception {
    var adjust = new WorldCheck().route(AGUSTIN).getMethod("adjustRelationships", SectorAPI.class);
    var factions = new LinkedHashMap<String, FactionAPI>();
    var decisions = new LinkedHashMap<String, RepLevel>();
    for (int i = 0; i < 104; i++) {
      var id = switch (i) {
        case 0 -> "approlight";
        case 1 -> "neutral";
        case 2 -> "player";
        case 3 -> "templars";
        default -> "f" + i;
      };
      factions.put(id, WorldCheck.stub(FactionAPI.class, (p, m, a) -> switch (m.getName()) {
        case "getId" -> id;
        case "isNeutralFaction" -> id.equals("neutral");
        case "setRelationship" -> {
          if (!id.equals("approlight")) throw new AssertionError(id);
          decisions.put((String) a[0], (RepLevel) a[1]);
          yield null;
        }
        default -> throw new AssertionError(m);
      }));
    }
    var sector = WorldCheck.stub(SectorAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getFaction" -> factions.get(a[0]);
      case "getAllFactions" -> new ArrayList<>(factions.values());
      default -> throw new AssertionError(m);
    });
    for (long seed : List.of(0L, 123456L, 123457L)) {
      MyMath.RANDOM.setSeed(812L);
      var ambient = new Random(812L);
      Random ref = seed == 0 ? ambient : SimulationRandomStream.named(SimulationRandomStream.mix(seed),
          AGUSTIN.replace('.', '/') + ".adjustRelationships(Lcom/fs/starfarer/api/campaign/SectorAPI;)V/direct");
      if (seed != 0) CampaignRandom.start(seed);
      decisions.clear();
      try {
        adjust.invoke(null, sector);
      } finally {
        if (seed != 0) CampaignRandom.finish(null);
      }
      for (int i = 2; i < 104; i++) {
        float roll = ref.nextFloat();
        if (i < 4) continue;
        RepLevel expected = roll < 0.25f ? RepLevel.INHOSPITABLE : roll < 0.75f ? RepLevel.SUSPICIOUS : null;
        if (decisions.get("f" + i) != expected) throw new AssertionError(i);
      }
      if (decisions.get("templars") != RepLevel.VENGEFUL || decisions.get("player") != RepLevel.SUSPICIOUS
          || decisions.containsKey("neutral") || decisions.containsKey("approlight")
          || MyMath.RANDOM.nextLong() != ambient.nextLong())
        throw new AssertionError(decisions);
    }
    System.out.println("PASS: real Agustin neutral exemptions, conditional and fixed faction relations");
  }
}
