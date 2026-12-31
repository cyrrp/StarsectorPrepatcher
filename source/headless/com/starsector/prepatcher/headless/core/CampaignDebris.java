package com.starsector.prepatcher.headless.core;

import static com.starsector.prepatcher.headless.core.CampaignContacts.field;
import static com.starsector.prepatcher.headless.core.CampaignContacts.tint;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisPiece;
import com.fs.starfarer.api.util.FaderUtil;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.CampaignTerrain;
import com.fs.starfarer.combat.CombatViewport;
import com.starsector.prepatcher.headless.CampaignScene.Brackets;
import com.starsector.prepatcher.headless.CampaignScene.Detail;
import com.starsector.prepatcher.headless.CampaignScene.Shadow;
import com.starsector.prepatcher.headless.CombatView.OverlaySprite;
import com.starsector.prepatcher.headless.CombatView.Surface;
import java.awt.Color;
import java.lang.invoke.VarHandle;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Sample the pieces already initialized by DebrisFieldTerrainPlugin.advance. */
final class CampaignDebris {
  private static final VarHandle PIECES = field(DebrisFieldTerrainPlugin.class, "pieces"),
      SPRITE = field(DebrisPiece.class, "sprite"), MASK = field(DebrisPiece.class, "shadowMask"),
      LOC = field(DebrisPiece.class, "loc"), FACING = field(DebrisPiece.class, "facing"),
      FADE = field(DebrisPiece.class, "fader"), MARK = field(DebrisPiece.class, "indFader"),
      GLOW = field(DebrisPiece.class, "glow"), BOUNCE = field(DebrisPiece.class, "glowBounce");

  private static OverlaySprite sprite(SpriteAPI s, float x, float y, float angle, int argb, boolean additive) {
    var surface = new Surface(s.getTextureId(), s.getWidth(), s.getHeight(), s.getWidth() / 2, s.getHeight() / 2,
        s.getTexX(), s.getTexY(), s.getTexWidth(), s.getTexHeight());
    return new OverlaySprite(argb, additive, x, y, angle, surface);
  }

  static void sample(List<OverlaySprite> out, List<Detail> details, CampaignTerrain terrain,
      DebrisFieldTerrainPlugin plugin, CombatViewport camera, float alpha) {
    var pos = terrain.getLocation();
    if (alpha <= 0 || !camera.isNearViewport(pos, plugin.getRenderRange())
        || !(PIECES.get(plugin) instanceof List<?> pieces)) return;
    var light = terrain.getLightSource();
    var color = light != null && terrain.getLightColor() != null ? terrain.getLightColor() : Color.WHITE;
    boolean shadows = light != null && !light.hasTag("ambient_ls");
    float direction = shadows ? Misc.getAngleInDegreesStrict(pos, light.getLocation()) : 0;
    for (var item : pieces) {
      var piece = (DebrisPiece) item;
      float level = alpha * ((FaderUtil) FADE.get(piece)).getBrightness();
      int argb = tint(color, level);
      if ((argb >>> 24) == 0) continue;
      var p = (Vector2f) LOC.get(piece);
      float x = pos.x + p.x, y = pos.y + p.y, angle = (float) FACING.get(piece) - 90;
      out.add(sprite((SpriteAPI) SPRITE.get(piece), x, y, angle, argb, false));
      if (shadows) {
        var mask = (SpriteAPI) MASK.get(piece);
        details.add(new Shadow(out.size(), sprite(mask, x, y, direction, tint(mask.getColor(), alpha), false)));
      }
      float glow = piece.getGlowFader().getBrightness();
      if (glow > 0) {
        var s = (SpriteAPI) GLOW.get(piece);
        level *= .5f + .5f * ((FaderUtil) BOUNCE.get(piece)).getBrightness();
        int rgb = tint(s.getColor(), level * glow);
        if ((rgb >>> 24) != 0) out.add(sprite(s, x, y, angle, rgb, true));
      }
    }
    // RC10 puts every bracket above every fragment of this field.
    var neutral = Global.getSector().getFaction("neutral").getBaseUIColor();
    for (var piece : pieces) {
      var mark = (FaderUtil) MARK.get(piece);
      if (mark.isFadedOut()) continue;
      float level = alpha * ((FaderUtil) FADE.get(piece)).getBrightness();
      if (level <= 0) continue;
      float f = mark.getBrightness(), glow = 0;
      if (f < .1f) level *= f / .1f;
      else if (mark.isFadingIn() && f < .4f) {
        float t = (f - .1f) / .3f;
        if (Math.sin(t * (float) Math.PI * 6 - (float) Math.PI) >= 0) glow = .25f;
      }
      var p = (Vector2f) LOC.get(piece);
      float size = ((SpriteAPI) SPRITE.get(piece)).getWidth() + 5;
      details.add(new Brackets(out.size(), pos.x + p.x, pos.y + p.y, size, tint(neutral, level), tint(neutral, glow)));
    }
  }
}
