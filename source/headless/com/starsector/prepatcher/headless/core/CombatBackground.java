package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Texture;
import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.graphics.particle.SmoothParticle;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.CombatView.Background;
import com.starsector.prepatcher.headless.CombatView.Cloud;
import com.starsector.prepatcher.headless.CombatView.Nebula;
import com.starsector.prepatcher.headless.CombatView.Star;
import java.awt.Color;
import java.lang.reflect.Field;
import java.util.ArrayList;
import org.lwjgl.util.vector.Vector2f;

/** One read on the mission owner. Never advance the starfield or consume simulation draws. */
public final class CombatBackground {
  private CombatBackground() {}

  private static Field access(Class<?> type, String name) throws ReflectiveOperationException {
    var f = type.getDeclaredField(name);
    f.setAccessible(true);
    return f;
  }

  private static Object field(Object owner, String name) throws ReflectiveOperationException {
    return access(owner.getClass(), name).get(owner);
  }

  /** The cloud system already chose each image during mission initialization. Never reroll it here. */
  public static Nebula nebula() throws ReflectiveOperationException {
    var grid = CombatEngine.getInstance().getCloudSystem();
    var tile = access(com.fs.starfarer.combat.entities.terrain.Cloud.class, "ô00000");
    var u = access(tile.getType(), "o00000");
    var v = access(tile.getType(), "new");
    int rows = grid.getTilesHigh();
    var clouds = new ArrayList<Cloud>();
    for (int x = 0; x < grid.getTilesWide(); ++x) {
      for (int y = 0; y < rows; ++y) {
        var cloud = grid.getCloud(x, y);
        if (cloud == null) continue;
        var cell = tile.get(cloud);
        clouds.add(new Cloud(x * rows + y, u.getInt(cell), v.getInt(cell), cloud.getThickness()));
      }
    }
    if (clouds.isEmpty()) return null;
    var texture = (Texture) field(grid, "do");
    return new Nebula(texture.getTextureID(), grid.getLeftOf(), grid.getBelow(), rows,
        grid.getTileSizeInPixels(), clouds);
  }

  static void appendStars(ArrayList<Star> stars, DynamicParticleGroup[] groups, Texture[] textures,
      float parallax, Color shift) {
    for (int i = 0; i < groups.length; i++) {
      for (var particle : groups[i].getParticles()) {
        var p = (SmoothParticle) particle;
        var color = shift == null ? p.getColor() : shift;
        int argb = (color.getRGB() & 0xffffff) | (int) (color.getAlpha() * p.getBrightness()) << 24;
        stars.add(new Star(textures[i].getTextureID(), argb, p.getX(), p.getY(), p.getSize(), parallax));
      }
    }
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
        appendStars(stars, groups, textures, parallax, null);
        parallax *= .5f;
      }
    }
    var screen = Global.getSettings();
    return new Background(sprite.getTexture().getTextureID(), (tint == null ? Color.WHITE : tint).getRGB(),
        screen.getScreenWidth(), screen.getScreenHeight(), sprite.getWidth(), sprite.getHeight(),
        origin.x - sprite.getOffsetX(), origin.y - sprite.getOffsetY(), stars);
  }
}
