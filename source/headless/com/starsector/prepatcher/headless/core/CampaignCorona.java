package com.starsector.prepatcher.headless.core;

import static com.starsector.prepatcher.headless.core.CampaignContacts.field;
import static com.starsector.prepatcher.headless.core.CampaignContacts.tint;

import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.impl.campaign.terrain.AuroraRenderer;
import com.fs.starfarer.api.impl.campaign.terrain.StarCoronaTerrainPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.combat.CombatViewport;
import com.starsector.prepatcher.headless.CampaignScene.Detail;
import com.starsector.prepatcher.headless.CampaignScene.Section;
import com.starsector.prepatcher.headless.CampaignScene.Strip;
import java.awt.Color;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;

/** AuroraRenderer's two oppositely rotating strips, sampled after the terrain plugin advances. */
final class CampaignCorona {
  private static final VarHandle RENDERER = field(StarCoronaTerrainPlugin.class, "renderer"),
      PHASE = field(AuroraRenderer.class, "phaseAngle"), COLOR = field(StarCoronaTerrainPlugin.class, "color");

  // getAuroraColorForAngle also populates a lazy cache. Leave the owner's fields untouched.
  private static Color base(StarCoronaTerrainPlugin corona) {
    var cached = (Color) COLOR.get(corona);
    if (cached != null) return cached;
    var source = corona.getParams().relatedEntity;
    return Misc.setAlpha(source instanceof PlanetAPI p ? p.getSpec().getCoronaColor() : Color.WHITE, 25);
  }

  static void sample(List<Detail> details, int after, StarCoronaTerrainPlugin corona, CombatViewport camera) {
    float alpha = camera.getAlphaMult();
    if (alpha <= 0 || !camera.isNearViewport(corona.getEntity().getLocation(), corona.getRenderRange())) return;
    var center = corona.getAuroraCenterLoc();
    var tex = corona.getAuroraTexture();
    var blocker = corona.getAuroraBlocker();
    var flare = corona.getFlareManager();
    var base = base(corona);
    float phase = (float) Math.toRadians((float) PHASE.get(RENDERER.get(corona)));
    float start = corona.getAuroraInnerRadius(), end = Math.max(start + 10, corona.getAuroraOuterRadius());
    float width = end - start, pixels = corona.getAuroraBandWidthInTexture();
    int count = Math.round((float) (Math.PI * (start + end)) / 50);
    float step = (float) Math.toRadians(360) / count;
    float dv = 50 * tex.getTextureHeight() / tex.getHeight() * pixels / width * corona.getAuroraTexPerSegmentMult();
    dv = Math.max(1f, Math.round(dv * count)) / count;
    float v = 0;
    for (int pass = 0; pass < 2; pass++) {
      float sign = pass == 0 ? 1 : -1;
      float u0 = (1 - pass) * tex.getTextureWidth() * pixels / tex.getWidth();
      float u1 = (2 - pass) * tex.getTextureWidth() * pixels / tex.getWidth() - .001f;
      float first = v;
      var sections = new ArrayList<Section>(count + 1);
      for (int i = 0; i <= count; i++, v += dv) {
        float theta = (i % count) * step;
        float angle = (float) Math.toDegrees(theta) + pass * 180;
        float wave = sign * phase + theta * (pass == 0 ? 10 : 5);
        float limit = Math.min(blocker.getMaxRange(), blocker.getCurrMaxAt(angle) * .75f);
        float pulse = (float) Math.sin(wave) * Math.min(limit * .5f, width * corona.getAuroraShortenMult(angle));
        float inner = Math.max(start * .9f, start - pulse * .1f * corona.getAuroraInnerOffsetMult(angle));
        float outer = start + width * corona.getAuroraThicknessMult(angle) - pulse + corona.getAuroraThicknessFlat(angle);
        if (outer > limit - pulse) outer = Math.max(start, limit - pulse);
        inner = Math.min(inner, outer);
        float x = (float) Math.cos(theta), y = (float) Math.sin(theta);
        float ox = x * outer + (float) (Math.cos(wave) * 50 * .33f);
        float oy = y * outer + (float) (Math.sin(wave) * 50 * .33f);
        var color = flare.getColorForAngle(base, angle);
        float fade = corona.getAuroraAlphaMultForAngle(angle) * blocker.getAlphaAt(angle);
        sections.add(new Section(center.x + sign * x * inner, center.y + sign * y * inner,
            center.x + sign * ox, center.y + sign * oy, tint(color, alpha * fade)));
      }
      details.add(new Strip(after, tex.getTextureId(), u0, u1, first, dv, sections));
    }
  }
}
