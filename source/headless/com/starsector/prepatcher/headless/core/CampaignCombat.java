package com.starsector.prepatcher.headless.core;

import static com.fs.starfarer.api.combat.CollisionClass.*;

import com.fs.graphics.Sprite;
import com.fs.graphics.anim.AnimationManager;
import com.fs.graphics.util.B;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.combat.ai.N;
import com.fs.starfarer.combat.entities.BattleObjective;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.renderers.A;
import com.fs.starfarer.title.TitleScreenState;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** The live campaign encounter's own war room, dialogs and HUD. The host still steps CombatSession. */
public final class CampaignCombat {
  private static final int ESCAPE = 1;
  private final Sprite cursor = pointer("blue"), allyCursor = pointer("red");
  // The most recent frame drawn by advance() survives idle pause polls.
  private final PanelCommands overlay = new PanelCommands();
  private final FleetMission mission;
  private final CombatEngine engine;
  private final CombatState ui;
  private final Field hideHud, next;
  private final CombatEffects effects = new CombatEffects();
  private final Method escape, messageStep, messageDraw, pivot, arcStep, waypointStep, waypointDraw, clear;
  private final A arcs;
  private final Object waypoints;
  private final boolean standalone;
  private boolean quit, finished;
  private Object videoSource;
  private int videoSequence;

  public CampaignCombat(FleetMission mission) throws ReflectiveOperationException {
    this.mission = mission;
    engine = CombatEngine.getInstance();
    com.fs.starfarer.String.F.ÔO0000();
    standalone = TitleScreenState.STATE_ID.equals(engine.getStateToReturnTo());
    ui = (CombatState) engine.getCombatUI();
    hideHud = field("hideHud");
    next = field("nextState");
    escape = CombatState.class.getDeclaredMethod("showBackToMSelDialog");
    escape.setAccessible(true);
    var messages = ui.getMessageWidget().getClass();
    messageStep = messages.getMethod("class_super", float.class);
    messageDraw = messages.getMethod("class", float.class, float.class, float.class);
    pivot = com.fs.starfarer.renderers.oOOO.H.class.getMethod("null");
    clear = engine.getWhiteout().getClass().getMethod("new");
    arcs = (A) field("arcRenderer").get(ui);
    arcStep = A.class.getMethod("super", float.class);
    waypoints = field("waypointRenderer").get(ui);
    waypointStep = waypoints.getClass().getMethod("o00000", float.class);
    waypointDraw = waypoints.getClass().getMethod("Ò00000", float.class);
    ui.getWidgetPanel().add(ui.getWarroom()).inBL(0, 0);
    if (opening()) {
      ui.showWarroom();
      ui.showDeployDialog();
    }
  }

  static Sprite pointer(String color) {
    var suffix = Global.getSettings().getScreenScaleMult() >= 2 ? "_2x.png" : ".png";
    var sprite = new Sprite("graphics/cursors/cursor_" + color + suffix);
    sprite.setNormalBlend();
    return sprite;
  }

  private static Field field(String name) throws ReflectiveOperationException {
    var field = CombatState.class.getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  /** Retain the active deployment, selection and map while moving the existing RC10 widgets. */
  public void resize(int width, int height) throws ReflectiveOperationException {
    GameResources.resize(ui, width, height);
    if (tutorial() != null) tutorial().setSize(width, height);
  }

  public record Video(int source, float x, float y, boolean active) {}

  /** Sample the war room's validated source, including wing leaders and objectives. */
  public Video video() {
    var source = map() ? ui.getWarroom().getVideoFeedSource() : null;
    if (source != videoSource) {
      videoSource = source;
      videoSequence++;
    }
    // With a lock, stopVideoFeed hides only the panel. CombatState keeps the
    // source behind the chart until hideWarroom or clearing an invalid target.
    if (source == null && videoSequence != 0 && map() && engine.getPlayerShip().getShipTarget() != null)
      source = ui.getEntityToFollow();
    if (source == null) return null;
    var at = source.getLocation();
    return new Video(videoSequence, at.x, at.y, videoSource != null);
  }

  public boolean opening() { return mission.awaitingDeployment(); }
  public boolean map() { return ui.isShowingCommandUI(); }
  public boolean dialog() { return ui.isShowingDialog(); }
  public boolean paused() { return engine.isPaused(); }
  public com.fs.starfarer.tutorial.G tutorial() { return ui.getTutorialOverlay(); }
  public boolean finished() { return finished; }
  public boolean standalone() { return standalone; }
  public boolean quitToTitle() { return quit; }

  public void advance(List<InputEventAPI> events, float dt) throws ReflectiveOperationException {
    CampaignInput.beginFrame();
    Global.getFocusManager().processInput(events);
    if (tutorial() != null) tutorial().processInput(events);
    var player = engine.getPlayerShip();
    var group = arcs.Ö00000();
    if (group == null) group = arcs.Ò00000();
    if (player != null && group != null && player.getSelectedGroup() != null && group != player.getSelectedGroup())
      arcs.Ò00000(player.getSelectedGroup());
    arcStep.invoke(arcs, dt);
    waypointStep.invoke(waypoints, dt);
    var panel = ui.getWidgetPanel();
    panel.processInput(events);
    panel.advance(dt);
    ui.getTargetReticleRenderer().o00000(dt);
    // The arc renderer uses this clock even when the map or Space stops physics.
    AnimationManager.getInstance("CENonPauseanim").advanceAll(dt);
    messageStep.invoke(ui.getMessageWidget(), dt);
    var center = engine.getViewport().getCenter();
    var listener = ui.getEntityToFollow();
    if (listener == null) listener = player;
    var velocity = listener == null ? new Vector2f() : listener.getVelocity();
    com.fs.starfarer.String.oO0O.o00000(dt, center.x, center.y, velocity.x, velocity.y, 1800);
    if (tutorial() != null) tutorial().advance(dt);
    if (opening() && !ui.isShowingDeploymentDialog()) {
      mission.closeDeployment();
      // RC10 updates fog even while paused. The first map must already show all deployed ships.
      engine.getPlayerPOVFog().updateVisibility();
    }
    // A confirmed exit or claimed victory has already run RC10's dialog callback.
    Object destination = next.get(ui);
    quit = !standalone && TitleScreenState.STATE_ID.equals(destination);
    finished = destination != null;
    if (!finished && !dialog() && engine.isCombatOver() && (boolean) clear.invoke(engine.getWhiteout())) {
      if (standalone) CampaignBattle.endCombat(ui);
      else finished = true;
    }
    // RC10 dispatches the remaining hotkeys together. An earlier key in this
    // batch can put a dialog over the war room, or open the map beneath it.
    boolean hotkeys = !finished && !dialog();
    for (var event : events) {
      if (hotkeys && !event.isConsumed() && event.isKeyDownEvent()) controls(event);
      if (event.isConsumed()) continue;
      if (dialog() || finished) event.consume();
      else if (map() && !event.isControlDownEvent("C2_TOGGLE_AUTOPILOT")
          && !(ui.getWarroom().isShowingVideoFeed() && event.isControlDownEvent("SHIP_TARGET_SHIP")))
        event.consume();
    }
  }

  public void fly(CombatSession session, List<InputEventAPI> events) throws ReflectiveOperationException {
    session.flight(events, overlay);
  }

  private void controls(InputEventAPI event) throws ReflectiveOperationException {
    if (event.isControlDownEvent("GENERAL_TOGGLE_UI")) hideHud.setBoolean(ui, !ui.isHideHud());
    else if (!dialog() && event.isControlDownEvent("C2_SHOW_REINFORCEMENTS")) {
      var manager = engine.getPlayerTaskManager();
      if (manager == null || !manager.isInFullRetreat()) ui.showDeployDialog();
    } else if (event.isControlDownEvent("SHIP_SHOW_WARROOM") && !ui.getWarroom().isShowingVideoFeed()) {
      if (map()) ui.hideWarroom();
      else ui.showWarroom();
    } else if (dialog()) return;
    else if (event.isControlDownEvent("SHIP_TOGGLE_WEAPON_ARCS")) arcs.Õ00000();
    else if (event.isControlDownEvent("GENERAL_PAUSE")) {
      var buttons = ui.getWarroom().getPausePlayWidget();
      if (paused()) buttons.getPlayButton().flash();
      else {
        String key = Global.getSettings().getControlStringForEnumName("GENERAL_PAUSE");
        ui.getMessageWidget().o00000("Paused. Press " + key + " again to unpause.");
        buttons.getPauseButton().flash();
      }
      engine.setPaused(!paused());
    } else if (event.getEventValue() == ESCAPE) {
      if (map()) ui.hideWarroom();
      else escape.invoke(ui);
    } else return;
    event.consume();
  }

  public ByteBuffer draw(PanelCommands commands) throws ReflectiveOperationException {
    return commands.capture(() -> {
      commands.prepend(overlay);
      render();
    });
  }

  private void render() throws ReflectiveOperationException {
    var room = ui.getWarroom();
    boolean chart = map() || room.isFadingOut();
    effects.draw(engine);
    boolean overAlly = indicators(room.isShowingVideoFeed());
    if (engine.getCombatMap() != null) engine.getCombatMap().o00000(engine.getViewport());
    if (dialog() || map()) engine.renderAboveWidgetsInUICoords();
    if (chart) room.renderBelowCombatWidgets();
    if (!ui.isHideHud() || dialog()) {
      messageDraw.invoke(ui.getMessageWidget(), 20f, Global.getSettings().getScreenHeight() - 20f, 1f);
      if (chart) room.renderAboveCombatWidgets();
      if (!map()) room.getObjectiveWidget().renderJustFP(1f);
      var reticle = ui.getTargetReticleRenderer();
      var lock = reticle.o00000();
      var at = lock == null ? null : (Vector2f) pivot.invoke(lock);
      ui.getShipInfo().setBrightness(at == null ? 1f : Math.clamp((at.length() - 200) / 400, .25f, 1f));
      ui.getWidgetPanel().render(1f);
      if (!dialog() && (!map() || room.isShowingVideoFeed())) {
        var icon = lock == null ? null : ui.getRibbon().getIconFor(lock.õ00000());
        reticle.o00000(engine.getViewport().getViewMult(), 1f, icon == null ? null : icon.o00000());
      }
      if (tutorial() != null) tutorial().render(1f);
    }
    if (!dialog() && !map()) engine.renderAboveWidgetsInUICoords();
    var pointer = overAlly ? allyCursor : cursor;
    if (PilotControls.drawPointer()) pointer.render(PilotControls.x(), PilotControls.y() - pointer.getHeight());
  }

  private boolean indicators(boolean feed) throws ReflectiveOperationException {
    boolean overAlly = false;
    var view = engine.getViewport();
    var player = engine.getPlayerShip();
    var fog = engine.getPlayerPOVFog();
    var target = player == null ? null : player.getShipTarget();
    var reticle = ui.getTargetReticleRenderer();
    if (!ui.isHideHud() && !map() && target != null && engine.isInPlay(target) && fog.isVisible(target))
      reticle.o00000(target, 1f);
    if ((!map() || feed) && !dialog()) {
      var point = new Vector2f(view.convertScreenXToWorldX(PilotControls.x()),
          view.convertScreenYToWorldY(PilotControls.y()));
      if (N.o00000(player, true, point, NONE, SHIP, FIGHTER) instanceof Ship hit && hit.isTargetable()) {
        float distance = Misc.getDistance(point, hit.getLocation()), radius = hit.getCollisionRadius();
        float screen = distance / view.getViewMult();
        if (distance <= radius + 120 && screen < radius + 50) {
          if (!ui.isHideHud() && (hit != target || map()) && fog.isVisible(hit)) reticle.o00000(hit, .75f);
          overAlly = hit.getOwner() == engine.getPlayerId() && screen < radius;
        }
      }
    }
    boolean hud = !ui.isHideHud() && (!map() || feed);
    boolean aiming = !feed && player != null && !player.isHulk();
    if (!hud && !aiming) return overAlly;
    CombatEffects.project(view);
    if (hud) {
      for (var entry : engine.getShips()) {
        var ship = (Ship) entry;
        ship.render(CombatEngineLayers.FF_INDICATORS_LAYER, view);
        if (ship.isFighter() || ship == target || ship.isStation() || ship.isStationModule()) continue;
        if (ship == player || ship.getOwner() == engine.getPlayerId()
            && view.isNearViewport(ship.getLocation(), -ship.getCollisionRadius() * 1.25f))
          reticle.o00000(ship, .75f);
      }
      for (var objective : engine.getObjectives())
        ((BattleObjective) objective).render(CombatEngineLayers.FF_INDICATORS_LAYER, view);
      for (var objective : engine.getObjectives())
        ((BattleObjective) objective).render(CombatEngineLayers.JUST_BELOW_WIDGETS, view);
    }
    if (aiming) {
      arcs.String();
      waypointDraw.invoke(waypoints, view.getAlphaMult());
    }
    B.Õ00000();
    return overAlly;
  }
}
