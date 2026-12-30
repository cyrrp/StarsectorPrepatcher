import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.util.MutableValue;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Exercise the values actually read from the campaign API and the optional reload stream boundary. */
public final class CampaignReloadCheck {
  private static <T> T fixture(Class<T> type, String changed) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
      String name = method.getName();
      int delta = changed.equals(type.getSimpleName() + "." + name) ? 1 : 0;
      return switch (name) {
        case "getPlayerFleet", "getCargo", "getFleetData", "getVariant", "getContainingLocation", "getClock",
            "getEconomy" ->
          fixture(method.getReturnType(), changed);
        case "getLocation" -> new Vector2f(changed.equals("x") ? 1 : 0, changed.equals("y") ? -1 : 0);
        case "getCredits" -> new MutableValue(500 + delta);
        case "getTimestamp" -> 123L + delta;
        case "getMembersListCopy" -> List.of(fixture(FleetMemberAPI.class, changed));
        case "getId", "getSpecId", "getHullVariantId" -> name + delta;
        case "getStarSystems", "getMarketsCopy" -> delta == 1 ? List.of() : List.of("one");
        default -> throw new AssertionError(method);
      };
    }));
  }

  private static void reject(Runnable test) {
    try {
      test.run();
    } catch (IllegalStateException expected) {
      return;
    }
    throw new AssertionError("Invalid campaign reload accepted");
  }

  private static CampaignReload.Start read(String changed) {
    var sector = fixture(SectorAPI.class, changed);
    var fleet = sector.getPlayerFleet();
    return CampaignReload.Start.read(sector, fleet.getFleetData().getMembersListCopy().stream(),
        fleet.getCargo().getCredits().get());
  }

  private static void start() {
    var before = read("");
    before.check(read(""));
    for (String change : List.of("x", "y", "CargoAPI.getCredits", "CampaignClockAPI.getTimestamp",
        "SectorAPI.getStarSystems", "EconomyAPI.getMarketsCopy", "LocationAPI.getId", "FleetMemberAPI.getId",
        "FleetMemberAPI.getSpecId", "ShipVariantAPI.getHullVariantId")) {
      var after = read(change);
      reject(() -> before.check(after));
      if (List.of("CargoAPI.getCredits", "SectorAPI.getStarSystems", "EconomyAPI.getMarketsCopy").contains(change))
        before.checkPlayer(after);
      else reject(() -> before.checkPlayer(after));
    }
    var after = new CampaignReload.Start(before.ships(), before.location(), before.x(), before.y(), before.timestamp(),
        69607f, before.systems() + 2, before.markets() + 2);
    reject(() -> before.check(after));
    before.checkPlayer(after);
    reject(() -> before.checkPlayer(new CampaignReload.Start(before.ships(), before.location(), -0f, before.y(),
        before.timestamp(), after.credits(), after.systems(), after.markets())));
  }

  private static void movement() {
    var empty = new com.starsector.prepatcher.headless.core.CampaignView.Member("id", "spec", "variant", .7f, null, "hull",
        List.of("test"));
    var full = CampaignReload.Active.restoredStatus(empty);
    var damaged = new com.starsector.prepatcher.headless.core.CampaignView.Member("id", "spec", "variant", .7f,
        Math.nextDown(1f), "hull", List.of("test"));
    if (full.firstHullFraction() != 1f || empty.firstHullFraction() != null
        || CampaignReload.Active.restoredStatus(damaged) != damaged
        || !empty.permanentMods().equals(full.permanentMods()))
      throw new AssertionError("Lazy save status altered damage or the raw observation");
    var fleet =
        new CampaignReload.Active(new CampaignReload.Motion(30.166687f, 4f, 20f, -60f), 20f, -60f, 100, List.of());
    var before = new CampaignReload.Start(List.of(), "hyperspace", 30.500021f, 3f, 456L, 10f, 15, 20);
    var expected = new CampaignReload.Start(List.of(), "hyperspace", 30.166687f, 4f, 456L, 10f, 15, 20);
    fleet.expected(before).check(expected);
    reject(() -> fleet.expected(expected));
    reject(() -> fleet
        .expected(new CampaignReload.Start(List.of(), "hyperspace", Math.nextUp(before.x()), 3f, 456L, 10f, 15, 20)));
    reject(() -> new CampaignReload.Active(fleet.movement(), 20f, -61f, 100, List.of()).expected(before));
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
    start();
    movement();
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
    System.out.println("PASS observed campaign start values and reload stream separation");
  }
}
