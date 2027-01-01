package com.starsector.prepatcher.headless.core;

import com.fs.graphics.util.GLListManager;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** One owner-thread GL dispatch. Only panels serialize commands for the LWJGL display. */
public abstract sealed class DrawPass permits PanelCommands, WorldGeometry {
  private static final ThreadLocal<DrawPass> pass = new ThreadLocal<>();
  private static final Set<String> warnings = ConcurrentHashMap.newKeySet();

  public final PanelState state = new PanelState();
  public final PanelArrays arrays = new PanelArrays();
  private boolean suspended;

  public static DrawPass current() { return pass.get(); }

  // RC10's planet preview clears the flag between the surface and clouds.
  // Enforce suspension where the manager actually decides whether to use a list.
  public static boolean suspendLists() { return GLListManager.suspend || current() != null; }

  public static void unsupported(String operation) {
    if (warnings.add(operation)) System.err.println("[Headless] Skipped drawing operation " + operation);
  }

  public final boolean blocked() { return state.blocked(); }
  public final boolean copyBlocked() { return state.privateSource() || blocked(); }
  public final boolean offscreen() { return state.offscreen(); }

  final void begin(int width, int height) {
    state.reset(width, height);
    suspended = GLListManager.suspend;
    GLListManager.suspend = true;
    pass.set(this);
  }

  final void end() {
    pass.remove();
    arrays.reset();
    GLListManager.suspend = suspended;
  }
}
