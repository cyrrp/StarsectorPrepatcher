package com.fs.starfarer.api;

import static com.fs.starfarer.api.StarsectorPrepatcherHooks.privateVarHandle;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.campaign.*;
import com.fs.starfarer.campaign.rules.Memory;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;

/** Only the hyperspace mode is sampled once. Earlier callbacks can move the player or the camera. */
public final class StarsectorPrepatcherPointSleep {
  private StarsectorPrepatcherPointSleep() {}

  private static final VarHandle MARKET, TEXT, RESTORED, EXPIRY, REQUIRE, FADE, OPEN, CONTACTS, PREVIOUS;

  static {
    try {
      MARKET = privateVarHandle(BaseCampaignEntity.class, "market");
      TEXT = privateVarHandle(BaseCampaignEntity.class, "floatingText");
      RESTORED = privateVarHandle(Memory.class, "restored");
      EXPIRY = privateVarHandle(Memory.class, "expire");
      REQUIRE = privateVarHandle(Memory.class, "require");
      FADE = privateVarHandle(JumpPoint.class, "fader");
      OPEN = privateVarHandle(JumpPoint.class, "sinceOpened");
      CONTACTS = privateVarHandle(SensorContactIndicatorManager.class, "sensorInds");
      PREVIOUS = privateVarHandle(SensorContactIndicatorManager.class, "prevLevel");
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  public static boolean begin(BaseLocation location) {
    return location.getClass() == Hyperspace.class && location.isHyperspaceMode();
  }

  public static boolean sleepPointOrAsteroid(boolean hyperspace, BaseLocation location, CampaignEntity entity,
      float amount) {
    return hyperspace ? sleep(true, location, entity, amount) : sleepAsteroid(false, location, entity, amount);
  }

  /** Motion stays in BaseLocation. Keep the two non-visual updates of an ordinary remote asteroid here. */
  public static boolean sleepAsteroid(boolean hyperspace, BaseLocation location, CampaignEntity entity, float amount) {
    if (hyperspace || entity.getClass() != CampaignAsteroid.class || location.getClass() != StarSystem.class
        || !(amount > 0 && Float.isFinite(amount)) || !CampaignEngine.hasInstance()) return false;
    var current = CampaignEngine.getInstance().getCurrentLocation();
    if (current == null || current == location) return false;
    var rock = (CampaignAsteroid) entity;
    var orbit = rock.getOrbit();
    if (orbit == null || orbit.getClass() != CircularOrbit.class || rock.isDiscoverable()
        || MARKET.get(rock) != null || TEXT.get(rock) != null) return false;
    var scripts = rock.getScripts();
    if (scripts == null || !scripts.isEmpty()) return false;
    rock.getMemoryWithoutUpdate().advance(amount);
    rock.setFacing(rock.getFacing() + rock.getRotation() * amount);
    return true;
  }

  static boolean settled(BaseCampaignEntity point) {
    if (point.isDiscoverable() || point.hasSensorProfile() || point.hasSensorStrength()) return false;
    var scripts = point.getScripts();
    if (scripts == null || !scripts.isEmpty() || MARKET.get(point) != null || TEXT.get(point) != null) return false;

    var memory = point.getMemoryWithoutUpdate();
    if (memory.getClass() != Memory.class || !(boolean) RESTORED.get(memory)
        || !((List<?>) EXPIRY.get(memory)).isEmpty() || !((LinkedHashMap<?, ?>) REQUIRE.get(memory)).isEmpty())
      return false;
    if (!point.getSensorFader().isFadedIn() || !point.getSensorContactFader().isFadedIn()) return false;
    var contact = point.getContactIndicator();
    if (contact.getClass() != SensorContactIndicatorManager.class || CONTACTS.get(contact) != null
        || PREVIOUS.get(contact) != null) return false;

    if (point instanceof JumpPoint jump) {
      var fade = (Fader) FADE.get(jump);
      if (fade == null || !fade.isIdle()
          || !(fade.isFadedOut() || (fade.isFadedIn() && (float) OPEN.get(jump) > 5f))) return false;
    }
    return true;
  }

  public static boolean sleep(boolean hyperspace, BaseLocation location, CampaignEntity entity, float amount) {
    if (!hyperspace || (entity.getClass() != JumpPoint.class && entity.getClass() != NascentGravityWell.class)
        || !(amount > 0 && Float.isFinite(amount))) return false;
    var point = (BaseCampaignEntity) entity;
    if (!CampaignEngine.hasInstance() || !settled(point)) return false;
    var engine = CampaignEngine.getInstance();
    if (engine.isPaused() || engine.getCurrentLocation() != location || point.getContainingLocation() != location)
      return false;
    var fleet = engine.getPlayerFleet();
    if (fleet == null || fleet.getContainingLocation() != location) return false;
    var player = fleet.getLocation();
    var pos = point.getLocation();
    if (player == null || pos == null) return false;
    float x = pos.x - player.x, y = pos.y - player.y;
    float distanceSq = x * x + y * y;
    if (!(distanceSq > 6000f * 6000f && Float.isFinite(distanceSq))) return false;

    var view = engine.getViewport();
    float radius = point.getRadius(), extra = 100f;
    if (view == null || !(radius >= 0)) return false;
    if (point instanceof JumpPoint) {
      extra = Math.max(radius * 1.75f + 1000f, radius * 1.75f * 2.2f);
    }
    return !view.isNearViewport(pos, radius + extra);
  }
}
