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
  private final ByteBuffer mouseEvents = state(Mouse.class, "readBuffer");
  private int lastX, lastY, panelWidth, panelHeight;
  private boolean positioned;

  private static ByteBuffer state(Class<?> device, String name) throws ReflectiveOperationException {
    var field = device.getDeclaredField(name);
    field.setAccessible(true);
    return (ByteBuffer) field.get(null);
  }

  PanelInput() throws ReflectiveOperationException {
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

  private InputEventAPI button(InputEventType type, int x, int y, int value) throws ReflectiveOperationException {
    // RC10's input pump owns double-click recognition. Feed it one LWJGL 2
    // button record at a time to preserve its position among the window events.
    mouseEvents.clear().put((byte) value).put((byte) (type == InputEventType.MOUSE_DOWN ? 1 : 0))
        .putInt(x).putInt(y).putInt(0).putLong(System.nanoTime()).flip();
    // Preserve off-window coordinates during release and drag events.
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

  List<InputEventAPI> read(ByteBuffer packet, int width, int height) throws ReflectiveOperationException {
    int flags = packet.getInt(32);
    // A resize can change the bottom-left coordinates without generating any motion.
    if ((flags & 16) != 0 || panelWidth != width || panelHeight != height) positioned = false;
    panelWidth = width;
    panelHeight = height;
    poll.invoke(null);
    int count = packet.getInt(36);
    if (count < 0 || count > 56) throw new IllegalArgumentException("Invalid input count");
    packet.position(DisplayUI.EVENTS);
    var events = new ArrayList<InputEventAPI>(count);
    for (int i = 0; i < count; ++i) {
      int kind = packet.getInt(), detail = packet.getInt();
      int x = packet.getInt(), y = packet.getInt();
      int mods = packet.getInt();
      if ((flags & 128) != 0) continue;
      if (kind == 2 || kind == 3) {
        int code = key(detail);
        char ch = kind == 2 ? (char) (mods >>> 16) : 0;
        events.add(make(InputEventClass.KEYBOARD_EVENT, kind == 2 ? InputEventType.KEY_DOWN : InputEventType.KEY_UP,
            x, y, code, ch, mods));
      } else if (kind == 6 || (kind == 4 || kind == 5) && detail >= 1 && detail <= (kind == 4 ? 5 : 3)) {
        var type = kind == 6 ? InputEventType.MOUSE_MOVE : detail >= 4 ? InputEventType.MOUSE_SCROLL
            : kind == 4 ? InputEventType.MOUSE_DOWN : InputEventType.MOUSE_UP;
        int value = kind == 6 ? -1 : detail == 2 ? 2 : detail == 3 ? 1 : detail == 4 ? 120 : detail == 5 ? -120 : 0;
        events.add(make(InputEventClass.MOUSE_EVENT, type, x, y, value, '\0', mods));
      }
    }
    if (!positioned) {
      // The map polls the pointer for edge scrolling even on empty frames.
      // This position is not a motion event. Keep the first delta after a reset zero.
      lastX = Math.round(packet.getFloat(24));
      lastY = Math.round(packet.getFloat(28));
    }
    return events;
  }
}
