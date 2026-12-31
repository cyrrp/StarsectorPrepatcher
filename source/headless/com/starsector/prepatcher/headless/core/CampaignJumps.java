package com.starsector.prepatcher.headless.core;

import static com.starsector.prepatcher.headless.core.CampaignContacts.*;

import com.fs.graphics.Sprite;
import com.fs.graphics.Texture;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.campaign.CampaignEngineLayers;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.shared.WormholeManager;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.DynamicRingBand;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.ui.newui.Objectsuper;
import com.fs.starfarer.util.MutatingValue;
import com.starsector.prepatcher.headless.CampaignScene.Band;
import com.starsector.prepatcher.headless.CampaignScene.Jump;
import com.starsector.prepatcher.headless.CombatView.OverlaySprite;
import com.starsector.prepatcher.headless.CombatView.PlanetBody;
import com.starsector.prepatcher.headless.CombatView.PlanetLight;
import java.awt.Color;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** RC10's ASTEROIDS wells and JUMP_POINTS artwork. Only recorded owner frames prepare the bands. */
public final class CampaignJumps {
  private CampaignJumps() {}

  private static final VarHandle WELL = field(NascentGravityWell.class, "sprite"),
      ELAPSED = field(NascentGravityWell.class, "elapsed"), MEMORY = field(BaseCampaignEntity.class, "memory"),
      FADE = field(JumpPoint.class, "fader"), BG = field(JumpPoint.class, "bgOffset"),
      DEST = field(JumpPoint.class, "destSprite"), MASK = field(JumpPoint.class, "mask"),
      ICON = field(JumpPoint.class, "planetRenderer"), CORONA = field(JumpPoint.class, "corona"),
      CORONAS = field(JumpPoint.class, "coronaData"), BANDS = field(JumpPoint.class, "bands"),
      RING = field(JumpPoint.class, "ring"), RING2 = field(JumpPoint.class, "ring2"),
      RINGS = field(JumpPoint.class, "ringData"), GLOW = field(JumpPoint.class, "glow"),
      TEXTURE = field(DynamicRingBand.class, "texture"), OFFSETS = field(DynamicRingBand.class, "offsets");
  private static final Method UPDATE;
  static {
    try {
      UPDATE = DynamicRingBand.class.getDeclaredMethod("updateOffsets");
      UPDATE.setAccessible(true);
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static float alpha(JumpPoint point, CombatViewport camera) {
    if (!point.isVisible(point.getRadius() * 1.75f * 2.2f) || !identified(point)) return 0;
    return camera.getAlphaMult() * point.getAlphaMultFromAbyssalDepth() * sensor(point);
  }

  private static float phase(JumpPoint point) {
    float a = ((Fader) FADE.get(point)).getBrightness();
    return a * a;
  }

  // JumpPoint.render sizes and lights a private visual clone, then DynamicRingBand.render
  // resizes its list of MutatingValues. Creating those values consumes the campaign RNG.
  public static void advance(CampaignEngine engine) {
    if (!(layers(engine).get(CampaignEngineLayers.JUMP_POINTS) instanceof Iterable<?> entries)) return;
    for (var item : entries) {
      if (!(item instanceof JumpPoint point) || alpha(point, engine.getViewport()) <= 0) continue;
      var icon = (Objectsuper) ICON.get(point);
      if (icon != null) {
        float size = Math.max(60, Math.min(point.getRadius() - 10, point.getRadius() * .85f));
        icon.updateLightSourceInfo();
        icon.setSize(size, size);
        icon.getPosition().setLocation(-size / 2, -size / 2);
      }
      if (phase(point) < 1) {
        try {
          for (var band : (List<?>) BANDS.get(point)) UPDATE.invoke(band);
        } catch (ReflectiveOperationException e) {
          throw new IllegalStateException(e);
        }
      }
    }
  }

  private static final Color VIOLET = new Color(175, 50, 255);

  static void well(List<OverlaySprite> out, NascentGravityWell well, CombatViewport camera) {
    var p = well.getLocation();
    float r = well.getRadius();
    if (!camera.isNearViewport(p, r + 100) || !identified(well)) return;
    float a = camera.getAlphaMult() * well.getAlphaMultFromAbyssalDepth() * sensor(well) * .25f;
    if (a <= 0) return;
    var s = (Sprite) WELL.get(well);
    var color = well.getColorOverride() == null ? VIOLET : well.getColorOverride();
    float elapsed = (float) ELAPSED.get(well);
    for (int angle = 0; angle < 360; angle += 60) {
      float t = ((float) Math.toRadians(angle * Math.PI * 2.3f) + elapsed * .25f) % ((float) Math.PI * 2);
      float x = p.x + (float) Math.cos(Math.toRadians(angle)) * (r * .95f);
      float y = p.y + (float) Math.sin(Math.toRadians(angle)) * (r * .95f);
      sprite(out, s, x, y, r * 4 * (Math.abs((float) Math.cos(t) * .75f) + .35f),
          r * 4 * (Math.abs((float) Math.sin(t) * .75f) + .35f), angle, color, a, true);
    }
  }

  private static PlanetLight relative(PlanetBody p, PlanetLight source) {
    return new PlanetLight(source.x() - p.x(), source.y() - p.y(), source.z(), source.argb());
  }

  // The icon has its own local modelview. Never send the destination's world coordinates.
  private static PlanetBody icon(Objectsuper renderer) {
    var p = PlanetCapture.body(renderer.getGraphics());
    return new PlanetBody(p.flags(), p.detail(), 0, 0, p.radius(), p.tilt(), p.pitch(), p.angle(), p.cloudAngle(),
        (p.flags() & PlanetBody.ABSOLUTE_LIGHT) == 0 ? p.primary() : relative(p, p.primary()),
        (p.flags() & PlanetBody.SECOND_LIGHT) == 0 ? p.secondary() : relative(p, p.secondary()),
        p.ground(), p.clouds(), p.glow(), p.atmosphere(), p.halo(), p.atmosphereWidth(), p.haloRadius(),
        p.shield(), p.shield2());
  }

  private static Band band(DynamicRingBand band, float alpha, boolean wormhole) {
    var tex = (Texture) TEXTURE.get(band);
    float width = band.getBandWidthInEngine() * (wormhole ? .5f : 1);
    var values = (List<?>) OFFSETS.get(band);
    int count = values.size();
    float[] offsets = new float[count];
    // RC10 passes the radian span through its degree normalizer before division.
    float step = ((float) Math.toRadians(360) + 360) % 360 / count;
    for (int i = 0; i < count; i++) {
      double t = step * i * band.getFluctuationAngleMult() + Math.toRadians(band.getWaveAngle());
      offsets[i] = ((MutatingValue) values.get(i)).getValue() * (float) Math.sin(t);
    }
    return CampaignRings.band(tex, band.getBandIndex(), band.getBandWidthInTexture(), band.getPixelsPerSegment(), count,
        tint(band.getColor(), alpha * band.getExtraAlphaMult()), band.isAdditiveBlend(),
        band.getInnerRadius(), width, band.getAngle(), offsets);
  }

  static void point(List<OverlaySprite> out, List<Jump> jumps, JumpPoint point, CombatViewport camera) {
    float a = alpha(point, camera);
    if (a <= 0) return;
    int first = out.size();
    var p = point.getLocation();
    float r = point.getRadius(), phase = phase(point);
    // isWormhole() installs an empty memory even when only reading the flag.
    var memory = (MemoryAPI) MEMORY.get(point);
    boolean wormhole = memory != null && memory.getBoolean(WormholeManager.WORMHOLE);
    float base = wormhole ? .25f : .1f;
    float scale = base + (1 - base) * phase;
    var bg = (JumpPoint.RingData) BG.get(point);
    var s = (Sprite) DEST.get(point);
    OverlaySprite mask = null, dest = null;
    if (s != null) {
      float d = r * 1.2f * scale;
      mask = image((Sprite) MASK.get(point), p.x, p.y, d, d, 0, a);
      float factor = (float) Math.sqrt(Math.sqrt(bg.xScale));
      dest = image(s, p.x + bg.xOff * scale, p.y + bg.yOff * scale, s.getWidth() * factor * scale,
          s.getHeight() * factor * scale, bg.angle, a);
    }
    var renderer = (Objectsuper) ICON.get(point);
    var body = renderer == null || phase == 0 ? null : icon(renderer);
    float diameter = r * 2 * 1.55f * 2.3f;
    if (wormhole) diameter *= .9f;
    var corona = (Sprite) CORONA.get(point);
    for (var item : (List<?>) CORONAS.get(point)) {
      var c = (JumpPoint.CoronaData) item;
      float size = diameter * ((1 + c.coronaSizeSine * .1f) * .8f) * scale;
      sprite(out, corona, p.x + c.xOff * scale, p.y + c.yOff * scale, size, size, c.angle, corona.getColor(), a, true);
    }
    List<Band> bands = List.of();
    if (phase < 1) {
      bands = new ArrayList<>(2);
      for (var item : (List<?>) BANDS.get(point))
        bands.add(band((DynamicRingBand) item, a * (1 - phase) * .75f, wormhole));
    }
    jumps.add(new Jump(first, out.size(), p.x, p.y, scale, mask, dest, body, a * phase, bands));
    if (phase > 0) {
      float step = .28320312f * diameter / 75;
      float size = r * 2 * 1.55f;
      int i = 0;
      for (var item : (List<?>) RINGS.get(point)) {
        var c = (JumpPoint.RingData) item;
        var ring = (Sprite) (i++ % 2 == 0 ? RING2 : RING).get(point);
        sprite(out, ring, p.x + c.xOff * scale, p.y + c.yOff * scale, size * c.xScale * .61f * scale,
            size * c.yScale * .61f * scale, c.angle, ring.getColor(), a * phase, true);
        size -= step;
        if (wormhole) step *= .995f;
      }
    }
    if (phase < 1) {
      float d = (r + 70) * 2 * .25f;
      if (wormhole) d *= .75f * 1.5f;
      float brightness = a * (1 - phase) * .67f * (1 - phase) * (1 - phase);
      for (int i = 0; i < 2; i++)
        sprite(out, (Sprite) GLOW.get(point), p.x, p.y, d, d, bg.angle, Color.WHITE, brightness, true);
    }
  }
}
