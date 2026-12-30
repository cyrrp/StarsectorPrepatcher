package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import java.util.Arrays;

/** Dispatch the previous frame's elapsed time before processing this tick's input. */
public final class DelayedDamage {
  private DelayedDamage() {}

  public interface Rule {
    void advanceDelayedDamage(float elapsed);
  }

  public interface LayerRule {
    void advanceDelayedDamage(float elapsed);
  }

  private record Layer(CombatEngineAPI engine, Object token, LayerRule rule) {
  }
  private static final Layer[] EMPTY = {};
  private static Layer[] layers = EMPTY;
  private static boolean worldHit;

  /** Splinter and Stake enter the world callback only after addData has populated the tracker. */
  public static void worldHit() {
    worldHit = true;
  }

  public static void attachLayer(CombatEngineAPI engine, Object token, LayerRule rule) {
    var next = Arrays.copyOf(layers, layers.length + 1);
    next[layers.length] = new Layer(engine, token, rule);
    layers = next;
  }

  public static void detachLayer(Object token) {
    layers = Arrays.stream(layers).filter(layer -> layer.token != token).toArray(Layer[]::new);
  }

  public static void reset() {
    layers = EMPTY;
    worldHit = false;
  }

  private static float elapsed(CombatEngineAPI engine) {
    return engine.isPaused() ? 0f : engine.getElapsedInLastFrame();
  }

  public static void beforeStep(CombatEngineAPI engine) {
    // BELOW_INDICATORS_LAYER precedes the snapshot for renderInWorldCoords.
    for (var layer : layers) {
      if (layer.engine == engine) layer.rule.advanceDelayedDamage(elapsed(engine));
    }
    // getPlugins() copies every entry. A layer can trigger the first hit in this same step.
    if (!worldHit) return;
    for (var plugin : engine.getPlugins()) if (plugin instanceof Rule rule) rule.advanceDelayedDamage(elapsed(engine));
  }
}
