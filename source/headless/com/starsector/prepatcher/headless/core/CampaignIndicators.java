package com.starsector.prepatcher.headless.core;

import static com.starsector.prepatcher.headless.core.CampaignContacts.*;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignEntity;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.CustomCampaignEntity;
import com.fs.starfarer.campaign.E;
import com.fs.starfarer.campaign.F;
import com.fs.starfarer.campaign.SensorContactIndicatorManager;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.util.A;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.prototype.Utils;
import com.starsector.prepatcher.headless.CampaignScene.Detail;
import com.starsector.prepatcher.headless.CampaignScene.Segment;
import com.starsector.prepatcher.headless.CampaignScene.Stroke;
import com.starsector.prepatcher.headless.CombatView.OverlaySprite;
import com.starsector.prepatcher.headless.CombatView.Surface;
import java.awt.Color;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** BaseLocation.renderIndicators draws question marks, entity outlines, then sensor sweeps. */
final class CampaignIndicators {
  private static final VarHandle MANAGER = field(BaseCampaignEntity.class, "scim"),
      MARKS = field(SensorContactIndicatorManager.class, "sensorInds"),
      OFFSET = field(SensorContactIndicatorManager.SensorContactIndicator.class, "offset"),
      FADE = field(SensorContactIndicatorManager.SensorContactIndicator.class, "fader"),
      SECONDARY = field(A.class, "ø00000"), SECTORS = field(A.class, "õ00000"),
      RANGE_FADE = field(E.class, "Ö00000"), RANGE_PHASE = field(E.class, "super"), HOVERED = field(F.class, "o00000");

  private final Surface marker;

  CampaignIndicators() {
    var sprite = Global.getSettings().getSprite("misc", "question_mark");
    marker = new Surface(sprite.getTextureId(), 35, 35, 17.5f, 17.5f,
        sprite.getTexX(), sprite.getTexY(), sprite.getTexWidth(), sprite.getTexHeight());
  }

  void sample(CampaignEngine engine, List<Detail> details, int after, List<OverlaySprite> indicators) {
    var camera = engine.getViewport();
    var color = engine.getFaction("player").getColor();
    boolean hide = engine.getCampaignUI() instanceof CampaignState ui && ui.isHideUI();
    var entities = engine.getCurrentLocation().getEntities(CampaignEntity.class);
    for (var item : entities) {
      if (!(item instanceof BaseCampaignEntity e) || e.isHidden()
          || !camera.isNearViewport(e.getLocation(), e.getRadius() + 20)
          || e instanceof CustomCampaignEntity custom && !custom.isShowInCampaign()) continue;
      marks(indicators, e, camera, color);
      if (!hide) circle(details, after, indicators.size(), e, camera);
    }
    for (var item : entities)
      if (item instanceof CampaignFleet fleet) range(details, after, indicators.size(), fleet, engine);
  }

  private void marks(List<OverlaySprite> out, BaseCampaignEntity e, CombatViewport camera, Color color) {
    var manager = (SensorContactIndicatorManager) MANAGER.get(e);
    if (manager == null || manager.isEmpty() || e.isPlayerFleet()) return;
    // The question mark fades independently of the current detection level.
    float f = camera.getAlphaMult() * sensorFade(e);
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

  // BaseLocation.renderIndicators: a normal outline plus an additive followEntity flash.
  private static void circle(List<Detail> out, int after, int markers, BaseCampaignEntity e, CombatViewport camera) {
    if (!e.isRenderCircleIndicator() || e.getRadius() <= 0 || !e.isVisibleToPlayerFleet()) return;
    float f = e.hasSensorProfile() || e.getAlwaysUseSensorFaderBrightness() != null ? sensorFade(e) : 1;
    if (e.hasSensorProfile()) f *= contactFade(e);
    if (f <= 0) return;
    f *= camera.getAlphaMult();
    if (e instanceof CampaignFleet fleet) f *= .75f + .25f * (1 - fleet.getNoCombatPulse().getBrightness());
    var ring = e.getIndicator();
    f *= ring.Object().getBrightness();
    var color = ring.Ò00000();
    int flash = (int) (255 * ring.ô00000().getBrightness() * f);
    if (color.getAlpha() * f < 1 && flash == 0) return;
    var other = (Color) SECONDARY.get(ring);
    int sectors = other == null ? 0 : Math.max(1, (int) SECTORS.get(ring));
    var p = e.getLocation();
    arc(out, after, markers, p, e.getRadius(), ring.Ô00000(), 0, 360, color, other, sectors, f * .75f, false);
    if (flash > 0)
      arc(out, after, markers, p, e.getRadius(), ring.Ô00000(), 0, 360, color, other, sectors, flash / 255f * .35f, true);
  }

  // CampaignFleet.renderSensorRange follows all entity indicators. Its three sweeps have
  // their own phase and fader, independent of the ship outlines and question marks.
  private static void range(List<Detail> out, int after, int markers, CampaignFleet fleet, CampaignEngine engine) {
    if (fleet.isHidden() || fleet.isPlayerFleet() || !fleet.isInCurrentLocation()) return;
    var indicator = fleet.getSensorRangeIndicator();
    float fade = ((Fader) RANGE_FADE.get(indicator)).getBrightness();
    if (fade <= 0) return;
    var pos = fleet.getLocation();
    var player = engine.getPlayerFleet();
    float distance = Math.max(0, Misc.getDistance(pos, player.getLocation()) - player.getRadius());
    float reach = fleet.getMaxSensorRangeToDetect(player) + fleet.getRadius();
    boolean outside = distance <= reach - 400 || distance >= reach + 400;
    var manager = engine.getTooltipManager();
    if (outside && (manager == null || HOVERED.get(manager) != fleet)) return;
    float direction = Misc.getAngleInDegreesStrict(pos, player.getLocation());
    float half = Math.min(150, (float) Math.toDegrees(500 / reach)) * .5f;
    float phase = (float) RANGE_PHASE.get(indicator);
    var color = fleet.getIndicatorColor();
    for (int i = 0; i < 3; i++) {
      float t = (phase + i * 50) % 150, radius = reach - 75 + t;
      float proximity = outside ? 1 : Math.min(1, (1 - Math.abs(distance - radius) / 400) * 2);
      float intensity = Math.min(t, 150 - t) / 75 * proximity;
      float alpha = engine.getViewport().getAlphaMult() * intensity * fade * .5f * fade;
      if (color.getAlpha() * alpha >= 1)
        arc(out, after, markers, pos, radius, 2.5f, direction - half, direction + half, color, null, 0, alpha, false);
    }
  }

  // renderers.E.o00000 rounds chord counts up to whole sectors. Only the visible strokes
  // cross the wire, without a target, a sensor radius, or the center of the swept arc.
  private static void arc(List<Detail> out, int after, int markers, Vector2f pos, float radius, float width,
      float start, float end, Color color, Color other, int sectors, float alpha, boolean additive) {
    boolean full = end - start >= 360;
    float angle = (float) Math.toRadians(start);
    float span = Utils.Ò00000((float) Math.toRadians(end) - angle);
    int parts = sectors == 0 ? 4 : sectors;
    int count = (int) Math.ceil(span * radius / (full ? 6 : 10));
    count = (count + parts - 1) / parts * parts;
    if (count <= 0) return;
    float step = span / count, r = radius - width / 2;
    if (other != null) alpha = (int) (255 * alpha) / 255f;
    int primary = additive && other == null ? (int) (255 * alpha) << 24 | color.getRGB() & 0xffffff : tint(color, alpha);
    int secondary = other == null ? primary : tint(other, alpha);
    var lines = new ArrayList<Segment>(count);
    float x = pos.x + (float) Math.cos(angle) * r, y = pos.y + (float) Math.sin(angle) * r;
    int previous = 0;
    for (int i = 1; i <= count; i++) {
      float next = angle + step * i;
      float nx = pos.x + (float) Math.cos(next) * r, ny = pos.y + (float) Math.sin(next) * r;
      int argb = ((i - 1) / (count / parts)) % 2 == 0 ? primary : secondary;
      int opacity = argb >>> 24;
      if (!full) {
        float taper = 1 - 2 * Math.min(i, count - i) / (float) count;
        int a = color.getAlpha();
        opacity = (int) ((a + (int) (-a * taper)) * alpha);
        argb = previous << 24 | argb & 0xffffff;
        previous = opacity;
      }
      if (((argb >>> 24) | opacity) != 0 && (x != nx || y != ny)) lines.add(new Segment(x, y, nx, ny, argb, opacity));
      x = nx;
      y = ny;
    }
    if (!lines.isEmpty()) out.add(new Stroke(after, markers, width, additive, lines));
  }
}
