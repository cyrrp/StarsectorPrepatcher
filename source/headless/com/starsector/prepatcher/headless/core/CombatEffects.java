package com.starsector.prepatcher.headless.core;

import com.fs.graphics.LayeredRenderer;
import com.fs.graphics.util.B;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.CustomCombatEntity;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;

/** RC10's registered render plugins, in world space before the indicators and UI. */
final class CombatEffects {
  private final Field layers = LayeredRenderer.class.getDeclaredField("layers");

  CombatEffects() throws ReflectiveOperationException {
    layers.setAccessible(true);
  }

  // Keep the RC10 viewport for game queries and picking. The client presents a newer camera.
  static void project(CombatViewport view) {
    B.o00000(view.getLLX(), view.getLLX() + view.getVisibleWidth(), view.getLLY(),
        view.getLLY() + view.getVisibleHeight(), 1000f);
    if (DrawPass.current() instanceof PanelCommands panel)
      panel.reserve(1).put((byte) PanelOp.worldView.ordinal());
  }

  void draw(CombatEngine engine) throws IllegalAccessException {
    if (engine.isDestroyed()) return;
    var view = engine.getViewport();
    project(view);
    try {
      // Only the plugin entities. Their own render method performs RC10's viewport test.
      var registered = (Map<?, ?>) layers.get(engine.getRenderer());
      for (var layer : CombatEngineLayers.values()) {
        var list = (Set<?>) registered.get(layer);
        if (list == null) continue;
        for (var entry : list) {
          if (entry instanceof CustomCombatEntity entity) entity.render(layer, view);
        }
      }
      for (var plugin : engine.getPlugins()) plugin.renderInWorldCoords(view);
    } finally {
      B.Õ00000();
    }
  }
}
