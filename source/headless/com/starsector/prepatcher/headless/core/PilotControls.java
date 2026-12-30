package com.starsector.prepatcher.headless.core;

import static com.fs.starfarer.api.combat.CollisionClass.*;
import static com.fs.starfarer.api.input.InputEventClass.*;
import static com.fs.starfarer.api.input.InputEventType.*;

import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.input.InputEventClass;
import com.fs.starfarer.api.input.InputEventType;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.combat.ai.N;
import com.fs.starfarer.combat.entities.Ship;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** RC10 polls the held keys separately from the ordered event list. */
public final class PilotControls {
  // W S A D Q E Shift X LMB RMB F V Z R Ctrl Alt C T G H 1..0 Enter Y
  private static final int[] KEY = {17,31,30,32,16,18,42,45,-1,-1,33,47,44,19,29,56,46,20,34,35,
      2,3,4,5,6,7,8,9,10,11,28,21};
  private static final ThreadLocal<Integer> buttons = new ThreadLocal<>();

  public static boolean keyDown(int key) {
    var held = buttons.get();
    if (held != null && key > 0) for (int i = 0; i < KEY.length; i++)
      if (key == KEY[i]) return (held & (1 << i)) != 0;
    return false;
  }

  public static boolean buttonDown(int button) {
    var held = buttons.get();
    return held != null && (button == 0 || button == 1) && (held & (256 << button)) != 0;
  }

  public static int x() { return buttons.get() == null ? 512 : 0; }
  public static int y() { return buttons.get() == null ? 384 : 0; }

  private final CombatState ui;
  private final Ship player;
  private final Method control, modifiers;
  private static final int MODIFIERS = (1 << 6) | (1 << 14) | (1 << 15);
  private int previous = -1;
  private final Constructor<?> event;
  private Ship pick, locked;

  PilotControls(CombatEngine engine, Class<?> inputs) throws ReflectiveOperationException {
    ui = (CombatState) engine.getCombatUI();
    player = engine.getPlayerShip();
    control = CombatState.class.getDeclaredMethod("controlPlayerShip", inputs, float.class);
    control.setAccessible(true);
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
    boolean mouse = KEY[index] < 0;
    var e = (InputEventAPI) event.newInstance(mouse ? MOUSE_EVENT : KEYBOARD_EVENT,
        mouse ? down ? MOUSE_DOWN : MOUSE_UP : down ? KEY_DOWN : KEY_UP, 512, 384,
        mouse ? index - 8 : KEY[index], '\0');
    modifiers.invoke(null, e);
    return e;
  }

  @SuppressWarnings("unchecked")
  void prepare(CombatEngine engine, Object input, int held, byte[] edges, float x, float y)
      throws ReflectiveOperationException {
    if (!player.isAlive() || engine.getPlayerShip() != player || !engine.isInPlay(player)) return;
    locked = player.getShipTarget();
    if (locked != null && !engine.isInPlay(locked)) ui.setTargetShip(locked = null);

    // Focus loss and the tactical map can clear held keys without sending releases.
    int first = held;
    for (byte edge : edges) first ^= 1 << (edge & 31);
    int reset = (previous == -1 ? -1 : previous ^ first) & MODIFIERS;
    for (; reset != 0; reset &= reset - 1) {
      int index = Integer.numberOfTrailingZeros(reset);
      change(index, (first & (1 << index)) != 0);
    }
    for (byte edge : edges) {
      var e = change(edge & 31, edge >= 0);
      // traverse computes both candidates before physics and processes unconsumed R after it.
      if (e.isControlDownEvent("SHIP_TARGET_SHIP")) pick = target(new Vector2f(x, y));
      ((List<InputEventAPI>) input).add(e);
    }
    previous = held & MODIFIERS;
  }

  void control(CombatEngine engine, Object input, int held, float x, float y, float dt)
      throws ReflectiveOperationException {
    if (!player.isAlive() || engine.getPlayerShip() != player || !engine.isInPlay(player)) return;
    // The host has already converted the cursor to world coordinates. Put it at logical
    // (0,0) for RC10's two viewport conversions, then restore the engine's exact viewport.
    var v = engine.getViewport();
    float left = v.getLLX(), bottom = v.getLLY(), w = v.getVisibleWidth(), h = v.getVisibleHeight(), z = v.getViewMult();
    buttons.set(held);
    try {
      v.set(x, y, w, h);
      control.invoke(ui, input, dt);
    } finally {
      buttons.remove();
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

  void after(Object input) {
    for (var raw : (List<?>) input) {
      var e = (InputEventAPI) raw;
      if (!e.isConsumed() && e.isControlDownEvent("SHIP_TARGET_SHIP")) {
        ui.setTargetShip(pick == player || pick == locked ? null : pick);
        e.consume();
      }
    }
    pick = locked = null;
  }
}
