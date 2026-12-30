package com.starsector.prepatcher.headless.core;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.List;

/** Entry point for an isolated combat host. Install before Prepatcher in a fresh RC10 process. */
public final class HeadlessAgent implements ClassFileTransformer {
  private static Instrumentation instrumentation;
  private static Rc10RandomCalls calls;
  private static volatile IllegalStateException failure;
  private final boolean inputs;

  private HeadlessAgent(boolean inputs) {
    this.inputs = inputs;
  }

  public static synchronized void premain(String arguments, Instrumentation inst) {
    if (arguments != null || instrumentation != null) throw new IllegalStateException("Expected one headless agent");
    instrumentation = inst;
    inst.addTransformer(new HeadlessAgent(false));
  }

  private static synchronized void start() {
    if (instrumentation == null) throw new IllegalStateException("Missing headless -javaagent");
    if (calls != null) throw new IllegalStateException("Headless resources already started");
    calls = new Rc10RandomCalls();
    instrumentation.addTransformer(calls);
    // See the current class after Prepatcher. No class in LWJGL itself is replaced.
    instrumentation.addTransformer(new HeadlessAgent(true), true);
  }

  /** Called by the host after both agents' premain methods. Reuse resources across missions. */
  public static void loadCombat(List<String> expectedOrder) throws Exception {
    start();
    var resources = GameResources.configure(expectedOrder, (mods, jars) -> calls.resources(jars));
    check();
    resources.load(false);
    check();
  }

  /** ClassFileTransformer exceptions are ignored by the VM. Check again after lazy game code ran. */
  public static void check() {
    var problem = failure;
    if (problem != null) throw problem;
    if (calls != null) calls.check();
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (loader == null) return null;
    try {
      if (inputs) return InputQueries.apply(loader, name, input, null);
      if (name == null) return null;
      return switch (name) {
        case CpuTextureLoader.TARGET -> CpuTextureLoader.apply(input);
        case ShipRegistration.TARGET -> ShipRegistration.apply(input);
        default -> {
          byte[] ordered = CombatOrder.apply(name, input);
          yield ordered != null ? ordered : StartupDevice.apply(name, input);
        }
      };
    } catch (RuntimeException | LinkageError error) {
      if (failure == null) failure = new IllegalStateException("Headless transformation failed for " + name, error);
      return null;
    }
  }
}
