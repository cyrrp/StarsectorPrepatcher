package com.starsector.prepatcher.headless.core;

import static com.fs.starfarer.api.input.InputEventClass.*;
import static com.fs.starfarer.api.input.InputEventType.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.input.InputEventClass;
import com.fs.starfarer.api.input.InputEventType;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.combat.CombatViewport;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Rebuild the native events and the state RC10 polls between events, on the sector thread. */
public final class CampaignInput implements AutoCloseable {
  private final PilotControls.Device device = new PilotControls.Device();
  private final List<InputEventAPI> events = new ArrayList<>();
  private final Constructor<?> event;
  private final Method modifiers, shift, ctrl, alt, dx, dy, doubleClick;

  private static final Class<?> EVENT = Arrays.stream(com.fs.starfarer.ui.newui.String.class.getMethods())
      .filter(m -> m.getName().equals("fleetMemberClicked")).findFirst().orElseThrow().getParameterTypes()[2];
  private static final Field BUTTON_PRESSED;

  static {
    String pkg = EVENT.getPackageName();
    try {
      BUTTON_PRESSED = Class.forName(pkg + pkg.substring(pkg.lastIndexOf('.'))).getField("new");
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  // RC10's input pump resets the one-button-per-frame latch before delivering any events.
  static void beginFrame() throws IllegalAccessException {
    BUTTON_PRESSED.setBoolean(null, false);
  }

  public CampaignInput() throws ReflectiveOperationException {
    event = EVENT.getConstructor(InputEventClass.class, InputEventType.class, int.class, int.class, int.class, char.class);
    modifiers = BUTTON_PRESSED.getDeclaringClass().getDeclaredMethod("o00000", EVENT);
    modifiers.setAccessible(true);
    shift = EVENT.getMethod("setShiftDown", boolean.class);
    ctrl = EVENT.getMethod("setCtrlDown", boolean.class);
    alt = EVENT.getMethod("setAltDown", boolean.class);
    dx = EVENT.getMethod("setDX", int.class);
    dy = EVENT.getMethod("setDY", int.class);
    doubleClick = EVENT.getMethod("setDoubleClick", boolean.class);
    device.mouseX = Math.round(Global.getSettings().getScreenWidth() / 2);
    device.mouseY = Math.round(Global.getSettings().getScreenHeight() / 2);
  }

  public void sectorView(float x, float y, float span) {
    var settings = Global.getSettings();
    float zoom = span / settings.getScreenHeight(), width = zoom * settings.getScreenWidth();
    device.location = CampaignEngine.getInstance().getCurrentLocation();
    device.sectorView = new CombatViewport(x - width / 2, y - span / 2, width, span);
    device.sectorView.setViewMult(zoom);
  }

  public void clearView() {
    device.sectorView = null;
    device.location = null;
  }

  public void reset() throws ReflectiveOperationException {
    pointer(device.mouseX, device.mouseY, true, device.active);
  }

  public void pointer(int x, int y, boolean reset, boolean active) throws ReflectiveOperationException {
    device.active = active;
    device.mouseX = x;
    device.mouseY = y;
    if (!reset) return;
    clearView();
    events.clear();
    var focus = Global.getFocusManager();
    if (com.fs.state.AppDriver.getInstance().getCurrentState() instanceof com.fs.starfarer.combat.CombatState ui) {
      // The map's focusLost() is empty. Release outside the map before detaching its focus.
      var pane = ui.getWarroom().getMapDisplay();
      if (pane == focus.getAllEventsFocusOwner() && (pane.isDragging() || pane.isBoxSelecting())) {
        var release = (InputEventAPI) event.newInstance(MOUSE_EVENT, MOUSE_UP, 1_000_000, 1_000_000,
            pane.isDragging() ? 1 : 0, '\0');
        focus.processInput(List.of(release));
      }
    }
    if (focus.getAllEventsFocusOwner() instanceof com.fs.starfarer.ui.g scroll) {
      // Scroll panes inherit an empty focusLost(). Release the thumb without clicking a child.
      var list = BUTTON_PRESSED.getDeclaringClass().getMethod("Ó00000").getReturnType();
      var release = com.fs.starfarer.ui.g.class.getMethod("processScrollInputOnly", list, boolean.class);
      for (int i = 0; i <= 1 && focus.getAllEventsFocusOwner() == scroll; i++) {
        var batch = list.getConstructor().newInstance();
        list.getMethod("add", Object.class).invoke(batch, event.newInstance(MOUSE_EVENT, MOUSE_UP, x, y, i, '\0'));
        release.invoke(scroll, batch, false);
      }
    }
    focus.clear();
    releaseControls();
  }

  private void releaseControls() throws ReflectiveOperationException {
    for (int i = 0; i < device.keys.length; i++)
      if (device.keys[i])
        modifiers.invoke(null, event.newInstance(KEYBOARD_EVENT, KEY_UP, device.mouseX, device.mouseY, i, '\0'));
    Arrays.fill(device.keys, false);
    Arrays.fill(device.buttons, false);
  }

  public void add(InputEventType type, int x, int y, int value, char ch, int deltaX, int deltaY,
      boolean shiftDown, boolean ctrlDown, boolean altDown, boolean twice) throws ReflectiveOperationException {
    boolean key = type == KEY_DOWN || type == KEY_UP;
    var e = (InputEventAPI) event.newInstance(key ? KEYBOARD_EVENT : MOUSE_EVENT, type, x, y, value, ch);
    if (key) {
      device.keys[value] = type == KEY_DOWN;
      modifiers.invoke(null, e);
    } else if (type == MOUSE_DOWN || type == MOUSE_UP) device.buttons[value] = type == MOUSE_DOWN;
    shift.invoke(e, shiftDown);
    ctrl.invoke(e, ctrlDown);
    alt.invoke(e, altDown);
    dx.invoke(e, deltaX);
    dy.invoke(e, deltaY);
    doubleClick.invoke(e, twice);
    events.add(e);
  }

  /** Keep polling bound through the screen pass, including the first draw after a transition. */
  public void bind() { device.bind(); }

  private boolean hasPosition() {
    for (var event : events) if (event.isMouseMoveEvent()) return true;
    return false;
  }

  public List<InputEventAPI> poll() throws ReflectiveOperationException {
    bind();
    // RC10's mouse pump emits position before buttons and keys even without motion.
    if (device.active && !hasPosition()) {
      var cursor = (InputEventAPI) event.newInstance(MOUSE_EVENT, MOUSE_MOVE, device.mouseX, device.mouseY, -1, '\0');
      modifiers.invoke(null, cursor);
      events.add(0, cursor);
    }
    var batch = List.copyOf(events);
    events.clear();
    return batch;
  }

  @Override public void close() {
    // RC10 keeps Shift, Ctrl and Alt outside the device. The sector and
    // its engagement share those statics even though their devices differ.
    try {
      releaseControls();
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Could not release campaign controls", e);
    } finally {
      device.release();
    }
  }
}
