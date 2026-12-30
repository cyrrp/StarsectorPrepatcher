import com.fs.starfarer.api.combat.*;
import com.starsector.prepatcher.headless.CombatEffects;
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

  void commit(CombatEngineAPI engine, CombatEffects ids, int tick) throws IOException {
    long rng = SimulationRandom.fingerprint();
    out.write(tick + "\t" + Integer.toHexString(Float.floatToRawIntBits(engine.getTotalElapsedTime(false))) + "\t"
        + Long.toHexString(rng));
    hash = INITIAL;
    var ships = engine.getShips();
    add(ships.size());
    for (var ship : ships) {
      add(ids.id(ship));
      add(ship.getHullSpec().getHullId());
      motion(ship);
      add(ship.isAlive());
      add(ship.isHulk());
      add(ship.isPhased());
      add(ship.getCurrFlux());
      add(ship.getFluxTracker().getHardFlux());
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
      add(ids.id(ship));
      var armor = ship.getArmorGrid();
      if (armor != null) for (float[] row : armor.getGrid()) {
        add(row.length);
        for (float value : row) add(value);
      }
    }
    column();
    for (var ship : ships) {
      add(ids.id(ship));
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
    if (rng != SimulationRandom.fingerprint()) throw new IllegalStateException("Trace consumed simulation RNG");
  }

  @Override
  public void close() throws IOException {
    out.close();
  }
}
