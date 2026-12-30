import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI.CargoItemType;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.campaign.fleet.*;
import com.fs.starfarer.campaign.ui.trade.CargoItemStack;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.O00o;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.CampaignView;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Read the same pending RC10 fleet twice, then change it after publication. */
final class CampaignReadGate {
  private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
    var field = owner.getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  private static CargoItemStack stack(CargoData cargo, String id, float amount) throws Exception {
    var stack = new CargoItemStack(CargoItemType.RESOURCES, cargo);
    stack.setData(id);
    field(CargoItemStack.class, "size").setFloat(stack, amount);
    cargo.getStacks().add(stack);
    return stack;
  }

  static void check() throws Exception {
    var data = new FleetData(null, null);
    var cargo = (CargoData) field(FleetData.class, "cargo").get(data);
    cargo.getCredits().set(17f);
    stack(cargo, "crew", 5.75f);
    stack(cargo, "food", 19f);
    var broken = stack(cargo, "crew", Float.NaN);
    stack(cargo, "crew", 3.75f);
    var dormant = new FleetMember(1, "ship", FleetMemberType.SHIP);
    dormant.setId("s%\t\n\r");
    var fitted = new FleetMember(2, "fitted", FleetMemberType.SHIP);
    fitted.setId("fitted");
    var hull = new O00o("hull");
    hull.setHullId("hull");
    var variant = new HullVariantSpec("active", hull);
    variant.getPermaMods().addAll(List.of("z_mod", "a\tmod"));
    fitted.setSavedVariant(new HullVariantSpec("saved", hull));
    field(FleetMember.class, "variant").set(fitted, variant);
    field(FleetMember.class, "repairTracker").set(fitted, new RepairTracker(fitted));
    var status = new FleetMemberStatus(fitted);
    status.setHullFraction(0, .75f);
    field(FleetMember.class, "status").set(fitted, status);
    var list = data.getMembersNoSync();
    list.addAll(List.of(dormant, new FleetMember(0, "slot", FleetMemberType.NULL), fitted));
    data.setSyncNeeded();

    var position = new Vector2f(2, 3);
    var fleet = WorldCheck.stub(CampaignFleetAPI.class, (p, f, a) -> switch (f.getName()) {
      case "getFleetData" -> data;
      case "getLocation", "getVelocity" -> position;
      case "getContainingLocation" -> null;
      case "getFacing" -> 0f;
      default -> throw new AssertionError(f);
    });
    var economy = WorldCheck.stub(EconomyAPI.class, (p, f, a) -> switch (f.getName()) {
      case "getMarketsCopy" -> List.of();
      default -> throw new AssertionError(f);
    });
    var sector = WorldCheck.stub(SectorAPI.class, (p, f, a) -> switch (f.getName()) {
      case "getEconomy" -> economy;
      case "getPlayerFleet" -> fleet;
      case "getStarSystems" -> List.of();
      default -> throw new AssertionError(f);
    });
    var snapshot = new CampaignSession.Snapshot(0, 0, CampaignSession.Stop.READY, false, null, null, 0, 0);
    var read = CampaignView.class.getDeclaredMethod("read", CampaignSession.Snapshot.class, SectorAPI.class);
    read.setAccessible(true);
    var first = (CampaignView) read.invoke(null, snapshot, sector);
    if (!first.equals(read.invoke(null, snapshot, sector)) || !data.isNeedsSync() || list != data.getMembersNoSync()
        || list.size() != 3 || first.player().crew() != 9
        || !Float.isNaN(field(CargoItemStack.class, "size").getFloat(broken)))
      throw new AssertionError(first);
    for (String name : List.of("status", "captain", "variant", "repairTracker"))
      if (field(FleetMember.class, name).get(dormant) != null) throw new AssertionError(name);

    // A later read falls back to savedVariant. The previous view must keep the actual variant and order.
    field(FleetMember.class, "variant").set(fitted, null);
    if (!"saved".equals(((CampaignView) read.invoke(null, snapshot, sector)).player().members().get(1).variant()))
      throw new AssertionError("saved variant");
    dormant.setId("changed");
    status.setHullFraction(0, .5f);
    variant.getPermaMods().clear();
    cargo.getCredits().set(0);
    position.x = 5;
    var path = Files.createTempFile("campaign-view", ".tsv");
    try {
      try (var writer = new SectorWriter(path)) {
        writer.commit(first, "initial");
      }
      var rows = Files.readAllLines(path);
      if (!rows.getFirst().equals("SECTOR\t3\t60\t144000")
          || !rows.get(2).equals("PLAYER\t-\t2.0\t3.0\t2.0\t3.0\t0.0\t17.0\t9\t2")
          || !rows.get(3).equals("MEMBER\t0\t=s%25%09%0A%0D\t-\t-\t-\t-\t-\t0")
          || !rows.get(4).equals("MEMBER\t1\t=fitted\t-\t=active\t0.5\t0.75\t=hull\t2\t=z_mod\t=a%09mod"))
        throw new AssertionError(rows);
    } finally {
      Files.delete(path);
    }
    var size = field(CargoItemStack.class, "size");
    if (cargo.getCrew() != 9 || size.getFloat(broken) != 0f)
      throw new AssertionError("RC10 crew getter no longer normalizes malformed stacks");
    System.out.println("PASS pending fleet, raw cargo, uninitialized data, saved variant and detached sector v3");
  }
}
