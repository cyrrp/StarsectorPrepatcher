package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import java.lang.reflect.Proxy;
import java.util.Map;

/** Core must not resolve a single Division AI class. */
public class NoDivision {
  public static void main(String[] args) throws Exception {
    var loader = NoDivision.class.getClassLoader();
    if (loader.getResource("divisionai/DivisionAICombatPlugin.class") != null) throw new AssertionError();
    var engine =
        (CombatEngineAPI) Proxy.newProxyInstance(loader, new Class<?>[]{CombatEngineAPI.class}, (p, method, values) -> {
          if (method.getName().equals("getCustomData")) return Map.of();
          throw new AssertionError(method);
        });
    DivisionWaves.afterAdvance(engine);
    DivisionWaves.report();
    System.out.println("Division AI absent, no engine callbacks");
  }
}
