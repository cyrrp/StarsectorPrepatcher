package com.starsector.prepatcher.headless.core;

import com.fs.graphics.util.B;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.title.TitleScreenState;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.lwjgl.util.vector.Vector2f;

/** The camera and screen-space passes of RC10 TitleScreenState.render. */
final class TitleProjection {
  private static Field access(String name) throws ReflectiveOperationException {
    var field = TitleScreenState.class.getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  private final Field angle = access("viewAngle"), radius = access("viewRadius");
  private final Field worldWidth = access("worldCoordsScreenWidthAtZoomOne");
  private final Field worldHeight = access("worldCoordsScreenHeightAtZoomOne");
  private final Field scanlines = access("scanlines"), show = access("showScanlines"), noise = access("noise");
  private final Method noiseRender = noise.getType().getMethod("super", float.class, float.class, float.class);
  private final Method dim = TitleScreenState.class.getDeclaredMethod("dimBackground", float.class, float.class, float.class);
  private final TitleScreenState title;
  private final com.fs.graphics.Sprite cursor = CampaignCombat.pointer("blue");
  final Vector2f center = new Vector2f();

  TitleProjection(TitleScreenState title) throws ReflectiveOperationException {
    this.title = title;
    dim.setAccessible(true);
  }

  void prepare() throws ReflectiveOperationException {
    var engine = CombatEngine.getInstance();
    var map = engine.getCombatMap();
    var view = engine.getViewport();
    float width = Global.getSettings().getScreenWidth(), height = Global.getSettings().getScreenHeight();
    float a = angle.getFloat(title), r = radius.getFloat(title);
    float sx = worldWidth.getFloat(title), sy = worldHeight.getFloat(title);
    center.set((float) Math.cos(a) * r, (float) Math.sin(a) * r);
    if (map != null) map.o00000(center, sx, sy);
    engine.updateStarfield(center.x - width * .5f, center.y - height * .5f, width, height);
    if (!view.isExternalControl()) engine.setViewport(center.x - sx * .5f, center.y - sy * .5f, sx, sy);
  }

  void render(float brightness) throws ReflectiveOperationException {
    var engine = CombatEngine.getInstance();
    var map = engine.getCombatMap();
    var view = engine.getViewport();
    float width = Global.getSettings().getScreenWidth(), height = Global.getSettings().getScreenHeight();
    // The title map's renderInWorldCoords is a world callback, never a second UI pass.
    B.o00000(width, height, 1000f);
    engine.renderAboveWidgetsInUICoords();
    B.Õ00000();
    B.o00000(width, height, 1000f);
    if (map != null) map.o00000(view);
    if (show.getBoolean(title)) {
      ((com.fs.starfarer.o0OO.F) scanlines.get(title)).o00000(0f, 0f, 1f);
      noiseRender.invoke(noise.get(title), 0f, 0f, 1f);
    }
    title.getScreenPanel().render(1f);
    title.getOverlayPanelForCodex().render(1f);
    if (brightness < 1f) dim.invoke(title, width, height, 1f - brightness);
    // The local owner has no LWJGL hardware cursor. Use RC10's standard software sprite.
    if (PilotControls.activeWindow()) cursor.render(PilotControls.x(), PilotControls.y() - cursor.getHeight());
    B.Õ00000();
  }
}
