package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import java.util.ArrayList;
import org.lwjgl.util.vector.Vector2f;

/** ApproLightPlus 0.6.2 Plague Expulsion passes both live vectors to MagicLib's battlespace effect.
 * The layer was writing velocity * elapsed back into the ship's actual position on every frame. */
public final class MagicMotion {
  private static final ArrayList<ShipAPI> ships = new ArrayList<>();
  private static final ArrayList<Move> active = new ArrayList<>();

  private static final class Move {
    final Vector2f loc, vel;
    final float duration;
    float elapsed;

    Move(Vector2f loc, Vector2f vel, float duration) {
      this.loc = loc;
      this.vel = vel;
      this.duration = duration;
    }
  }

  public static void register(ShipAPI ship) {
    if (ship != null) ships.add(ship);
  }

  // Only the simple JUST_BELOW_WIDGETS path asks. Compare current references, not coordinates or
  // identity hashes. An effect keeps the original pair even if the ship replaces either field later.
  public static ShipAPI track(Vector2f loc, Vector2f vel, float duration) {
    for (int i = ships.size() - 1; i >= 0; i--) {
      var ship = ships.get(i);
      if (ship.getLocation() == loc && ship.getVelocity() == vel) {
        active.add(new Move(loc, vel, duration));
        return ship;
      }
    }
    return null;
  }

  static void afterAdvance(CombatEngineAPI engine) {
    if (active.isEmpty()) return;
    float dt = engine.isPaused() ? 0f : engine.getElapsedInLastFrame();
    for (int i = 0; i < active.size();) {
      var m = active.get(i);
      m.elapsed += dt;
      if (m.elapsed > m.duration) {
        active.remove(i);
        continue;
      }
      m.loc.x += m.vel.x * dt;
      m.loc.y += m.vel.y * dt;
      i++;
    }
  }

  public static void reset() {
    active.clear();
    ships.clear();
  }
}
