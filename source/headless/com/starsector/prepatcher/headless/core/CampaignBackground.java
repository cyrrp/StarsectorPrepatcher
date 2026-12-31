package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Texture;
import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.BackgroundAndStars;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.WarpingSpriteRenderer;
import com.starsector.prepatcher.headless.CombatView.Background;
import com.starsector.prepatcher.headless.CampaignScene.Warp;
import com.starsector.prepatcher.headless.CombatView.Star;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** RC10 campaign background on the sector owner. Only recorded camera advances can draw random numbers. */
public final class CampaignBackground {
  private CampaignBackground() {}

  public record Scene(Background sky, List<Warp> warp) {
    public Scene { warp = List.copyOf(warp); }
  }

  private static VarHandle field(Class<?> owner, String name) {
    try {
      return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflectVarHandle(owner.getDeclaredField(name));
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final VarHandle OFFSET = field(BackgroundAndStars.class, "bgOffset"),
      WARP = field(BackgroundAndStars.class, "warpngRenderer"),
      VERTICES = field(WarpingSpriteRenderer.class, "vertices"),
      SHIFTED = field(BackgroundAndStars.class, "wasShifted");
  private static final VarHandle[] LAYERS = {field(BackgroundAndStars.class, "starfield"),
      field(BackgroundAndStars.class, "starfield2"), field(BackgroundAndStars.class, "starfield3")};
  private static final VarHandle GROUPS = field(LAYERS[0].varType(), "super"),
      TEXTURES = field(LAYERS[0].varType(), "Ò00000");

  /** CampaignState.render updates the image first, then the strips, before setting the world viewport. */
  public static void advance(CampaignEngine engine, float centerX, float centerY) {
    if (engine.isSkipNextRender()) return;
    var settings = Global.getSettings();
    float width = settings.getScreenWidth(), height = settings.getScreenHeight();
    engine.getCurrentLocation().getBackground().getSprite().update();
    engine.updateStarfield(centerX - width * .5f, centerY - height * .5f, width, height);
  }

  private static List<Warp> warp(Object renderer) {
    if (renderer == null) return List.of();
    var grid = (WarpingSpriteRenderer.Vertex[][]) VERTICES.get(renderer);
    var result = new ArrayList<Warp>(14 * 14);
    for (int x = 1; x < grid.length - 1; x++) {
      for (int y = 1; y < grid[x].length - 1; y++) {
        var p = grid[x][y];
        float theta = (float) Math.toRadians(p.theta.getValue()), r = p.radius.getValue();
        result.add(new Warp((float) Math.cos(theta) * r, (float) Math.sin(theta) * r));
      }
    }
    return result;
  }

  /** Read the most recently advanced image, mesh and star groups without touching the renderer. */
  public static Scene snapshot(CampaignEngine engine) {
    var bg = engine.getCurrentLocation().getBackground();
    var sprite = bg.getSprite().getSprite();
    var settings = Global.getSettings();
    var renderer = WARP.get(bg);
    var offset = (Vector2f) OFFSET.get(bg);
    var shift = bg.getParticleColorShifter();
    var tint = shift.isShifted() || (boolean) SHIFTED.get(bg) ? shift.getCurr() : null;
    var stars = new ArrayList<Star>();
    if (tint == null || tint.getAlpha() > 0) {
      float parallax = 1;
      for (var layer : LAYERS) {
        var field = layer.get(bg);
        CombatBackground.appendStars(stars, (DynamicParticleGroup[]) GROUPS.get(field),
            (Texture[]) TEXTURES.get(field), parallax, tint);
        parallax *= .5f;
      }
    }
    float dx = renderer == null ? sprite.getOffsetX() : 0;
    float dy = renderer == null ? sprite.getOffsetY() : 0;
    return new Scene(new Background(sprite.getTexture().getTextureID(), bg.getColorShifter().getCurr().getRGB(),
        settings.getScreenWidth(), settings.getScreenHeight(), sprite.getWidth(), sprite.getHeight(),
        offset.x - dx, offset.y - dy, stars), warp(renderer));
  }
}
