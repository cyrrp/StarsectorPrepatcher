import com.fs.starfarer.api.combat.*;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.*;
import org.lwjgl.util.vector.Vector2f;

/** Optional replay diagnostic. Hash only game data, in the engine's iteration order.
 * It deliberately never assigns identities or constructs presentation events. */
final class StateTrace implements AutoCloseable {
  private final BufferedWriter out;
  private static final long INITIAL = 0xcbf29ce484222325L;
  private long hash;

  StateTrace(Path path) throws IOException {
    out = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW);
    out.write("tick\telapsedBits\trng\tship\tarmor\tweapon\tprojectile\tmissile\tbeam\n");
  }

  private void add(int v) {
    hash = (hash ^ Integer.toUnsignedLong(v)) * 0x100000001b3L;
  }
  private void add(float v) {
    add(Float.floatToRawIntBits(v));
  }
  private void add(boolean v) {
    add(v ? 1 : 0);
  }
  private void add(Vector2f v) {
    add(v.x);
    add(v.y);
  }
  private void add(String value) {
    if (value == null) {
      add(-1);
      return;
    }
    add(value.length());
    for (int i = 0; i < value.length(); i++) add(value.charAt(i));
  }

  private void column() throws IOException {
    out.write('\t');
    out.write(Long.toHexString(hash));
    hash = INITIAL;
  }

  private void motion(CombatEntityAPI entity) {
    add(entity.getOwner());
    add(entity.getLocation());
    add(entity.getVelocity());
    add(entity.getFacing());
    add(entity.getAngularVelocity());
    add(entity.getHitpoints());
  }

  private void projectile(DamagingProjectileAPI shot) {
    motion(shot);
    add(shot.getProjectileSpecId());
    add(shot.getElapsed());
    add(shot.getDamageAmount());
    add(shot.didDamage());
  }

  private void aim(Vector2f point) {
    add(point != null);
    if (point != null) add(point);
  }

  private void controls(ShipAPI ship) {
    add(ship.isDefenseDisabled());
    add(ship.isShipSystemDisabled());
    add(ship.isRetreating());
    add(ship.isDirectRetreat());
    // RC10 stores the target's ID at construction. A target can be outside the registered ships.
    var target = ship.getShipTarget();
    add(target != null);
    if (target != null) add(target.getId());
    aim(ship.getMouseTarget());
    aim(ship.getShieldTarget());

    // RC10 copies the command and engine lists. computeDisabledFraction() consumes a flag.
    // Read the controller's applied movement and flameout state directly.
    var drive = ship.getEngineController();
    add(drive != null);
    if (drive == null) return;
    add(drive.isFlamingOut());
    add(drive.isDisabled());
    add(drive.isAccelerating());
    add(drive.isAcceleratingBackwards());
    add(drive.isDecelerating());
    add(drive.isTurningLeft());
    add(drive.isTurningRight());
    add(drive.isStrafingLeft());
    add(drive.isStrafingRight());
  }

  private void shipId(ShipAPI ship) {
    int id = CombatRegistry.registeredId(ship);
    if (id == 0) throw new IllegalStateException("Ship not registered by the simulation");
    add(id);
  }

  void commit(CombatEngineAPI engine, int tick) throws IOException {
    long rng = CombatRandom.fingerprint();
    out.write(tick + "\t" + Integer.toHexString(Float.floatToRawIntBits(engine.getTotalElapsedTime(false))) + "\t"
        + Long.toHexString(rng));
    hash = INITIAL;
    var ships = engine.getShips();
    add(ships.size());
    for (var ship : ships) {
      shipId(ship);
      add(ship.getHullSpec().getHullId());
      motion(ship);
      add(ship.isAlive());
      add(ship.isHulk());
      add(ship.isPhased());
      add(ship.getCurrFlux());
      var flux = ship.getFluxTracker();
      add(flux.getHardFlux());
      add(flux.isOverloaded());
      add(flux.getOverloadTimeRemaining());
      add(flux.isVenting());
      controls(ship);
      var shield = ship.getShield();
      add(shield != null);
      if (shield != null) {
        add(shield.isOn());
        add(shield.getFacing());
        add(shield.getActiveArc());
        add(shield.getRadius());
      }
      var system = ship.getSystem();
      add(system != null);
      if (system != null) {
        add(system.getState().ordinal());
        add(system.getCooldownRemaining());
        add(system.getAmmo());
      }
    }
    column();
    for (var ship : ships) {
      shipId(ship);
      var armor = ship.getArmorGrid();
      if (armor != null) for (float[] row : armor.getGrid()) {
        add(row.length);
        for (float value : row) add(value);
      }
    }
    column();
    for (var ship : ships) {
      shipId(ship);
      for (var w : ship.getAllWeapons()) {
        add(w.getId());
        add(w.getLocation());
        add(w.getCurrAngle());
        add(w.getCooldownRemaining());
        add(w.getChargeLevel());
        add(w.getAmmo());
        add(w.isDisabled());
        add(w.isFiring());
      }
    }
    column();
    for (var shot : engine.getProjectiles()) projectile(shot);
    column();
    for (var missile : engine.getMissiles()) projectile(missile);
    column();
    for (var beam : engine.getBeams()) {
      add(beam.getFrom());
      add(beam.getTo());
      add(beam.getWidth());
      add(beam.getBrightness());
      add(beam.didDamageThisFrame());
    }
    column();
    out.write('\n');
    if (rng != CombatRandom.fingerprint()) throw new IllegalStateException("Trace consumed simulation RNG");
  }

  @Override
  public void close() throws IOException {
    out.close();
  }
}
