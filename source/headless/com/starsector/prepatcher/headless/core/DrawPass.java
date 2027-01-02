package com.starsector.prepatcher.headless.core;

import com.fs.graphics.util.GLListManager;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** One owner-thread GL dispatch. Only panels serialize commands for the Vulkan client. */
public abstract sealed class DrawPass permits PanelCommands, WorldGeometry {
  private static final ScopedValue<DrawPass> PASS = ScopedValue.newInstance();
  private static final Set<String> warnings = ConcurrentHashMap.newKeySet();

  public final PanelState state = new PanelState();
  public final PanelArrays arrays = new PanelArrays();
  private Thread owner;

  public static DrawPass current() {
    if (!PASS.isBound()) return null;
    // Structured subtasks can inherit the binding, but only the owner may record.
    var pass = PASS.get();
    return pass.owner == Thread.currentThread() ? pass : null;
  }

  // RC10's planet preview clears the flag between the surface and clouds.
  // Enforce suspension where the manager actually decides whether to use a list.
  public static boolean suspendLists() { return GLListManager.suspend || current() != null; }

  public static void unsupported(String operation) {
    if (warnings.add(operation)) System.err.println("[Headless] Skipped drawing operation " + operation);
  }

  public final boolean blocked() { return state.blocked(); }
  public final boolean copyBlocked() { return state.privateSource() || blocked(); }
  public final boolean offscreen() { return state.offscreen(); }

  @FunctionalInterface
  interface Render<E extends Exception> {
    void draw() throws E;
  }

  final <E extends Exception> void record(int width, int height, Render<E> render) throws E {
    state.reset(width, height);
    boolean suspended = GLListManager.suspend;
    GLListManager.suspend = true;
    owner = Thread.currentThread();
    try {
      ScopedValue.where(PASS, this).call(() -> {
        render.draw();
        return null;
      });
    } finally {
      owner = null;
      GLListManager.suspend = suspended;
      arrays.reset();
      state.closeAttributes();
    }
  }
}
