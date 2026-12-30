package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Texture;
import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.graphics.particle.SmoothParticle;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.CombatView.Background;
import com.starsector.prepatcher.headless.CombatView.Star;
import java.awt.Color;
import java.util.ArrayList;
import org.lwjgl.util.vector.Vector2f;

/** One read on the mission owner. Never advance the starfield or consume simulation draws. */
public final class CombatBackground {
  private CombatBackground() {}

  private static Object field(Object owner, String name) throws ReflectiveOperationException {
    var f = owner.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(owner);
  }

  public static Background snapshot() throws ReflectiveOperationException {
    var engine = CombatEngine.getInstance();
    var sprite = CombatEngine.getBackground();
    if (sprite == null || sprite.getTexture() == null) return null;
    var origin = (Vector2f) field(engine, "õÒ0000");
    var tint = engine.getBackgroundColor();
    var stars = new ArrayList<Star>();
    if (engine.isRenderStarfield()) {
      // CombatEngine.renderBG translates the three groups by 0, 1/2 and 3/4 of llBG.
      float parallax = 1;
      for (String name : new String[]{"OÕ0000", "super_class", "ÖÖ0000"}) {
        var layer = field(engine, name);
        var groups = (DynamicParticleGroup[]) field(layer, "super");
        var textures = (Texture[]) field(layer, "Ò00000");
        for (int i = 0; i < groups.length; i++) {
          for (var particle : groups[i].getParticles()) {
            var p = (SmoothParticle) particle;
            var color = p.getColor();
            int argb = (color.getRGB() & 0xffffff) | (int) (color.getAlpha() * p.getBrightness()) << 24;
            stars.add(new Star(textures[i].getTextureID(), argb, p.getX(), p.getY(), p.getSize(), parallax));
          }
        }
        parallax *= .5f;
      }
    }
    var screen = Global.getSettings();
    return new Background(sprite.getTexture().getTextureID(), (tint == null ? Color.WHITE : tint).getRGB(),
        screen.getScreenWidth(), screen.getScreenHeight(), sprite.getWidth(), sprite.getHeight(),
        origin.x - sprite.getOffsetX(), origin.y - sprite.getOffsetY(), stars);
  }
}
