import java.util.List;
public final class Types {
  public static void main(String[] args) throws Exception {
    for (var name : List.of("Ship", "MovingRay", "BeamWeaponRay", "BallisticProjectile", "PlasmaShot",
        "DamagingExplosion", "Missile")) {
      var c = Class.forName("com.fs.starfarer.combat.entities." + name, false, Types.class.getClassLoader());
      var m = c.getMethod("equals", Object.class);
      System.out.println(c.getName() + " " + m.getDeclaringClass().getName());
      if (m.getDeclaringClass() != Object.class) throw new AssertionError();
    }
  }
}
