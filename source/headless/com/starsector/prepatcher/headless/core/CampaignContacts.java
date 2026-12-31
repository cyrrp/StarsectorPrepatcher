package com.starsector.prepatcher.headless.core;

import com.fs.graphics.LayeredRenderer;
import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignEngineLayers;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignEntity;
import com.fs.starfarer.campaign.CampaignOrbitalStation;
import com.fs.starfarer.campaign.CustomCampaignEntity;
import com.fs.starfarer.campaign.SensorContactIndicatorManager;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.CampaignFleetMemberView;
import com.fs.starfarer.combat.CombatViewport;
import com.starsector.prepatcher.headless.CombatView.OverlaySprite;
import com.starsector.prepatcher.headless.CombatView.Surface;
import java.awt.Color;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;

/** Player-facing RC10 artwork. Construct once per sector and sample only on the campaign owner thread. */
public final class CampaignContacts {
  public record Scene(List<OverlaySprite> entities, List<OverlaySprite> fleets, List<OverlaySprite> indicators) {
    public Scene {
      entities = List.copyOf(entities);
      fleets = List.copyOf(fleets);
      indicators = List.copyOf(indicators);
    }
  }

  private static VarHandle field(Class<?> owner, String name) {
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

  private static boolean identified(BaseCampaignEntity entity) {
    if (entity.isHidden() || !entity.isVisibleToPlayerFleet()) return false;
    var level = entity.getVisibilityLevelToPlayerFleet();
    return level == VisibilityLevel.COMPOSITION_DETAILS || level == VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS;
  }

  private static int tint(Color color, float alpha) {
    return (int) (color.getAlpha() * Math.clamp(alpha, 0f, 1f)) << 24 | color.getRGB() & 0xffffff;
  }

  // Sprite.renderAtCenter translates to its pivot, rotates, then subtracts the source centre.
  // Overlay sprites on the wire rotate about the rectangle centre.
  private static void sprite(List<OverlaySprite> out, Sprite s, float x, float y, float w, float h,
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
      if (jitter != null) {
        float m = 1 - jitter.getBrightness();
        a *= m * m;
      }
      var offset = ship.getMovementModule().getLocation();
      float x = pos.x + offset.x, y = pos.y + offset.y;
      float angle = (ship.getMember().isStation() ? origin.getFacing() : (float) FACING.get(ship)) - 90;
      sprite(out, s, x, y, s.getWidth(), s.getHeight(), angle, light, a, false);
      if (ship.getGlowColor().isShifted())
        sprite(out, s, x, y, s.getWidth(), s.getHeight(), angle, ship.getGlowColor().getCurr(), a, true);
    }
    if (!fleet.isDespawning() && !fleet.isStationMode()) {
      float degrees = origin.getFacing(), distance = fleet.getSelectionSize() + 5;
      float x = pos.x + (float) Math.cos(Math.toRadians(degrees)) * distance;
      float y = pos.y + (float) Math.sin(Math.toRadians(degrees)) * distance;
      sprite(out, (Sprite) ARROW.get(fleet), x, y, 10, 10, degrees - 90, fleet.getIndicatorColor(), alpha * .5f, false);
    }
  }

  private static void entity(List<OverlaySprite> out, CampaignEngineLayers layer, BaseCampaignEntity e,
      CombatViewport camera) {
    var p = e.getLocation();
    float f = camera.getAlphaMult();
    if (e instanceof CampaignFleet cf) {
      if (!camera.isNearViewport(p, 450) || !identified(cf)) return;
      f *= alpha(cf, SENSOR) * alpha(cf, CONTACT);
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
        || e instanceof CustomCampaignEntity custom && !custom.isShowInCampaign()
        || !e.isVisibleToPlayerFleet() || e.getVisibilityLevelToPlayerFleet() == VisibilityLevel.NONE) return;
    float f = camera.getAlphaMult() * alpha(e, SENSOR);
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
    var entities = new ArrayList<OverlaySprite>();
    var fleets = new ArrayList<OverlaySprite>();
    var indicators = new ArrayList<OverlaySprite>();
    // LayeredRenderer visits each layer in enum order and each member in insertion order.
    var layers = (Map<?, ?>) LAYERS.get(location.getRenderer());
    for (var layer : ORDER) {
      if (!(layers.get(layer) instanceof Iterable<?> entries)) continue;
      var out = layer.compareTo(CampaignEngineLayers.FLEETS) < 0 ? entities : fleets;
      for (var item : entries) if (item instanceof BaseCampaignEntity e) entity(out, layer, e, camera);
    }
    var color = engine.getFaction("player").getColor();
    for (var item : location.getEntities(CampaignEntity.class))
      if (item instanceof BaseCampaignEntity e) marks(indicators, e, camera, color);
    return new Scene(entities, fleets, indicators);
  }
}
