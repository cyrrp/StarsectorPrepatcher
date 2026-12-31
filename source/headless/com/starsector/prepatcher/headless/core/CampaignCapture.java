package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.starsector.prepatcher.headless.CampaignScene;
import com.starsector.prepatcher.headless.CombatView.PlanetScene;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Both a live session and a replay perform RC10's viewport work before the panel pass. */
public final class CampaignCapture {
  private final CampaignContacts contacts = new CampaignContacts();
  private final Method center;
  private final float width, height;
  private boolean skip;

  public CampaignCapture(CampaignState state) throws ReflectiveOperationException {
    center = CampaignState.class.getDeclaredMethod("getViewCenter");
    center.setAccessible(true);
    width = dimension(state, "worldCoordsScreenWidthAtZoomOne");
    height = dimension(state, "worldCoordsScreenHeightAtZoomOne");
  }

  private static float dimension(CampaignState state, String name) throws ReflectiveOperationException {
    var field = CampaignState.class.getDeclaredField(name);
    field.setAccessible(true);
    return field.getFloat(state);
  }

  public record Camera(float x, float y, float zoom) {}

  public Camera camera(CampaignState state) throws ReflectiveOperationException {
    var point = (Vector2f) center.invoke(state);
    return new Camera(point.x, point.y, state.getZoomFactor());
  }

  public void advance(CampaignEngine engine, Camera camera) {
    skip = engine.isSkipNextRender();
    CampaignBackground.advance(engine, camera.x, camera.y);
    if (!engine.getViewport().isExternalControl()) {
      float w = width * camera.zoom, h = height * camera.zoom;
      engine.setViewport(camera.x - w / 2, camera.y - h / 2, w, h);
    }
    // Market info can suppress one world pass. CampaignEngine.render consumes this request.
    if (skip) engine.setSkipNextRender(false);
  }

  public CampaignScene snapshot(CampaignEngine engine, int frame) {
    var viewport = engine.getViewport();
    var position = viewport.getCenter();
    if (skip) return new CampaignScene(frame, position.x, position.y, viewport.getVisibleHeight(),
        null, List.of(), PlanetScene.EMPTY, List.of(), List.of());
    var sky = CampaignBackground.snapshot(engine);
    var bodies = PlanetCapture.snapshot(engine);
    var scene = contacts.snapshot(engine);
    var objects = new ArrayList<>(scene.entities());
    objects.addAll(scene.fleets());
    return new CampaignScene(frame, position.x, position.y, viewport.getVisibleHeight(), sky.sky(), sky.warp(),
        bodies, objects, scene.indicators());
  }
}
