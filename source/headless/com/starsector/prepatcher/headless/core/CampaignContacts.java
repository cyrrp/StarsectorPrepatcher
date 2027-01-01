package com.starsector.prepatcher.headless.core;

import com.fs.graphics.LayeredRenderer;
import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.campaign.CampaignEngineLayers;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.BaseTiledTerrain;
import com.fs.starfarer.api.impl.campaign.terrain.StarCoronaTerrainPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.ActionIndicator;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignAsteroid;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignOrbitalStation;
import com.fs.starfarer.campaign.CampaignTerrain;
import com.fs.starfarer.campaign.CustomCampaignEntity;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.campaign.RingBand;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.combat.CombatViewport;
import com.starsector.prepatcher.headless.CampaignScene.Detail;
import com.starsector.prepatcher.headless.CampaignScene.IndicatorLayer;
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
import org.lwjgl.util.vector.Vector2f;

/** Player-facing RC10 artwork. Construct once per sector and sample only on the campaign owner thread. */
public final class CampaignContacts {
  public record Scene(List<OverlaySprite> objects, List<Jump> jumps, List<Detail> details) {
    public Scene {
      objects = List.copyOf(objects);
      jumps = List.copyOf(jumps);
      details = List.copyOf(details);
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
      CONTACT = field(BaseCampaignEntity.class, "sensorContactFader"),
      ROCK = field(CampaignAsteroid.class, "sprite"), ROCK_MASK = field(CampaignAsteroid.class, "shadowMask");

  private static final VarHandle PINGS = field(CampaignEngine.class, "pings");

  // The getters can install missing faders. Observe only existing state.
  private static float alpha(BaseCampaignEntity entity, VarHandle handle) {
    var fader = (Fader) handle.get(entity);
    return fader != null ? fader.getBrightness() : entity.hasSensorProfile() ? 0 : 1;
  }

  private static float sensorFade(BaseCampaignEntity entity) {
    return alpha(entity, SENSOR);
  }

  private static float contactFade(BaseCampaignEntity entity) {
    return alpha(entity, CONTACT);
  }

  static float sensor(BaseCampaignEntity entity) {
    return entity.hasSensorProfile() ? sensorFade(entity) : 1;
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

  private static void asteroid(List<OverlaySprite> out, List<Detail> details, CampaignAsteroid rock, CombatViewport camera) {
    var p = rock.getLocation();
    if (!camera.isNearViewport(p, rock.getRadius() + 100)) return;
    float a = camera.getAlphaMult() * sensorFade(rock);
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

  private final WorldGeometry geometry = new WorldGeometry();

  private void entity(List<OverlaySprite> out, List<Detail> details, CampaignEngineLayers layer, BaseCampaignEntity e,
      CombatViewport camera) {
    var p = e.getLocation();
    float f = camera.getAlphaMult();
    if (e instanceof CampaignFleet cf) {
      // RC10 fades the previously identified hull into a sensor contact before dropping it.
      if (!camera.isNearViewport(p, 450) || cf.isHidden() || !cf.isVisibleToPlayerFleet()) return;
      f *= sensorFade(cf);
      f *= contactFade(cf);
      if (f > 0) geometry.draw(details, out.size(), camera, () -> cf.render(layer, camera));
      return;
    }
    Sprite s;
    Color light = Color.WHITE;
    if (e instanceof CustomCampaignEntity custom) {
      if (FIRST.get(custom) != layer || !custom.isShowInCampaign()) return;
      f *= sensorFade(custom) * contactFade(custom);
      if (f <= 0) return;
      if (custom.getFleetForVisual() instanceof CampaignFleet) {
        if (!camera.isNearViewport(p, 450) || !identified(custom)) return;
        geometry.draw(details, out.size(), camera, () -> custom.render(layer, camera));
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

  public Scene snapshot(CampaignEngine engine) {
    var camera = engine.getViewport();
    var out = new ArrayList<OverlaySprite>();
    var jumps = new ArrayList<Jump>();
    var details = new ArrayList<Detail>();
    // LayeredRenderer visits each layer in enum order and each member in insertion order.
    var layers = layers(engine);
    for (var layer : ORDER) {
      if (layer == CampaignEngineLayers.PLANETS) details.add(new PlanetLayer(out.size()));
      if (!(layers.get(layer) instanceof Iterable<?> entries)) continue;
      for (var item : entries) {
        if (item instanceof JumpPoint point) CampaignJumps.point(out, jumps, point, camera);
        else if (item instanceof NascentGravityWell well) CampaignJumps.well(out, well, camera);
        else if (item instanceof RingBand band) CampaignRings.ring(details, out.size(), band, camera);
        else if (item instanceof CampaignAsteroid rock && layer == CampaignEngineLayers.ASTEROIDS)
          asteroid(out, details, rock, camera);
        else if (item instanceof CampaignTerrain t && t.getPlugin() instanceof DebrisFieldTerrainPlugin debris)
          CampaignDebris.sample(out, details, t, debris, camera, camera.getAlphaMult() * sensorFade(t) * contactFade(t));
        else if (item instanceof CampaignTerrain t && t.getPlugin() instanceof BaseTiledTerrain)
          geometry.draw(details, out.size(), camera, () -> t.render(layer, camera));
        else if (item instanceof CampaignTerrain t && t.getPlugin() instanceof StarCoronaTerrainPlugin corona)
          CampaignCorona.sample(details, out.size(), corona, camera);
        else if (item instanceof BaseCampaignEntity e) entity(out, details, layer, e, camera);
      }
    }
    boolean hide = engine.getCampaignUI() instanceof CampaignState ui && ui.isHideUI();
    details.add(new IndicatorLayer(out.size()));
    geometry.draw(details, out.size(), camera, () -> {
      engine.getCurrentLocation().renderIndicators(camera, hide);
      for (var ping : (List<?>) PINGS.get(engine)) ((ActionIndicator) ping).render(camera);
    });
    return new Scene(out, jumps, details);
  }
}
