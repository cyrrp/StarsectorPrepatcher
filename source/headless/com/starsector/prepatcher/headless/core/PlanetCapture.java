package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Sprite;
import com.fs.graphics.Texture;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignPlanet;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.terrain.Planet;
import com.fs.util.container.repo.ObjectRepository;
import com.starsector.prepatcher.headless.CombatView.PlanetBody;
import com.starsector.prepatcher.headless.CombatView.PlanetLight;
import com.starsector.prepatcher.headless.CombatView.PlanetMaterial;
import com.starsector.prepatcher.headless.CombatView.PlanetScene;
import com.starsector.prepatcher.headless.CombatView.PlanetShield;
import java.awt.Color;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.lwjgl.util.vector.Vector3f;

/** Snapshot RC10's bound sphere materials and lighting without advancing or rendering the planet. */
public final class PlanetCapture {
  private PlanetCapture() {}

  private static VarHandle field(Class<?> owner, String name) {
    try {
      return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflectVarHandle(owner.getDeclaredField(name));
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final VarHandle LISTS = field(ObjectRepository.class, "lists"),
      GROUND = field(Planet.class, "planetTex"), CLOUDS = field(Planet.class, "cloudTex"),
      GLOW = field(Planet.class, "glowTex"), GLOW_COLOR = field(Planet.class, "glowColor"),
      ATMOSPHERE = field(Planet.class, "atmosphereTex"), HALO = field(Planet.class, "haloSprite"),
      SHIELD = field(Planet.class, "shieldTex"), SHIELD2 = field(Planet.class, "shieldTex2"),
      LIGHT = field(Planet.class, "lightPos"), SOURCE = field(Planet.class, "lightSourceLocation"),
      OVERRIDE = field(Planet.class, "lightColorOverride"), SECOND = field(Planet.class, "secondLightLocation"),
      SECOND_COLOR = field(Planet.class, "secondLightColor"),
      CAMPAIGN_SECOND = field(CampaignPlanet.class, "secondLightLocation"),
      CAMPAIGN_SECOND_COLOR = field(CampaignPlanet.class, "secondLightColor");

  private static PlanetMaterial material(Texture texture, Color tint) {
    if (texture == null || texture.getTextureID() <= 0) return PlanetMaterial.NONE;
    return new PlanetMaterial(texture.getTextureID(), tint.getRGB());
  }

  private static PlanetShield shield(Texture texture, Color tint, float thickness) {
    if (texture == null) return PlanetShield.NONE;
    var material = material(texture, tint == null ? Color.WHITE : tint);
    return material.id() == 0 ? PlanetShield.NONE : new PlanetShield(material, thickness);
  }

  private static PlanetLight light(Vector3f at, Color color) {
    return at == null ? new PlanetLight(0, 0, 0, -1)
        : new PlanetLight(at.x, at.y, at.z, color == null ? -1 : color.getRGB());
  }

  /** The campaign renderer uses the same RC10 Planet object. No live references leave the owner. */
  public static PlanetBody body(Planet p) {
    return body(p, 0, (Vector3f) SOURCE.get(p), (Color) OVERRIDE.get(p),
        (Vector3f) SECOND.get(p), (Color) SECOND_COLOR.get(p));
  }

  private static PlanetBody body(Planet p, int flags, Vector3f source, Color override,
      Vector3f second, Color secondColor) {
    var spec = p.getSpec();
    var pos = p.getLocation();
    flags |= (p.isBackgroundPlanet() ? PlanetBody.BACKGROUND : 0) | (p.isStar() ? PlanetBody.STAR : 0)
        | (p.isAdditiveBlend() ? PlanetBody.ADDITIVE : 0) | (spec.isUseReverseLightForGlow() ? PlanetBody.REVERSE_GLOW : 0)
        | (source != null ? PlanetBody.ABSOLUTE_LIGHT : 0) | (second != null ? PlanetBody.SECOND_LIGHT : 0)
        | (override != null ? PlanetBody.LIGHT_COLOR : 0);
    float radius = p.getRadius() * p.getScale();
    // renderSphere checks the fraction before applying the minimum, even for a nonzero minimum.
    float width = spec.getAtmosphereThickness() > 0
        ? Math.max(p.getRadius() * spec.getAtmosphereThickness(), spec.getAtmosphereThicknessMin()) * p.getScale() : 0;
    float haloRadius = p.isStar() ? p.getHaloRadius() * p.getScale() : 0;
    // renderStarGlow replaces the sprite's current tint before drawing it.
    var halo = haloRadius > radius ? material(((Sprite) HALO.get(p)).getTexture(), spec.getCoronaColor())
        : PlanetMaterial.NONE;
    return new PlanetBody(flags, p.getDetail(), pos.x, pos.y, radius, p.getTilt(), p.getPitch(),
        p.getAngle(), p.getCloudAngle(), light(source == null ? (Vector3f) LIGHT.get(p) : source, override),
        light(second, secondColor), material((Texture) GROUND.get(p), spec.getPlanetColor()),
        material((Texture) CLOUDS.get(p), spec.getCloudColor()), material((Texture) GLOW.get(p), (Color) GLOW_COLOR.get(p)),
        width > 0 ? material((Texture) ATMOSPHERE.get(p), spec.getAtmosphereColor()) : PlanetMaterial.NONE,
        halo, width, haloRadius > radius ? haloRadius : 0,
        shield((Texture) SHIELD.get(p), spec.getShieldColor(), spec.getShieldThickness()),
        shield((Texture) SHIELD2.get(p), spec.getShieldColor2(), spec.getShieldThickness2()));
  }

  public static PlanetScene snapshot(CombatEngine engine) {
    // ObjectRepository.getList would install an empty list in scenes without planets.
    var list = (List<?>) ((Map<?, ?>) LISTS.get(engine.getObjects())).get(Planet.class);
    if (list == null || list.isEmpty()) return PlanetScene.EMPTY;
    var bodies = new ArrayList<PlanetBody>(list.size());
    for (var p : list) bodies.add(body((Planet) p));
    return new PlanetScene(engine.getMapWidth(), engine.getMapHeight(), engine.getPlanetBgWidth(),
        engine.getPlanetBgHeight(), bodies);
  }

  // The two stages of RC10 culling use different positions. Orbital motion can put the
  // sector entity one step ahead of the graphics used by renderSphere and renderStarGlow.
  private static boolean visible(CampaignPlanet entity, CombatViewport viewport) {
    var p = entity.getGraphics();
    if (!p.isStar() && !viewport.isNearViewport(entity.getLocation(), entity.getRadius() + 1000)) return false;
    var spec = p.getSpec();
    float atmosphere = Math.max(p.getRadius() * spec.getAtmosphereThickness(), spec.getAtmosphereThicknessMin());
    float radius = p.getRadius() * p.getScale();
    if (viewport.isNearViewport(p.getLocation(), radius + atmosphere * p.getScale())) return true;
    if (!p.isStar()) return false;
    float halo = p.getHaloRadius() * p.getScale();
    return halo > radius && viewport.isNearViewport(p.getLocation(), halo + 550);
  }

  // CampaignPlanet.render updates the two lights just before drawing. Sample their inputs
  // directly instead of changing the owner's graphics or relying on a previous render.
  private static PlanetBody campaignBody(CampaignPlanet entity, int index) {
    var p = entity.getGraphics();
    var light = entity.getLightSource();
    Vector3f source = null;
    Color override = null;
    if (light != null && !p.isStar()) {
      var pos = entity.getLocation();
      if (light.hasTag("ambient_ls")) {
        source = new Vector3f(pos.x, pos.y, entity.getRadius() * 2);
      } else {
        var at = light.getLocation();
        var location = entity.getContainingLocation();
        float height = location == null || location.getLightHeight() == null ? 1
            : 1.5f * location.getLightHeight().getBrightness() - .5f;
        float dx = pos.x - at.x, dy = pos.y - at.y;
        source = new Vector3f(at.x, at.y, (float) Math.sqrt(dx * dx + dy * dy) * .75f * height);
      }
      override = entity.getLightColor();
    } else if (light != null) {
      override = (Color) OVERRIDE.get(p);
    }
    return body(p, campaignNumber(index), source, override, (Vector3f) CAMPAIGN_SECOND.get(entity),
        (Color) CAMPAIGN_SECOND_COLOR.get(entity));
  }

  // PLN1 reserves the low byte for flags. Zero in the high 24 bits means combat.
  private static int campaignNumber(int index) {
    if (index >= 0xffffff) throw new IllegalArgumentException("Invalid campaign planet index");
    return (index + 1) << 8;
  }

  public static PlanetScene snapshot(CampaignEngine engine) {
    // getPlanets() reads this registration order, installing an empty list in hyperspace.
    var objects = engine.getCurrentLocation().getObjects();
    var list = (List<?>) ((Map<?, ?>) LISTS.get(objects)).get(CampaignPlanet.class);
    if (list == null || list.isEmpty()) return PlanetScene.EMPTY;
    var viewport = engine.getViewport();
    var bodies = new ArrayList<PlanetBody>();
    for (int i = 0; i < list.size(); i++) {
      var planet = (CampaignPlanet) list.get(i);
      if (visible(planet, viewport)) bodies.add(campaignBody(planet, i));
    }
    return bodies.isEmpty() ? PlanetScene.EMPTY
        : new PlanetScene(viewport.getVisibleWidth(), viewport.getVisibleHeight(), 0, 0, bodies);
  }
}
