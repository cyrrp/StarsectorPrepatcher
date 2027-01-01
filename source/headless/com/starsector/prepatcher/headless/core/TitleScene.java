package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatView;
import java.util.List;

/** Publishes the running RC10 title scene without taking over its simulation. */
public final class TitleScene {
  public record Snapshot(CombatView view, long fingerprint, List<CombatEvent> events, CombatView.Appearance appearance,
      CombatView.Background sky, float x, float y, float width, float height) {}

  private final CombatRegistry registry;
  private final BattleEvents events;
  private CombatSession session;

  TitleScene(CombatRegistry registry, BattleEvents events) {
    this.registry = registry;
    this.events = events;
  }

  /** Claim the engine created by TitleScreenState.prepare, before the first menu frame. */
  public void attach(TitleOwner title) throws ReflectiveOperationException {
    if (!(Global.getCombatEngine() instanceof CombatEngine engine) || engine.getCombatUI() != title.screen)
      throw new IllegalStateException("Prepared RC10 title engine required");
    session = new CombatSession(engine, registry, true, events);
    CombatRandom.deployed();
  }

  public TitleOwner.Choice step(TitleOwner title, List<InputEventAPI> input, float dt) throws ReflectiveOperationException {
    return session.titleStep(title, input, dt);
  }

  /** Draw the menu first. The same projection drives RC10's starfield and the viewport sent to the client. */
  public Snapshot snapshot() throws ReflectiveOperationException {
    var view = session.view();
    var camera = Global.getCombatEngine().getViewport();
    var center = camera.getCenter();
    return new Snapshot(view, CombatRandom.fingerprint(), session.events(), session.appearance(),
        CombatBackground.snapshot(), center.x, center.y, camera.getVisibleWidth(), camera.getVisibleHeight());
  }
}
