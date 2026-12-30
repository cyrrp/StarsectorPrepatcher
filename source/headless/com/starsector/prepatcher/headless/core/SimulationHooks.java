package com.starsector.prepatcher.headless.core;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.util.List;

/** Campaign and combat bindings for one RC10 process. Each active scope has its own RNG transformer. */
public record SimulationHooks(CampaignRandomCalls sector, Rc10RandomCalls battle) {
  /**
   * Install on the first agent's Instrumentation after both premains. Ordinary transformations (debris,
   * standalone combat) still precede Prepatcher's ordinary group. Campaign, its encounter and polling
   * join the retransform-capable group in that order. A diagnostic device can handle its own input.
   */
  public void register(Instrumentation inst, boolean captureDebris, InputQueries input) {
    if (battle != null || captureDebris) DebrisEvents.register(inst, captureDebris);
    var owner = sector == null ? null : sector.register(inst);
    if (battle != null) battle.register(inst, owner);
    if (input != null) inst.addTransformer(input, true);
  }

  public void resources(List<String> jars) throws IOException {
    if (battle == null) ScriptHierarchy.resources(jars);
    else battle.resources(jars);
  }

  public void check() {
    if (battle != null) battle.check();
    if (sector != null) sector.check();
  }
}
