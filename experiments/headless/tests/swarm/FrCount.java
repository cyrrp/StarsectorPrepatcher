import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.impl.combat.threat.RoilingSwarmEffect;

/** Exercise just the installed renderer's counter on the real RC10 list, without a graphics context. */
public final class FrCount extends RoilingSwarmEffect {
  public static void main(String[] args) {
    SwarmTest.check(FrCount::new, true);
  }

  public FrCount(ShipAPI ship) {
    super(ship);
  }

  @Override
  public int getNumActiveMembers() {
    return new com.genir.renderer.overrides.render.RoilingSwarmEffect() {
      { members = FrCount.this.getMembers(); }
    }.getNumActiveMembers();
  }
}
