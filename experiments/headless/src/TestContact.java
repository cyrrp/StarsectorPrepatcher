import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.util.Misc;
import com.starsector.prepatcher.headless.core.CampaignRandom;

/** Single-ship campaign opponent shared by the CLI and the independent host. */
final class TestContact {
  private TestContact() {}

  static CampaignFleetAPI create(String variant, boolean seeded) {
    var sector = Global.getSector();
    var player = sector.getPlayerFleet();
    if (!seeded) return spawn(player, variant, null);
    long seed = sector.getPlayerBattleSeed();
    return CampaignRandom.contact(seed, () -> spawn(player, variant, "contact_" + Long.toUnsignedString(seed, 16)));
  }

  private static CampaignFleetAPI spawn(CampaignFleetAPI player, String variant, String contactId) {
    var factory = Global.getFactory();
    CampaignFleetAPI other;
    FleetMemberAPI member;
    if (contactId == null) {
      other = factory.createEmptyFleet("pirates", "Test contact", true);
      member = other.getFleetData().addFleetMember(variant);
    } else {
      // RC10's convenience overloads call plugins before returning. Mods derive fleet bonuses
      // from these IDs. Let the factory allocate IDs normally, then name only the test objects.
      other = factory.createEmptyFleet(Global.getSector().getFaction("pirates"), true);
      other.setId(contactId);
      other.setAI(factory.createFleetAI(other));
      other.setName("Test contact");
      other.getCommander().setFaction("pirates");
      member = factory.createFleetMember(FleetMemberType.SHIP, variant);
      member.setId(contactId + "_ship");
      other.getFleetData().addFleetMember(member);
    }
    member.getRepairTracker().setCR(0.7f);
    other.getCargo().addCrew((int) Math.ceil(member.getNeededCrew()));
    other.getFleetData().ensureHasFlagship();
    player.getContainingLocation().addEntity(other);
    var p = player.getLocation();
    other.setLocation(p.x + player.getRadius() + other.getRadius() + 10f, p.y);
    // Specify the test fleet's map seed by its actual ID before BattleCreationPluginImpl requests it.
    if (contactId != null) Misc.getSalvageSeed(other, true);
    return other;
  }
}
