package com.starsector.prepatcher.headless.core;

import static com.fs.starfarer.api.combat.CollisionClass.*;
import static com.fs.starfarer.api.input.InputEventClass.*;
import static com.fs.starfarer.api.input.InputEventType.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.WeaponAPI.AIHints;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.input.InputEventClass;
import com.fs.starfarer.api.input.InputEventType;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.ai.N;
import com.fs.starfarer.combat.entities.Ship;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** RC10 polls the held keys separately from the ordered event list. */
public final class PilotControls {
  // W S A D Q E Shift X LMB RMB F V Z R Ctrl Alt C T G H 1..0 Enter Y
  private static final int[] KEY = {17,31,30,32,16,18,42,45,-1,-1,33,47,44,19,29,56,46,20,34,35,
      2,3,4,5,6,7,8,9,10,11,28,21};
  static final class Device {
    final boolean[] keys = new boolean[256];
    final boolean[] buttons = new boolean[3];
    int mouseX, mouseY;
    BaseLocation location;
    CombatViewport sectorView;
    boolean atOrigin, customPointer, active = true;

    void bind() { device.set(this); }
    void release() { device.remove(); }
  }

  private static final ThreadLocal<Device> device = new ThreadLocal<>();
  private static final ThreadLocal<Runnable> center = new ThreadLocal<>();

  public static void onCenter(Runnable callback) {
    if (callback == null) center.remove();
    else center.set(callback);
  }

  // The game requests the logical center. Only the current window knows its actual pixel coordinates.
  public static void centerCursor(int x, int y) {
    var callback = center.get();
    if (callback != null) callback.run();
  }

  private final Device inputDevice = new Device();
  private boolean viewport;
  private float left, bottom, width, height, scale;

  public static boolean keyDown(int key) {
    var state = device.get();
    return state != null && key > 0 && key < state.keys.length && state.keys[key];
  }

  public static boolean buttonDown(int button) {
    var state = device.get();
    return state != null && button >= 0 && button < state.buttons.length && state.buttons[button];
  }

  // Only fleet picking, steering and the world tooltip use the pointer's
  // presentation. UI events and the campaign's own viewport remain unchanged.
  public static CombatViewport sectorView(CampaignEngine engine) {
    var state = device.get();
    return state != null && state.sectorView != null && state.location == engine.getCurrentLocation()
        ? state.sectorView : engine.getViewport();
  }

  private static final java.util.Map<Object, Boolean> transparent = new java.util.WeakHashMap<>();

  public static void registerCursor(Object cursor, java.nio.IntBuffer pixels) {
    for (int i = pixels.position(); i < pixels.limit(); i++) {
      if ((pixels.get(i) >>> 24) != 0) {
        DrawPass.unsupported("native cursor image");
        return;
      }
    }
    synchronized (transparent) { transparent.put(cursor, true); }
  }

  public static void selectCursor(Object cursor) {
    var state = device.get();
    if (state != null) synchronized (transparent) { state.customPointer = transparent.containsKey(cursor); }
  }

  static boolean drawPointer() {
    var state = device.get();
    return state != null && state.active && !state.customPointer;
  }

  public static boolean activeWindow() {
    var state = device.get();
    return state != null && state.active;
  }

  public static int x() {
    var state = device.get();
    return state == null ? (int) Global.getSettings().getScreenWidth() / 2 : state.atOrigin ? 0 : state.mouseX;
  }

  public static int y() {
    var state = device.get();
    return state == null ? (int) Global.getSettings().getScreenHeight() / 2 : state.atOrigin ? 0 : state.mouseY;
  }

  void begin(CombatEngine engine, int held, float x, float y, float llx, float lly, float zoom) {
    var v = engine.getViewport();
    viewport = zoom != 0;
    for (int i = 0; i < KEY.length; i++)
      if (KEY[i] > 0) inputDevice.keys[KEY[i]] = (held & (1 << i)) != 0;
    inputDevice.buttons[0] = (held & 256) != 0;
    inputDevice.buttons[1] = (held & 512) != 0;
    if (viewport) {
      left = v.getLLX();
      bottom = v.getLLY();
      width = v.getVisibleWidth();
      height = v.getVisibleHeight();
      scale = v.getViewMult();
      var settings = Global.getSettings();
      v.set(llx, lly, settings.getScreenWidth() * zoom, settings.getScreenHeight() * zoom);
    }
    inputDevice.mouseX = Math.round(v.convertWorldXtoScreenX(x));
    inputDevice.mouseY = Math.round(v.convertWorldYtoScreenY(y));
    inputDevice.bind();
  }

  void end(CombatEngine engine) {
    inputDevice.release();
    if (viewport) {
      var v = engine.getViewport();
      v.set(left, bottom, width, height);
      v.setViewMult(scale);
    }
  }

  private final CombatState ui;
  private final Ship player;
  private final Method control, modifiers, transferHint;
  private static final int MODIFIERS = (1 << 6) | (1 << 14) | (1 << 15);
  private int previous = -1;
  private final Constructor<?> event;
  private Ship pick, locked;
  private final Field viewOnTarget;
  private boolean autoView, transferHintShown;

  PilotControls(CombatEngine engine, Class<?> inputs) throws ReflectiveOperationException {
    ui = (CombatState) engine.getCombatUI();
    player = engine.getPlayerShip();
    viewOnTarget = CombatState.class.getDeclaredField("viewOnTarget");
    viewOnTarget.setAccessible(true);
    control = CombatState.class.getDeclaredMethod("controlPlayerShip", inputs, float.class);
    control.setAccessible(true);
    transferHint = ui.getShipInfo().getClass().getDeclaredMethod("ÔÖO000");
    transferHint.setAccessible(true);
    Class<?> c = Class.forName(inputs.getPackageName() + ".C");
    event = c.getConstructor(InputEventClass.class, InputEventType.class, int.class, int.class, int.class, char.class);
    String keys = inputs.getPackageName();
    modifiers = Class.forName(keys + keys.substring(keys.lastIndexOf('.'))).getDeclaredMethod("o00000", c);
    modifiers.setAccessible(true);
    // RC10's default controls, without reading settings from a desktop profile.
    Class.forName("com.fs.starfarer.title.Oo" + "O".repeat(254) + ".B").getMethod("return").invoke(null);
  }

  // The actual RC10 event generator records modifier keys in static fields. Both
  // its held-key matcher and its per-event bindings read those fields.
  private InputEventAPI change(int index, boolean down) throws ReflectiveOperationException {
    // U and Backslash are edge-only. Never alias them to held keys.
    int code = index == 32 ? 22 : index == 33 ? 43 : KEY[index];
    boolean mouse = code < 0;
    var e = (InputEventAPI) event.newInstance(mouse ? MOUSE_EVENT : KEYBOARD_EVENT,
        mouse ? down ? MOUSE_DOWN : MOUSE_UP : down ? KEY_DOWN : KEY_UP, inputDevice.mouseX, inputDevice.mouseY,
        mouse ? index - 8 : code, '\0');
    modifiers.invoke(null, e);
    return e;
  }

  @SuppressWarnings("unchecked")
  void prepare(CombatEngine engine, Object input, int held, byte[] edges, float x, float y, List<InputEventAPI> panel)
      throws ReflectiveOperationException {
    // The tactical selector and target camera still belong to the player after losing the flagship.
    if (engine.getPlayerShip() != player) return;
    locked = player.getShipTarget();
    if (locked != null && !engine.isInPlay(locked)) ui.setTargetShip(locked = null);
    if (ui.isViewOnTarget()) {
      if (!visible(locked)) {
        ui.setTargetShip(locked = null);
        focus(false);
      } else ui.setVideoFeedSource(locked);
    }

    if (panel != null) {
      for (var e : panel) {
        if (e.isConsumed()) continue;
        if (e.isControlDownEvent("SHIP_TARGET_SHIP")) pick = target(new Vector2f(x, y));
        ((List<InputEventAPI>) input).add(e);
      }
      return;
    }

    // Focus loss and the tactical map can clear held keys without sending releases.
    int first = held;
    for (byte edge : edges) if ((edge & 32) == 0) first ^= 1 << (edge & 31);
    int reset = (previous == -1 ? -1 : previous ^ first) & MODIFIERS;
    for (; reset != 0; reset &= reset - 1) {
      int index = Integer.numberOfTrailingZeros(reset);
      change(index, (first & (1 << index)) != 0);
    }
    for (byte edge : edges) {
      var e = change(edge & 127, edge >= 0);
      // traverse computes both candidates before physics and processes unconsumed R after it.
      if (e.isControlDownEvent("SHIP_TARGET_SHIP")) pick = target(new Vector2f(x, y));
      ((List<InputEventAPI>) input).add(e);
    }
    previous = held & MODIFIERS;
  }

  private boolean canFly(CombatEngine engine) {
    return player.isAlive() && engine.getPlayerShip() == player && engine.isInPlay(player);
  }

  void control(CombatEngine engine, Object input, float x, float y, float dt, boolean panel)
      throws ReflectiveOperationException {
    // ShipInfo clears the previous lock when it first sets the transfer hint, after
    // target picking and before engine.advance. The next R can select a target again.
    if (player.isHulk() && !transferHintShown && engine.getPlayerShip() == player
        && !engine.getPlayerTaskManager().isInFullRetreat() && engine.getShipPlayerIsTransferringCommandTo() == null
        && !((String) transferHint.invoke(ui.getShipInfo())).isBlank()) {
      player.setShipTarget(null);
      transferHintShown = true;
    }
    if (!canFly(engine) || panel && (ui.isShowingCommandUI() || ui.isShowingDialog())) return;
    if (panel || viewport) {
      control.invoke(ui, input, dt);
      return;
    }
    // PIN2 provided a world target with no camera. Preserve its exact float values.
    var v = engine.getViewport();
    float left = v.getLLX(), bottom = v.getLLY(), w = v.getVisibleWidth(), h = v.getVisibleHeight(), z = v.getViewMult();
    inputDevice.atOrigin = true;
    try {
      v.set(x, y, w, h);
      control.invoke(ui, input, dt);
    } finally {
      inputDevice.atOrigin = false;
      v.set(left, bottom, w, h);
      v.setViewMult(z);
    }
  }

  private Ship target(Vector2f cursor) {
    var broad = N.o00000(player, true, cursor, NONE, SHIP, FIGHTER);
    var near = N.o00000(player, true, cursor);
    if (near instanceof Ship hit && inside(hit, cursor, 0) && hit != locked) return hit;
    return broad instanceof Ship hit && inside(hit, cursor, 120) ? hit : null;
  }

  private static boolean inside(Ship ship, Vector2f cursor, int pad) {
    return com.fs.starfarer.api.util.Misc.getDistance(cursor, ship.getLocation()) <= ship.getCollisionRadius() + pad
        && ship.isTargetable();
  }

  private boolean visible(Ship target) {
    if (target == null) return false;
    var fog = CombatEngine.getInstance().getFogOfWar(player.getOriginalOwner());
    return fog == null || fog.isVisible(target);
  }

  private void focus(boolean on) throws IllegalAccessException {
    viewOnTarget.setBoolean(ui, on);
    if (!on) ui.setVideoFeedSource(null);
    ui.getViewMouseOffset().setDest(0, 0);
    ui.getViewMouseOffset().setCurr(0, 0);
  }

  private boolean autoZoom() {
    var group = player.getSelectedGroup();
    if (group != null && !ui.isAutopilotOn())
      for (var weapon : group.getWeapons()) if (weapon.hasAIHint(AIHints.AUTOZOOM)) return true;
    return false;
  }

  void after(CombatEngine engine, Object input) throws IllegalAccessException {
    if (engine.getPlayerShip() != player) return;
    for (var raw : (List<?>) input) {
      var e = (InputEventAPI) raw;
      if (e.isConsumed()) continue;
      if (e.isControlDownEvent("C2_TOGGLE_AUTOPILOT") && canFly(engine) && !player.controlsLocked()) {
        ui.setAutopilot(!ui.isAutopilotOn());
        e.consume();
      } else if (e.isControlDownEvent("SHIP_TARGET_SHIP")) {
        var selected = pick == player || pick == locked ? null : pick;
        if (ui.isShowingCommandUI() && ui.getWarroom().isShowingVideoFeed()) {
          // During a feed setTargetShip(null) would also clear RC10's camera source.
          if (selected == null) player.setShipTarget(null);
          else {
            ui.setTargetShip(selected);
            ui.getTargetReticleRenderer().o00000(selected);
            viewOnTarget.setBoolean(ui, false);
          }
        } else {
          ui.setTargetShip(selected);
          if (ui.isViewOnTarget()) focus(false);
        }
        e.consume();
      } else {
        // CombatState.traverse evaluates AUTOZOOM here, on unconsumed events only.
        boolean auto = autoZoom(), manual = e.isControlDownEvent("SHIP_TOGGLE_XPAN_MODE");
        boolean focused = ui.isViewOnTarget();
        if (auto ? !focused && player.getShipTarget() != null : manual || focused && autoView) {
          focus(!focused && visible(player.getShipTarget()));
          autoView = !manual && ui.isViewOnTarget();
          if (manual) e.consume();
        }
      }
    }
    pick = locked = null;
  }
}
