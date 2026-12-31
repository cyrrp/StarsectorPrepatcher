package com.starsector.prepatcher.headless.core;

import com.fs.graphics.LayeredRenderer;
import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignEngineLayers;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.NebulaTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.StarCoronaTerrainPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignAsteroid;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignEntity;
import com.fs.starfarer.campaign.CampaignOrbitalStation;
import com.fs.starfarer.campaign.CampaignTerrain;
import com.fs.starfarer.campaign.CustomCampaignEntity;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.campaign.RingBand;
import com.fs.starfarer.campaign.SensorContactIndicatorManager;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.CampaignFleetMemberView;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.prototype.Utils;
import com.fs.starfarer.renderers.JitterRenderer;
import com.starsector.prepatcher.headless.CampaignScene.Detail;
import com.starsector.prepatcher.headless.CampaignScene.Jump;
import com.starsector.prepatcher.headless.CampaignScene.PlanetLayer;
import com.starsector.prepatcher.headless.CampaignScene.Shadow;
import com.starsector.prepatcher.headless.CombatView.OverlaySprite;
import com.starsector.prepatcher.headless.CombatView.Surface;
import java.awt.Color;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.lwjgl.util.vector.Vector2f;

/** Player-facing RC10 artwork. Construct once per sector and sample only on the campaign owner thread. */
public final class CampaignContacts {
  public record Scene(List<OverlaySprite> objects, List<Jump> jumps,
      List<Detail> details, List<OverlaySprite> indicators) {
    public Scene {
      objects = List.copyOf(objects);
      jumps = List.copyOf(jumps);
      details = List.copyOf(details);
      indicators = List.copyOf(indicators);
    }
  }

  static VarHandle field(Class<?> owner, String name) {
    try {
      return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflectVarHandle(owner.getDeclaredField(name));
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final CampaignEngineLayers[] ORDER = CampaignEngineLayers.values();
  private static final VarHandle LAYERS = field(LayeredRenderer.class, "layers"),
      FIRST = field(CustomCampaignEntity.class, "firstLayer"), SENSOR = field(BaseCampaignEntity.class, "sensorFader"),
      CONTACT = field(BaseCampaignEntity.class, "sensorContactFader"), MANAGER = field(BaseCampaignEntity.class, "scim"),
      MARKS = field(SensorContactIndicatorManager.class, "sensorInds"),
      OFFSET = field(SensorContactIndicatorManager.SensorContactIndicator.class, "offset"),
      FADE = field(SensorContactIndicatorManager.SensorContactIndicator.class, "fader"),
      SHIP = field(CampaignFleetMemberView.class, "sprite"), FACING = field(CampaignFleetMemberView.class, "facing"),
      SHIP_FADE = field(CampaignFleetMemberView.class, "fader"), JITTER = field(CampaignFleetMemberView.class, "jitterFader"),
      RENDERER = field(CampaignFleetMemberView.class, "jr"), SEED = field(JitterRenderer.class, "seed"),
      COPIES = field(CampaignFleetMemberView.class, "jitterCopies"), RANGE = field(CampaignFleetMemberView.class, "maxJitterRange"),
      JITTER_COLOR = field(CampaignFleetMemberView.class, "jitterColor"),
      ROCK = field(CampaignAsteroid.class, "sprite"), ROCK_MASK = field(CampaignAsteroid.class, "shadowMask"),
      ARROW = field(CampaignFleet.class, "arrow");

  private final Surface marker;

  public CampaignContacts() {
    var sprite = Global.getSettings().getSprite("misc", "question_mark");
    marker = new Surface(sprite.getTextureId(), 35, 35, 17.5f, 17.5f,
        sprite.getTexX(), sprite.getTexY(), sprite.getTexWidth(), sprite.getTexHeight());
  }

  // The getters can install missing faders and a contact manager. Observe only existing state.
  private static float alpha(BaseCampaignEntity entity, VarHandle handle) {
    var fader = (Fader) handle.get(entity);
    return fader != null ? fader.getBrightness() : entity.hasSensorProfile() ? 0 : 1;
  }

  static float sensor(BaseCampaignEntity entity) {
    return entity.hasSensorProfile() ? alpha(entity, SENSOR) : 1;
  }

  static Map<?, ?> layers(CampaignEngine engine) {
    return (Map<?, ?>) LAYERS.get(engine.getCurrentLocation().getRenderer());
  }

  static boolean identified(BaseCampaignEntity entity) {
    if (entity.isHidden() || !entity.isVisibleToPlayerFleet()) return false;
    var level = entity.getVisibilityLevelToPlayerFleet();
    return level == VisibilityLevel.COMPOSITION_DETAILS || level == VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS;
  }

  static int tint(Color color, float alpha) {
    return (int) (color.getAlpha() * Math.clamp(alpha, 0f, 1f)) << 24 | color.getRGB() & 0xffffff;
  }

  static OverlaySprite image(Sprite s, float x, float y, float w, float h, float angle, float alpha) {
    var surface = new Surface(s.getTexture().getTextureID(), w, h, w / 2, h / 2,
        s.getTexX(), s.getTexY(), s.getTexWidth(), s.getTexHeight());
    return new OverlaySprite(tint(s.getColor(), alpha), false, x, y, angle, surface);
  }

  // Sprite.renderAtCenter translates to its pivot, rotates, then subtracts the source centre.
  // Overlay sprites on the wire rotate about the rectangle centre.
  static void sprite(List<OverlaySprite> out, Sprite s, float x, float y, float w, float h,
      float angle, Color color, float alpha, boolean additive) {
    int argb = tint(color, alpha);
    if ((argb >>> 24) == 0 || s.getTexture() == null || s.getTexture().getTextureID() <= 0) return;
    if (s.getCenterX() != -1 && s.getCenterY() != -1) {
      float dx = w / 2 - s.getCenterX(), dy = h / 2 - s.getCenterY();
      double a = Math.toRadians(angle);
      x += (float) (dx * Math.cos(a) - dy * Math.sin(a));
      y += (float) (dy * Math.cos(a) + dx * Math.sin(a));
    }
    var surface = new Surface(s.getTexture().getTextureID(), w, h, w / 2, h / 2,
        s.getTexX(), s.getTexY(), s.getTexWidth(), s.getTexHeight());
    out.add(new OverlaySprite(argb, additive, x + s.getOffsetX(), y + s.getOffsetY(), angle, surface));
  }

  private static void fleet(List<OverlaySprite> out, CampaignFleet fleet, BaseCampaignEntity origin, float alpha) {
    var pos = origin.getLocation();
    var light = origin.getLightSource() == null ? Color.WHITE : origin.getLightColor();
    // FleetView already owns the ordered, capped set, including ships fading out of the formation.
    for (var ship : fleet.getFleetView().getViews()) {
      var s = (Sprite) SHIP.get(ship);
      float a = alpha * ((Fader) SHIP_FADE.get(ship)).getBrightness() * ship.getExtraAlphaMult();
      var jitter = (Fader) JITTER.get(ship);
      float amount = jitter == null ? 0 : jitter.getBrightness();
      float strength = (1 - amount) * (1 - amount);
      var offset = ship.getMovementModule().getLocation();
      float x = pos.x + offset.x, y = pos.y + offset.y;
      float angle = (ship.getMember().isStation() ? origin.getFacing() : (float) FACING.get(ship)) - 90;
      sprite(out, s, x, y, s.getWidth(), s.getHeight(), angle, light, a * strength, false);
      if (ship.getGlowColor().isShifted())
        sprite(out, s, x, y, s.getWidth(), s.getHeight(), angle, ship.getGlowColor().getCurr(), a * strength, true);
      if (amount > 0) {
        // The transition sets rectangular jitter. Sample this frame's seed without advancing the renderer.
        var random = new Random((long) SEED.get(RENDERER.get(ship)));
        float range = amount * (float) RANGE.get(ship);
        var color = (Color) JITTER_COLOR.get(ship);
        int copies = (int) COPIES.get(ship);
        for (int i = 0; i < copies; i++) {
          float dx = random.nextFloat() * range - range / 2, dy = random.nextFloat() * range - range / 2;
          sprite(out, s, x + dx, y + dy, s.getWidth(), s.getHeight(), angle, color, a * (1 - strength), true);
        }
      }
    }
    if (!fleet.isDespawning() && !fleet.isStationMode()
        && origin.getVisibilityLevelToPlayerFleet() != VisibilityLevel.SENSOR_CONTACT) {
      float degrees = origin.getFacing(), distance = fleet.getSelectionSize() + 5;
      float x = pos.x + (float) Math.cos(Math.toRadians(degrees)) * distance;
      float y = pos.y + (float) Math.sin(Math.toRadians(degrees)) * distance;
      var arrow = (Sprite) ARROW.get(fleet);
      var color = fleet.getIndicatorColor();
      sprite(out, arrow, x, y, 10, 10, degrees - 90, color, alpha * .5f, false);
      if (fleet.isPlayerFleet()) course(out, arrow, pos, distance, color, alpha);
    }
  }

  // CampaignFleet.renderCourseArrow uses the course widget's animated phase and inner fader.
  private static void course(List<OverlaySprite> out, Sprite arrow, Vector2f pos, float start, Color color, float alpha) {
    var ui = CampaignEngine.getInstance().getCampaignUI();
    var widget = ui == null ? null : ui.getCourseWidget();
    var target = widget == null ? null : widget.getCurrentTarget();
    if (target == null) return;
    float size = 10 * ui.getZoomFactor(), span = (size + 3) * 15;
    var end = target.getLocation();
    float remaining = Misc.getDistance(pos, end) - span - 50;
    if (remaining <= 0) return;
    alpha *= widget.getInner().getBrightness();
    if (remaining < span) alpha *= remaining / span;
    float degrees = Utils.ô00000(pos, end);
    float cos = (float) Math.cos(Math.toRadians(degrees)), sin = (float) Math.sin(Math.toRadians(degrees));
    for (int i = 0; i < 15; i++) {
      float phase = widget.getPhase() + i * (1f / 15);
      while (phase > 1) phase -= 1;
      float fade = phase < .1f ? phase / .1f : phase > .75f ? (1 - phase) / .25f : 1;
      float distance = start + size + phase * span;
      sprite(out, arrow, pos.x + cos * distance, pos.y + sin * distance, size, size, degrees - 90, color, alpha * fade, false);
    }
  }

  private static void asteroid(List<OverlaySprite> out, List<Detail> details, CampaignAsteroid rock, CombatViewport camera) {
    var p = rock.getLocation();
    if (!camera.isNearViewport(p, rock.getRadius() + 100)) return;
    float a = camera.getAlphaMult() * alpha(rock, SENSOR);
    var source = rock.getLightSource();
    var color = source != null ? rock.getLightColor() : null;
    var s = (Sprite) ROCK.get(rock);
    int before = out.size();
    sprite(out, s, p.x, p.y, s.getWidth(), s.getHeight(), rock.getFacing(), color != null ? color : Color.WHITE, a, false);
    if (out.size() > before && color != null && !source.hasTag("ambient_ls")) {
      var m = (Sprite) ROCK_MASK.get(rock);
      float angle = Misc.getAngleInDegreesStrict(p, source.getLocation());
      details.add(new Shadow(out.size(), image(m, p.x, p.y, m.getWidth(), m.getHeight(), angle, a)));
    }
  }

  private static void entity(List<OverlaySprite> out, CampaignEngineLayers layer, BaseCampaignEntity e,
      CombatViewport camera) {
    var p = e.getLocation();
    float f = camera.getAlphaMult();
    if (e instanceof CampaignFleet cf) {
      // RC10 fades the previously identified hull into a sensor contact before dropping it.
      if (!camera.isNearViewport(p, 450) || cf.isHidden() || !cf.isVisibleToPlayerFleet()) return;
      f *= alpha(cf, SENSOR);
      f *= alpha(cf, CONTACT);
      if (f > 0) fleet(out, cf, cf, f);
      return;
    }
    Sprite s;
    Color light = Color.WHITE;
    if (e instanceof CustomCampaignEntity custom) {
      if (FIRST.get(custom) != layer || !custom.isShowInCampaign()) return;
      f *= alpha(custom, SENSOR) * alpha(custom, CONTACT);
      if (f <= 0) return;
      if (custom.getFleetForVisual() instanceof CampaignFleet visual) {
        if (!camera.isNearViewport(p, 450) || !identified(custom)) return;
        float brightness = visual.isHidden() ? 1 : alpha(visual, SENSOR);
        fleet(out, visual, custom, camera.getAlphaMult() * Math.min(brightness, f) * f);
        return;
      }
      s = custom.getSprite();
      if (custom.getLightSource() != null && custom.getLightColor() != null && custom.getSpec().isUseLightColor())
        light = custom.getLightColor();
    } else if (e instanceof CampaignOrbitalStation station) s = station.getSprite();
    else return;
    if (s == null || !camera.isNearViewport(p, Math.max(s.getWidth(), s.getHeight()) + 100) || !identified(e)) return;
    sprite(out, s, p.x, p.y, s.getWidth(), s.getHeight(), e.getFacing() - 90, light, f, false);
  }

  private void marks(List<OverlaySprite> out, BaseCampaignEntity e, CombatViewport camera, Color color) {
    var manager = (SensorContactIndicatorManager) MANAGER.get(e);
    if (manager == null || manager.isEmpty() || e.isPlayerFleet() || e.isHidden()
        || !camera.isNearViewport(e.getLocation(), e.getRadius() + 20)
        || e instanceof CustomCampaignEntity custom && !custom.isShowInCampaign()) return;
    // The question mark fades independently of the current detection level.
    float f = camera.getAlphaMult() * alpha(e, SENSOR);
    if (f <= 0) return;
    var pos = e.getLocation();
    for (var mark : (List<?>) MARKS.get(manager)) {
      var offset = (Vector2f) OFFSET.get(mark);
      float a = f * Math.min(1, ((Fader) FADE.get(mark)).getBrightness() / .75f);
      int argb = tint(color, a);
      if ((argb >>> 24) != 0)
        out.add(new OverlaySprite(argb, false, pos.x + offset.x, pos.y + offset.y, 0, marker));
    }
  }

  public Scene snapshot(CampaignEngine engine) {
    var camera = engine.getViewport();
    var location = engine.getCurrentLocation();
    var out = new ArrayList<OverlaySprite>();
    var jumps = new ArrayList<Jump>();
    var details = new ArrayList<Detail>();
    var indicators = new ArrayList<OverlaySprite>();
    // LayeredRenderer visits each layer in enum order and each member in insertion order.
    var layers = layers(engine);
    for (var layer : ORDER) {
      if (layer == CampaignEngineLayers.PLANETS && !out.isEmpty()) details.add(new PlanetLayer(out.size()));
      if (!(layers.get(layer) instanceof Iterable<?> entries)) continue;
      for (var item : entries) {
        if (item instanceof JumpPoint point) CampaignJumps.point(out, jumps, point, camera);
        else if (item instanceof NascentGravityWell well) CampaignJumps.well(out, well, camera);
        else if (item instanceof RingBand band) CampaignRings.ring(details, out.size(), band, camera);
        else if (item instanceof CampaignAsteroid rock && layer == CampaignEngineLayers.ASTEROIDS)
          asteroid(out, details, rock, camera);
        else if (item instanceof CampaignTerrain t && t.getPlugin() instanceof DebrisFieldTerrainPlugin debris)
          CampaignDebris.sample(out, details, t, debris, camera, camera.getAlphaMult() * alpha(t, SENSOR) * alpha(t, CONTACT));
        else if (item instanceof CampaignTerrain t && t.getPlugin() instanceof NebulaTerrainPlugin nebula)
          CampaignNebula.sample(out, nebula, layer, camera);
        else if (item instanceof CampaignTerrain t && t.getPlugin() instanceof StarCoronaTerrainPlugin corona)
          CampaignCorona.sample(details, out.size(), corona, camera);
        else if (item instanceof BaseCampaignEntity e) entity(out, layer, e, camera);
      }
    }
    var color = engine.getFaction("player").getColor();
    for (var item : location.getEntities(CampaignEntity.class))
      if (item instanceof BaseCampaignEntity e) marks(indicators, e, camera, color);
    return new Scene(out, jumps, details, indicators);
  }
}
