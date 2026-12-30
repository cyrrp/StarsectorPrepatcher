import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.CombatFleetManager.DeploymentSpec;
import com.starsector.prepatcher.headless.core.CampaignRoster;
import java.lang.reflect.Proxy;
import java.util.List;

/** Real RC10 DeploymentSpec and roster, with the no-assets member constructor from CampaignObservationCheck. */
public final class DeploymentCheck {
  private static final class Member extends FleetMember {
    float dp;
    boolean ready = true, station;
    Member(float dp) {
      super(0, "sameHull", FleetMemberType.SHIP);
      this.dp = dp;
    }
    public boolean canBeDeployedForCombat() {
      return ready;
    }
    public boolean isStation() { return station; }
    public float getDeploymentPointsCost() { return dp; }
  }

  private static ShipAPI ship(int owner, boolean locked) {
    return (ShipAPI) Proxy.newProxyInstance(ShipAPI.class.getClassLoader(), new Class<?>[]{ShipAPI.class},
        (proxy, m, args) -> switch (m.getName()) {
          case "getOwner" -> owner;
          case "isAlive" -> true;
          case "isShuttlePod" -> false;
          case "controlsLocked" -> locked;
          default -> throw new AssertionError(m);
        });
  }

  private static DeployedFleetMemberAPI entry(FleetMemberAPI member, ShipAPI ship) {
    var type = DeployedFleetMemberAPI.class;
    return type.cast(
        Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, m, args) -> switch (m.getName()) {
          case "getShip" -> ship;
          case "getMember" -> member;
          default -> throw new AssertionError(m);
        }));
  }

  private static CombatFleetManagerAPI fleet(int max, int used, List<FleetMemberAPI> reserves,
      DeployedFleetMemberAPI... entries) {
    var type = CombatFleetManagerAPI.class;
    var deployed = List.of(entries);
    return type.cast(
        Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, m, args) -> switch (m.getName()) {
          case "getReservesCopy" -> reserves;
          case "getDeployedCopyDFM" -> deployed;
          case "getShipFor" -> deployed.stream().filter(d -> d.getMember() == args[0])
              .map(DeployedFleetMemberAPI::getShip).findFirst().orElse(null);
          case "getDeployedFleetMember" ->
            deployed.stream().filter(d -> d.getShip() == args[0]).findFirst().orElse(null);
          case "isDeployedStation" -> false;
          case "getMaxStrength" -> max;
          case "getCurrStrength" -> used;
          default -> throw new AssertionError(m);
        }));
  }

  private static void reject(Runnable test) {
    try {
      test.run();
    } catch (IllegalStateException expected) {
      return;
    }
    throw new AssertionError("Invalid deployment accepted");
  }

  public static void main(String[] args) {
    Member a = new Member(4), b = new Member(3);
    b.setFlagship(true, false);
    var source = List.<FleetMemberAPI>of(a, b);
    var spec = new DeploymentSpec();
    spec.Ò00000(a);
    spec.Ò00000(b);
    var enough = fleet(9, 2, List.of(b, a));
    if (spec.Ò00000() != 7 || EncounterDeployment.checkSelection(enough, source) != spec.Ò00000())
      throw new AssertionError("RC10 DP mismatch");
    reject(() -> EncounterDeployment.checkSelection(fleet(8, 2, source), source));
    reject(() -> EncounterDeployment.checkSelection(enough, List.of(b, b)));
    reject(() -> EncounterDeployment.checkSelection(enough, List.of(a, new Member(3))));
    b.ready = false;
    reject(() -> EncounterDeployment.checkSelection(enough, source));
    b.ready = true;
    b.station = true;
    reject(() -> EncounterDeployment.checkSelection(enough, source));
    b.station = false;
    b.setAlly(true);
    reject(() -> EncounterDeployment.checkSelection(enough, source));
    b.setAlly(false);
    b.dp = Float.NaN;
    reject(() -> EncounterDeployment.checkSelection(enough, source));
    b.dp = 3;

    var first = ship(0, false);
    var flag = ship(0, false);
    var drone = ship(0, false);
    var live = List.of(first, flag, drone);
    var one = entry(a, first);
    var two = entry(b, flag);
    var both = fleet(7, 7, List.of(), one, two);
    EncounterDeployment.verify(both, source, live, 0);
    EncounterDeployment.verify(fleet(4, 4, List.of(), one), List.of(a), List.of(first), 0);
    var enemy = ship(1, false);
    EncounterDeployment.verify(fleet(4, 4, List.of(), entry(a, enemy)), List.of(a), List.of(enemy), 1);
    reject(() -> EncounterDeployment.verify(both, source, live, 1));
    reject(() -> EncounterDeployment.verify(both, source, List.of(first, drone), 0));
    reject(() -> EncounterDeployment.verify(fleet(7, 7, List.of(), one, one, two), source, live, 0));
    reject(() -> EncounterDeployment.verify(fleet(7, 7, List.of(), one, entry(b, first)), source, live, 0));
    reject(() -> EncounterDeployment.verify(fleet(7, 4, List.of(b), one), source, live, 0));
    var expected = CampaignRoster.flagship(source);
    if (expected != b) throw new AssertionError("Unexpected flagship");
    EncounterDeployment.verifyFlagship(both, flag, expected);
    reject(() -> EncounterDeployment.verifyFlagship(both, first, expected));
    reject(() -> EncounterDeployment.verifyFlagship(both, drone, expected));
    var locked = ship(0, true);
    reject(() -> EncounterDeployment.verifyFlagship(fleet(7, 7, List.of(), entry(b, locked)), locked, expected));
    System.out.println("PASS deployment DP, readiness, identity, live ships and flagship");
  }
}
