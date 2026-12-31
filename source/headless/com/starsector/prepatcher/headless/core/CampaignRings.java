package com.starsector.prepatcher.headless.core;

import static com.starsector.prepatcher.headless.core.CampaignContacts.field;
import static com.starsector.prepatcher.headless.core.CampaignContacts.tint;

import com.fs.graphics.Texture;
import com.fs.graphics.util.B;
import com.fs.starfarer.campaign.RingBand;
import com.fs.starfarer.combat.CombatViewport;
import com.starsector.prepatcher.headless.CampaignScene.Band;
import com.starsector.prepatcher.headless.CampaignScene.Detail;
import com.starsector.prepatcher.headless.CampaignScene.Ring;
import java.lang.invoke.VarHandle;
import java.util.List;

final class CampaignRings {
  private static final VarHandle TEX = field(RingBand.class, "texture"), ANGLE = field(RingBand.class, "angle");

  // Both RingBand and DynamicRingBand wrap V a whole number of times around a closed strip.
  static Band band(Texture tex, int index, float pixels, float step, int count, int argb, boolean additive,
      float radius, float width, float angle, float[] offsets) {
    float dv = step * tex.getHeight() / tex.getImageHeight() * pixels / width;
    float u0 = index * tex.getWidth() * pixels / tex.getImageWidth();
    float u1 = (index + 1) * tex.getWidth() * pixels / tex.getImageWidth() - .001f;
    return new Band(tex.getTextureID(), argb, additive, radius, width, angle, u0, u1,
        Math.max(1f, Math.round(dv * count)) / count, count, offsets);
  }

  static void ring(List<Detail> details, int after, RingBand ring, CombatViewport camera) {
    float mid = ring.getMiddleRadius(), width = ring.getBandWidthInEngine();
    if (ring.isSpiral() || !ring.isVisible(mid + width)) return;
    var center = ring.getLocation();
    var view = camera.getCenter();
    int count = Math.round((float) (Math.PI * 2 * mid) / 50);
    float inner = mid - width / 2;
    // The camera can fit entirely inside the polygonal hole of a large belt.
    double dx = Math.abs(view.x - center.x) + camera.getVisibleWidth() / 2;
    double dy = Math.abs(view.y - center.y) + camera.getVisibleHeight() / 2;
    if (Math.hypot(dx, dy) < inner * Math.cos(Math.PI / count)) return;
    var light = ring.getLightColor();
    var color = light == null ? ring.getColor() : B.o00000(light, B.Object(light, 255), .33f);
    var strip = band((Texture) TEX.get(ring), ring.getBandIndex(), ring.getBandWidthInTexture(), 50, count,
        tint(color, camera.getAlphaMult()), false, inner, width, (float) ANGLE.get(ring), new float[0]);
    details.add(new Ring(after, center.x, center.y, strip));
  }
}
