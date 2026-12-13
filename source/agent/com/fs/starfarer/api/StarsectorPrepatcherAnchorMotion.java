package com.fs.starfarer.api;

import static com.fs.starfarer.api.StarsectorPrepatcherHooks.privateVarHandle;
import static java.lang.Float.floatToRawIntBits;

import com.fs.starfarer.campaign.BaseLocation.LocationToken;
import com.fs.starfarer.campaign.StarSystem;
import com.fs.starfarer.campaign.StarSystem.UpdateFromHyperspaceLocation;
import java.lang.invoke.VarHandle;
import org.lwjgl.util.vector.Vector2f;

public final class StarsectorPrepatcherAnchorMotion {
  private StarsectorPrepatcherAnchorMotion() {}

  private static final VarHandle TARGET, SYSTEM;

  static {
    try {
      TARGET = privateVarHandle(UpdateFromHyperspaceLocation.class, "anchorPointInHyperspace");
      SYSTEM = privateVarHandle(UpdateFromHyperspaceLocation.class, "starSystem");
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  /** False leaves the original orbit and velocity dispatch intact for token subclasses. */
  public static boolean advance(LocationToken token, float amount) {
    if (token == null || token.getClass() != LocationToken.class) return false;
    var orbit = token.getOrbit();
    if (orbit != null) {
      // makeCopy can retain a target other than the carrier of this orbit.
      if (orbit.getClass() == UpdateFromHyperspaceLocation.class && TARGET.get(orbit) == token
          && SYSTEM.get(orbit) instanceof StarSystem system && system.getClass() == StarSystem.class) {
        var to = token.getLocation();
        var from = system.getLocation();
        if (to != null && to.getClass() == Vector2f.class && from != null && from.getClass() == Vector2f.class) {
          move(to, from, amount);
          return true;
        }
      }
      token.getOrbit().advance(amount);
    }
    var location = token.getLocation();
    move(location, location, amount);
    return true;
  }

  private static void move(Vector2f to, Vector2f from, float amount) {
    // The exact token returns a fresh zero vector. Keep signed zero and non-finite arithmetic.
    float delta = 0f * amount;
    float x = from.x + delta, y = from.y + delta;
    if (floatToRawIntBits(to.x) != floatToRawIntBits(x)) to.x = x;
    if (floatToRawIntBits(to.y) != floatToRawIntBits(y)) to.y = y;
  }
}
