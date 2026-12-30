package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.HeadlessAgent;
import java.lang.instrument.Instrumentation;

/** Entry point of the all JAR when used as a standalone agent. */
public final class ModAgent {
  private ModAgent() {}

  public static void premain(String arguments, Instrumentation inst) {
    HeadlessAgent.install(arguments, inst, (loader, name, input) -> LazyFontBuffers.apply(name, input));
  }
}
