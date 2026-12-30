import com.starsector.prepatcher.headless.core.ArcGeometry;
import com.starsector.prepatcher.headless.CombatEvent.Arc;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.api.combat.EmpArcEntityAPI;
import java.awt.Color;
import java.util.ArrayList;
import org.lwjgl.util.vector.Vector2f;

final class ArcChecks {
  // Supply the two possible setter results to the real getTargetLocation without
  // starting Ship's settings loader or resolving a hull and its shield.
  private static void retarget(EmpArcEntityAPI entity) throws ReflectiveOperationException {
    var target = entity.getClass().getDeclaredField("target");
    var graphic = entity.getClass().getDeclaredField("graphic");
    target.setAccessible(true);
    graphic.setAccessible(true);
    target.set(entity, null);
    ArcGeometry.retarget(graphic.get(entity), entity);
    var world = new Vector2f(930, 738);
    target.set(entity, target.getType().getConstructor(Vector2f.class).newInstance(world));
    ArcGeometry.retarget(graphic.get(entity), entity);
    world.set(0, 0);
  }

  private static CombatEntityAPI point(Vector2f position, int[] reads) {
    return RandomChecks.stub(CombatEntityAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getLocation" -> {
        reads[0]++;
        yield position;
      }
      case "getFacing" -> 37f;
      default -> throw new AssertionError(method);
    });
  }

  static void coordinates() throws ReflectiveOperationException {
    Class.forName(ArcGeometry.SYSTEM.replace('/', '.'), false, ArcChecks.class.getClassLoader()).getDeclaredMethods();
    var entity = Class.forName("com.fs.starfarer.combat.systems.EmpArcEntity").getConstructors()[0];
    var visual = Class.forName("com.fs.starfarer.combat.systems.EmpArcVisual").getConstructors()[0];
    var fringe = new Color(28, 57, 123, 46);
    var core = new Color(234, 176, 120, 213);
    var captured = new ArrayList<Arc>();
    int reference = 0, firstDamage = 0, lifetime = 0;
    long fingerprint = 0;
    for (boolean recording : new boolean[]{false, true}) {
      SimulationRandom.start(853);
      var origin = new Vector2f(-1700, 1630);
      var from = new Vector2f(-1635, 1590);
      var to = new Vector2f(1528, -127);
      int[] reads = {0};
      var anchor = point(origin, reads);
      var target = point(to, reads);
      ArcGeometry.recording(recording);
      var real = (EmpArcEntityAPI) entity.newInstance(null, from, anchor, target, DamageType.ENERGY, 5f, 20f, 5000f,
          null, 12f, fringe, core, false, null);
      real.setSingleFlickerMode(true);
      real.setWarping(.5f);
      var free = (EmpArcEntityAPI) entity.newInstance(null, from, null, target, DamageType.ENERGY, 5f, 20f, 5000f, null,
          13f, fringe, core, false, null);
      visual.newInstance(from, anchor, to, target, 14f, fringe, core, null);
      var changed = (EmpArcEntityAPI) entity.newInstance(null, from, anchor, target, DamageType.ENERGY, 5f, 20f, 5000f,
          null, 15f, fringe, core, false, null);
      retarget(changed);
      RandomChecks.require(!real.isExpired() && !free.isExpired());
      // RC10's generic target keeps a relative location in the anchored case.
      RandomChecks.require(real.getTargetLocation().x == to.x - origin.x && free.getTargetLocation().x == to.x);
      origin.set(0, 0);
      from.set(0, 0);
      to.set(0, 0);
      ArcGeometry.drain(captured::add);
      var advance = real.getClass().getMethod("advance", float.class);
      var didDamage = real.getClass().getDeclaredField("didDamage");
      didDamage.setAccessible(true);
      int tick = 0, damage = 0;
      while (!real.isExpired() && tick < 600) {
        tick++;
        advance.invoke(real, 1f / 60f);
        if (damage == 0 && didDamage.getBoolean(real)) damage = tick;
      }
      RandomChecks.require(damage > 0 && damage <= tick && real.isExpired());
      ArcGeometry.drain(captured::add);
      if (recording) {
        RandomChecks.require(reads[0] == reference && firstDamage == damage && lifetime == tick);
        RandomChecks.require(fingerprint == SimulationRandom.fingerprint());
      } else {
        reference = reads[0];
        firstDamage = damage;
        lifetime = tick;
        fingerprint = SimulationRandom.fingerprint();
        RandomChecks.require(captured.isEmpty());
      }
      SimulationRandom.report();
    }
    RandomChecks.require(captured.size() == 4);
    for (int i = 0; i < captured.size(); i++) {
      var arc = captured.get(i);
      RandomChecks.require(Math.abs(arc.x() + 1635f) < .001f && Math.abs(arc.y() - 1590f) < .001f
          && arc.toX() == (i == 3 ? 930 : 1528) && arc.toY() == (i == 3 ? 738 : -127) && arc.width() == 12f + i
          && arc.fringe() == fringe.getRGB() && arc.core() == core.getRGB());
    }
    ArcGeometry.recording(false);
    SimulationRandom.reportArcs();
  }
}
