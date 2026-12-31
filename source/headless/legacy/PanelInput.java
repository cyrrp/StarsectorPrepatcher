import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/** Input for RC10 widgets on a hidden LWJGL 2 surface. */
final class PanelInput {
  private final Constructor<?> event;
  private final Method poll, shift, ctrl, alt, dx, dy;
  private final Field mouseX = Mouse.class.getDeclaredField("x"), mouseY = Mouse.class.getDeclaredField("y");
  private final ByteBuffer keys = state(Keyboard.class, "keyDownBuffer"), buttons = state(Mouse.class, "buttons");
  private final ByteBuffer mouseEvents = state(Mouse.class, "readBuffer");
  private final byte[] heldKeys = new byte[keys.capacity()], heldButtons = new byte[buttons.capacity()];
  private final int[] indices = new int[56];
  private int lastX, lastY, panelHeight;
  private boolean positioned;

  private static ByteBuffer state(Class<?> device, String name) throws ReflectiveOperationException {
    var field = device.getDeclaredField(name);
    field.setAccessible(true);
    return (ByteBuffer) field.get(null);
  }

  PanelInput() throws Exception {
    // RC10's concrete event type and input pump live in the same obfuscated package.
    var type = Arrays.stream(com.fs.starfarer.ui.newui.String.class.getMethods())
        .filter(m -> m.getName().equals("fleetMemberClicked")).findFirst().orElseThrow().getParameterTypes()[2];
    event = type.getConstructor(InputEventClass.class, InputEventType.class, int.class, int.class, int.class, char.class);
    String pkg = type.getPackageName();
    poll = Class.forName(pkg + pkg.substring(pkg.lastIndexOf('.'))).getMethod("Ó00000");
    shift = type.getMethod("setShiftDown", boolean.class);
    ctrl = type.getMethod("setCtrlDown", boolean.class);
    alt = type.getMethod("setAltDown", boolean.class);
    dx = type.getMethod("setDX", int.class);
    dy = type.getMethod("setDY", int.class);
    mouseX.setAccessible(true);
    mouseY.setAccessible(true);
  }

  void reset() throws ReflectiveOperationException {
    var focus = Global.getFocusManager();
    if (focus.getAllEventsFocusOwner() instanceof com.fs.starfarer.ui.g scroll) {
      // RC10's scroller inherits an empty focusLost(). End a thumb or content drag
      // through its scroll handler alone: a short drag can replay a click to children.
      var list = poll.getReturnType();
      var release = com.fs.starfarer.ui.g.class.getMethod("processScrollInputOnly", list, boolean.class);
      for (int button = 0; button <= 1 && focus.getAllEventsFocusOwner() == scroll; ++button) {
        var events = list.getConstructor().newInstance();
        list.getMethod("add", Object.class).invoke(events, event.newInstance(InputEventClass.MOUSE_EVENT,
            InputEventType.MOUSE_UP, lastX, lastY, button, '\0'));
        release.invoke(scroll, events, false);
      }
    }
    // W cancels an armed button without triggering its action.
    focus.clear();
    Arrays.fill(heldKeys, (byte) 0);
    Arrays.fill(heldButtons, (byte) 0);
    positioned = false;
  }

  void cancelMapDrag(int button) throws ReflectiveOperationException {
    // The map's focusLost() is empty. Release outside the view (as in
    // CombatState's codex overlay) so a lost press cannot place an order.
    var release = (InputEventAPI) event.newInstance(InputEventClass.MOUSE_EVENT, InputEventType.MOUSE_UP,
        1_000_000, 1_000_000, button, '\0');
    Global.getFocusManager().processInput(List.of(release));
  }

  private InputEventAPI button(InputEventType type, int x, int y, int value) throws ReflectiveOperationException {
    // RC10's input pump owns double-click recognition. Feed it one LWJGL 2
    // button record at a time to preserve its position among the window events.
    mouseEvents.clear().put((byte) value).put((byte) (type == InputEventType.MOUSE_DOWN ? 1 : 0))
        .putInt(x).putInt(y).putInt(0).putLong(System.nanoTime()).flip();
    // The logical radar and the edges of fitted panels can lie outside the hidden Display.
    boolean clip = Mouse.isClipMouseCoordinatesToWindow();
    Mouse.setClipMouseCoordinatesToWindow(false);
    try {
      for (var item : (List<?>) poll.invoke(null)) {
        if (item instanceof InputEventAPI e && e.getEventType() == type && e.getEventValue() == value) return e;
      }
    } finally {
      Mouse.setClipMouseCoordinatesToWindow(clip);
    }
    throw new IllegalStateException("Missing RC10 mouse button event");
  }

  private InputEventAPI make(InputEventClass source, InputEventType type, int x, int y, int value, char ch, int mods)
      throws ReflectiveOperationException {
    var e = type == InputEventType.MOUSE_DOWN || type == InputEventType.MOUSE_UP ? button(type, x, y, value)
        : (InputEventAPI) event.newInstance(source, type, x, y, value, ch);
    shift.invoke(e, (mods & 1) != 0);
    ctrl.invoke(e, (mods & 4) != 0);
    alt.invoke(e, (mods & 8) != 0);
    if (source == InputEventClass.MOUSE_EVENT) {
      if (type == InputEventType.MOUSE_MOVE && positioned) {
        dx.invoke(e, x - lastX);
        dy.invoke(e, y - lastY);
      }
      lastX = x;
      lastY = y;
      positioned = true;
    }
    return e;
  }

  void navigate(Object map, int x, int y, int wheel) throws ReflectiveOperationException {
    poll.invoke(null);
    mouseX.setInt(null, x);
    mouseY.setInt(null, y);
    if (wheel == 0) return;
    var type = poll.getReturnType();
    var events = type.getConstructor().newInstance();
    var add = type.getMethod("add", Object.class);
    for (int i = 0; i < Math.min(16, Math.abs(wheel)); i++)
      add.invoke(events, make(InputEventClass.MOUSE_EVENT, InputEventType.MOUSE_SCROLL,
          x, y, wheel > 0 ? 120 : -120, '\0', 0));
    map.getClass().getMethod("processInput", type).invoke(map, events);
  }

  int x() { return lastX; }
  int y() { return lastY; }

  Class<?> type() { return poll.getReturnType(); }

  // X11 sends a release for wheel buttons. It has no matching RC10 event, but
  // its slot still counts when the window uses the reply to resume dispatch.
  long bit(int eventIndex) { return 1L << indices[eventIndex]; }

  Object batch(List<InputEventAPI> events) throws ReflectiveOperationException {
    var batch = type().getConstructor().newInstance();
    var add = type().getMethod("add", Object.class);
    for (var event : events) add.invoke(batch, event);
    return batch;
  }

  private static int key(int detail) {
    // The main Set 1 block has the XKB offset. Extended keys have separate LWJGL codes.
    return switch (detail) {
      case 104 -> Keyboard.KEY_NUMPADENTER;
      case 105 -> Keyboard.KEY_RCONTROL;
      case 108 -> Keyboard.KEY_RMENU;
      case 110 -> Keyboard.KEY_HOME;
      case 111 -> Keyboard.KEY_UP;
      case 112 -> Keyboard.KEY_PRIOR;
      case 113 -> Keyboard.KEY_LEFT;
      case 114 -> Keyboard.KEY_RIGHT;
      case 115 -> Keyboard.KEY_END;
      case 116 -> Keyboard.KEY_DOWN;
      case 117 -> Keyboard.KEY_NEXT;
      case 118 -> Keyboard.KEY_INSERT;
      case 119 -> Keyboard.KEY_DELETE;
      default -> detail >= 9 && detail <= 96 ? detail - 8 : Keyboard.KEY_NONE;
    };
  }

  // DisplayUI samples the scaled panel at the center of each FLC1 pixel.
  private static int pixel(double position, int source, int fitted) {
    return (int) Math.floor((position + .5) * source / fitted);
  }

  List<InputEventAPI> read(ByteBuffer packet, int left, int width, int height) throws ReflectiveOperationException {
    int flags = packet.getInt(32);
    int logicalWidth = (flags & 256) != 0 ? 1280 : 1024;
    int fittedHeight = (flags & 256) != 0 ? 800 : 640;
    if ((flags & 16) != 0) reset();
    // Tab can switch between the flight crop and the fitted map without
    // a mouse event. Reproject the window pointer before polling the map.
    if (panelHeight != height) positioned = false;
    panelHeight = height;
    poll.invoke(null);
    int count = packet.getInt(36);
    if (count < 0 || count > indices.length) throw new IllegalArgumentException("Invalid input count");
    packet.position(40);
    var events = new ArrayList<InputEventAPI>(count);
    for (int i = 0; i < count; ++i) {
      int kind = packet.getInt(), detail = packet.getInt();
      int x = pixel(packet.getInt() - left, logicalWidth, width);
      int y = pixel(packet.getInt(), height, fittedHeight);
      int mods = packet.getInt();
      if ((flags & 128) != 0) continue;
      indices[events.size()] = i;
      if (kind == 2 || kind == 3) {
        int code = key(detail);
        heldKeys[code] = (byte) (kind == 2 ? 1 : 0);
        char ch = kind == 2 ? (char) (mods >>> 16) : 0;
        events.add(make(InputEventClass.KEYBOARD_EVENT, kind == 2 ? InputEventType.KEY_DOWN : InputEventType.KEY_UP,
            x, y, code, ch, mods));
      } else if (kind == 6 || (kind == 4 || kind == 5) && detail >= 1 && detail <= (kind == 4 ? 5 : 3)) {
        var type = kind == 6 ? InputEventType.MOUSE_MOVE : detail >= 4 ? InputEventType.MOUSE_SCROLL
            : kind == 4 ? InputEventType.MOUSE_DOWN : InputEventType.MOUSE_UP;
        int value = kind == 6 ? -1 : detail == 2 ? 2 : detail == 3 ? 1 : detail == 4 ? 120 : detail == 5 ? -120 : 0;
        if (value >= 0 && value < heldButtons.length) heldButtons[value] = (byte) (kind == 4 ? 1 : 0);
        events.add(make(InputEventClass.MOUSE_EVENT, type, x, y, value, '\0', mods));
      }
    }
    if (!positioned) {
      // The map polls the pointer for edge scrolling even on empty frames.
      // This position is not a motion event. Keep the first delta after a reset zero.
      lastX = pixel(packet.getFloat(24) - left, logicalWidth, width);
      lastY = pixel(packet.getFloat(28), height, fittedHeight);
    }
    // Restore the caches after every hidden device poll. RC10 reads them
    // directly for scroll tracks, map edge scrolling and held controls.
    keys.put(0, heldKeys);
    buttons.put(0, heldButtons);
    mouseX.setInt(null, lastX);
    mouseY.setInt(null, lastY);
    return events;
  }
}
