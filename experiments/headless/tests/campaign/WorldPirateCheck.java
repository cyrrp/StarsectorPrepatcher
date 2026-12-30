import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.util.HashMap;

public final class WorldPirateCheck {
  private static final String NAME = "data.scripts.DRAPE_FleetTransmogrifier";
  private static final String MARK = "$drape_transmogged";

  static void check() throws Exception {
    var settings = Global.getSettings();
    var values = new HashMap<Object, Object>();
    var memory = WorldCheck.stub(MemoryAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getBoolean" -> values.getOrDefault(args[0], false);
      case "get", "getString" -> values.get(args[0]);
      case "set" -> {
        values.put(args[0], args[1]);
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    var faction = WorldCheck.stub(FactionAPI.class, (p, m, args) -> values.get("faction"));
    var fleet = WorldCheck.stub(CampaignFleetAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getFaction" -> faction;
      case "getMemoryWithoutUpdate" -> memory;
      default -> throw new AssertionError(m);
    });
    var type = new WorldCheck().route(NAME);
    Global.setSettings(WorldCheck.stub(SettingsAPI.class, (p, m, args) -> 0.6f));
    Object listener;
    try {
      listener = type.getConstructor().newInstance();
    } finally {
      Global.setSettings(settings);
    }
    // A mission fleet is flagged by the real chance test, then excluded from
    // rebuilding by isNormal(). Non-pirates and prior events must cost no draw.
    values.put("$missionImportant", true);
    values.put("$fleetType", "patrolMedium");
    var report = type.getMethod("reportFleetSpawned", CampaignFleetAPI.class);
    var control = SimulationRandomStream.named(SimulationRandomStream.mix(718L),
        NAME.replace('.', '/') + ".reportFleetSpawned(Lcom/fs/starfarer/api/campaign/CampaignFleetAPI;)V/draw");
    CampaignRandom.start(718L);
    try {
      for (int i = 0; i < 128; i++) {
        values.put("faction", "independent");
        values.remove(MARK);
        report.invoke(listener, fleet);
        if (values.containsKey(MARK)) throw new AssertionError(i);
        values.put("faction", "pirates");
        values.put(MARK, true);
        report.invoke(listener, fleet);
        values.remove(MARK);
        report.invoke(listener, fleet);
        if (values.containsKey(MARK) != (control.nextDouble() <= 0.6f)) throw new AssertionError(i);
      }
    } finally {
      CampaignRandom.finish(null);
    }
    System.out.println("PASS: DRAPE pirate fleet chance and excluded factions and repeats");
  }
}
