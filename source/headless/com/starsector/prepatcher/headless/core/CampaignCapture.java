package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.starsector.prepatcher.headless.CampaignScene;
import com.starsector.prepatcher.headless.CombatView.PlanetScene;
import java.lang.reflect.Method;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Both a live session and a replay perform RC10's viewport work before the panel pass. */
public final class CampaignCapture {
  private final CampaignContacts contacts = new CampaignContacts();
  private final Method center, reinitRenderer;
  private CampaignContacts.Scene scene;

  public CampaignCapture(CampaignState state) throws ReflectiveOperationException {
    center = CampaignState.class.getDeclaredMethod("getViewCenter");
    center.setAccessible(true);
    reinitRenderer = BaseLocation.class.getDeclaredMethod("reinitRenderer");
    reinitRenderer.setAccessible(true);
  }

  public record Camera(float x, float y, float zoom) {}

  public Camera camera(CampaignState state) throws ReflectiveOperationException {
    var point = (Vector2f) center.invoke(state);
    return new Camera(point.x, point.y, state.getZoomFactor());
  }

  public void advance(CampaignEngine engine, Camera camera) {
    boolean skip = engine.isSkipNextRender();
    CampaignBackground.advance(engine, camera.x, camera.y);
    if (!engine.getViewport().isExternalControl()) {
      var settings = Global.getSettings();
      float w = settings.getScreenWidth() * camera.zoom, h = settings.getScreenHeight() * camera.zoom;
      engine.setViewport(camera.x - w / 2, camera.y - h / 2, w, h);
    }
    // Market info can suppress one world pass. CampaignEngine.render consumes this request.
    if (skip) {
      scene = null;
      engine.setSkipNextRender(false);
      return;
    }
    // BaseLocation.render restores the transient layer table before the first world pass after loading.
    var location = engine.getCurrentLocation();
    if (location.getRenderer() == null) {
      try {
        reinitRenderer.invoke(location);
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException("Cannot restore RC10 campaign layers", e);
      }
    }
    CampaignJumps.advance(engine);
    scene = contacts.snapshot(engine);
  }

  public CampaignScene snapshot(CampaignEngine engine, int frame) {
    var viewport = engine.getViewport();
    var position = viewport.getCenter();
    if (scene == null) return new CampaignScene(frame, position.x, position.y, viewport.getVisibleHeight(),
        null, List.of(), PlanetScene.EMPTY, List.of(), List.of(), List.of());
    var sky = CampaignBackground.snapshot(engine);
    var bodies = PlanetCapture.snapshot(engine);
    return new CampaignScene(frame, position.x, position.y, viewport.getVisibleHeight(), sky.sky(), sky.warp(),
        bodies, scene.objects(), scene.jumps(), scene.details());
  }
}
