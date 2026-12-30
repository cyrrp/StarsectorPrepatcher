package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.util.MutableValue;
import java.lang.reflect.Proxy;
import com.fs.starfarer.api.StarsectorPrepatcherSaveStreams;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Synthetic slots in the test runner's temporary directory. No engine instance or serialization. */
public final class CampaignSaveCheck {
  private static final String NAME = "save_Test_42";
  private static final Path SAVES = Path.of("saves").toAbsolutePath();

  @FunctionalInterface
  interface Attempt {
    void run() throws IOException;
  }

  private static void reject(Attempt attempt) {
    try {
      attempt.run();
    } catch (AssertionError | IllegalStateException | IOException expected) {
      return;
    }
    throw new AssertionError("Invalid initial save accepted");
  }

  private static void zip(Path target, String entry, String content) throws IOException {
    try (var archive = new ZipOutputStream(Files.newOutputStream(target))) {
      archive.putNextEntry(new ZipEntry(entry));
      archive.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
  }

  private static void rejectChange(Runnable test) {
    try {
      test.run();
    } catch (IllegalStateException expected) {
      return;
    }
    throw new AssertionError("Invalid campaign reload accepted");
  }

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

  private static CampaignCheckpoint.Start read(String changed) {
    var sector = fixture(SectorAPI.class, changed);
    var fleet = sector.getPlayerFleet();
    return CampaignCheckpoint.Start.read(sector, fleet.getFleetData().getMembersListCopy().stream(),
        fleet.getCargo().getCredits().get());
  }

  private static void start() {
    var before = read("");
    before.check(read(""));
    for (String change : List.of("x", "y", "CargoAPI.getCredits", "CampaignClockAPI.getTimestamp",
        "SectorAPI.getStarSystems", "EconomyAPI.getMarketsCopy", "LocationAPI.getId", "FleetMemberAPI.getId",
        "FleetMemberAPI.getSpecId", "ShipVariantAPI.getHullVariantId")) {
      var after = read(change);
      rejectChange(() -> before.check(after));
      if (List.of("CargoAPI.getCredits", "SectorAPI.getStarSystems", "EconomyAPI.getMarketsCopy").contains(change))
        before.checkPlayer(after);
      else rejectChange(() -> before.checkPlayer(after));
    }
    var after = new CampaignCheckpoint.Start(before.ships(), before.location(), before.x(), before.y(),
        before.timestamp(), 69607f, before.systems() + 2, before.markets() + 2);
    rejectChange(() -> before.check(after));
    before.checkPlayer(after);
    rejectChange(() -> before.checkPlayer(new CampaignCheckpoint.Start(before.ships(), before.location(), -0f,
        before.y(), before.timestamp(), after.credits(), after.systems(), after.markets())));
  }

  private static void movement() {
    var empty = new CampaignView.Member("id", "spec", "variant", .7f, null, "hull", List.of("test"));
    var full = CampaignCheckpoint.Active.restoredStatus(empty);
    var damaged = new CampaignView.Member("id", "spec", "variant", .7f, Math.nextDown(1f), "hull", List.of("test"));
    if (full.firstHullFraction() != 1f || empty.firstHullFraction() != null
        || CampaignCheckpoint.Active.restoredStatus(damaged) != damaged
        || !empty.permanentMods().equals(full.permanentMods()))
      throw new AssertionError("Lazy save status altered damage or the raw observation");
    var fleet = new CampaignCheckpoint.Active(new CampaignCheckpoint.Motion(30.166687f, 4f, 20f, -60f), 20f, -60f, 100,
        List.of());
    var before = new CampaignCheckpoint.Start(List.of(), "hyperspace", 30.500021f, 3f, 456L, 10f, 15, 20);
    var expected = new CampaignCheckpoint.Start(List.of(), "hyperspace", 30.166687f, 4f, 456L, 10f, 15, 20);
    fleet.expected(before).check(expected);
    rejectChange(() -> fleet.expected(expected));
    rejectChange(() -> fleet.expected(
        new CampaignCheckpoint.Start(List.of(), "hyperspace", Math.nextUp(before.x()), 3f, 456L, 10f, 15, 20)));
    rejectChange(() -> new CampaignCheckpoint.Active(fleet.movement(), 20f, -61f, 100, List.of()).expected(before));
  }

  public static void main(String[] args) throws Exception {
    start();
    movement();
    Files.createDirectory(SAVES);
    Files.createDirectory(SAVES.resolve("common"));
    reject(() -> new CampaignSave().before(SAVES, "../" + NAME, true));
    reject(() -> new CampaignSave().before(SAVES, NAME, false));
    reject(() -> new CampaignSave().after(true));
    reject(() -> new CampaignSave(false).after(false));
    reject(() -> new CampaignSave(false).before(SAVES, NAME, true));
    var mid = new CampaignSave(false);
    mid.before(SAVES, NAME, false);
    reject(() -> mid.after(true));
    var active = new CampaignSave(false);
    active.before(SAVES, NAME, false);
    active.after(false);
    reject(() -> active.verify(SAVES, NAME));
    var repeat = new CampaignSave();
    repeat.before(SAVES, NAME, true);
    reject(() -> repeat.before(SAVES, NAME, true));
    var late = new CampaignSave();
    late.before(SAVES, NAME, true);
    reject(() -> late.after(false));
    var failed = new CampaignSave();
    failed.before(SAVES, NAME, true);
    failed.failed();
    reject(() -> failed.after(true));

    var save = new CampaignSave();
    save.before(SAVES, NAME, true);
    var slot = Files.createDirectory(SAVES.resolve(NAME));
    reject(() -> new CampaignSave().before(SAVES, NAME, true));
    var xml = Files.writeString(slot.resolve("campaign.xml"), "<sector/>");
    var descriptor = Files.writeString(slot.resolve("descriptor.xml"), "<descriptor/>");
    Attempt verify = () -> save.verify(SAVES, NAME);
    reject(verify);
    reject(() -> save.takeSlot(SAVES));
    save.after(true);
    verify.run();
    active.verify(SAVES, NAME);
    reject(() -> save.takeSlot(SAVES.resolve("common")));
    if (!slot.equals(save.takeSlot(SAVES))) throw new AssertionError("Unexpected reload slot");
    reject(() -> save.takeSlot(SAVES));
    reject(() -> save.verify(SAVES, "save_Test_43"));
    Files.writeString(descriptor, "");
    reject(verify);
    Files.writeString(descriptor, "<descriptor/>");
    Files.writeString(xml, "garbage");
    reject(verify);
    try (var stream = StarsectorPrepatcherSaveStreams.write(Files.newOutputStream(xml))) {
      stream.write("<sector/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    verify.run();
    Files.delete(xml);
    reject(verify);
    Files.createSymbolicLink(xml, descriptor.getFileName());
    reject(verify);
    Files.delete(xml);
    var archive = slot.resolve("campaign.zip");
    zip(archive, "other.xml", "<sector/>");
    reject(verify);
    zip(archive, "campaign.xml", "");
    reject(verify);
    zip(archive, "campaign.xml", "<sector/>");
    verify.run();
    var backup = Files.writeString(slot.resolve("descriptor.xml.bak"), "<descriptor/>");
    reject(() -> save.takeSlot(SAVES));
    Files.delete(backup);
    Files.writeString(xml, "<sector/>");
    reject(verify);
    Files.move(xml, slot.resolve("campaign.xml.inprogress"));
    reject(verify);
    reject(() -> save.after(true));
    System.out.println("PASS initial campaign save callbacks and file checks");
  }
}
