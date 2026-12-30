package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.HeadlessAgent;
import java.lang.instrument.Instrumentation;
import java.security.NoSuchAlgorithmException;

/** Entry point of the all JAR when used as a standalone agent. */
public final class ModAgent {
  private ModAgent() {}

  public static void premain(String arguments, Instrumentation inst) {
    HeadlessAgent.install(arguments, inst, (loader, name, input) -> {
      if (name == null) return null;
      var resources = ModDevices.apply(name, input, true);
      if (resources != null) return resources;
      try {
        return MagicHud.apply(name, input);
      } catch (NoSuchAlgorithmException error) {
        throw new IllegalStateException(error);
      }
    });
  }
}
