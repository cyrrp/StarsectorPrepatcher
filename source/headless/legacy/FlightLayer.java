import static org.lwjgl.opengl.GL11.*;

import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.input.InputEventClass;
import com.fs.starfarer.api.input.InputEventType;
import com.fs.starfarer.ui.OO0O;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.opengl.GLContext;
import org.magiclib.bounty.ui.InteractiveUIPanelPlugin;

/** Optional display process. All UI instances and all GL calls belong to this thread. */
public final class FlightLayer implements LegacyLayer.Callback {
  private static final long GUIDE = 1L << 56, PAUSE = 1L << 57, MAP = 1L << 58;
  private final Button guide, map, chart, resume;
  private final boolean hud;
  private int width, height;
  private final Button back = new Button(103, 26, GUIDE, null);

  public FlightLayer() { this(false); }

  FlightLayer(boolean hud) {
    this.hud = hud;
    // The full-size Vulkan hit regions would hide parts of RC10's instruments.
    guide = hud ? new Button(72, 22, GUIDE, "F1 help") : new Button(218, 24, GUIDE, null);
    map = hud ? new Button(78, 22, MAP, "Tab map") : new Button(166, 200, MAP, null);
    chart = hud ? new Button(78, 22, MAP, "Tab back") : new Button(117, 24, MAP, null);
    resume = hud ? new Button(74, 22, PAUSE, "Resume") : new Button(220, 82, PAUSE, null);
  }

  private void layout(int width, int height) {
    this.width = width;
    this.height = height;
    guide.place(hud ? 12 : 16, height - (hud ? 5 : 16));
    map.place(hud ? 88 : width - 182, height - (hud ? 5 : 16));
    chart.place(hud ? 88 : 16, height - (hud ? 5 : 53));
    resume.place(hud ? 170 : width / 2 - 110, hud ? height - 5 : 98);
    back.place(width / 2 + 255, height - height / 2 + 203);
  }

  private float last;
  private long consumed;

  private static final class Button {
    final InteractiveUIPanelPlugin panel = new InteractiveUIPanelPlugin();
    final long action;
    final OO0O box;

    final com.fs.starfarer.ui.d label;

    Button(int w, int h, long action, String text) {
      box = new OO0O(w, h);
      panel.setEatAllClicks(true);
      this.action = action;
      label = text == null ? null : new com.fs.starfarer.ui.d(text, "graphics/fonts/victor14.fnt",
          new java.awt.Color(160, 230, 245), true);
      if (label != null) label.autoSize();
    }

    void place(int x, int top) {
      box.setLocation(x, top - box.getHeight());
      panel.positionChanged(box);
      if (label != null)
        label.getPosition().setLocation(x + (box.getWidth() - label.getWidth()) / 2,
            box.getY() + (box.getHeight() - label.getHeight()) / 2);
    }

    void draw(List<InputEventAPI> events, float dt, float x, float y) {
      boolean hover = x >= box.getX() && x < box.getX() + box.getWidth() && y >= box.getY()
          && y < box.getY() + box.getHeight();
      panel.setBGColor(64, 214, 178, hover ? 55 : 10);
      panel.processInput(events);
      panel.advance(dt);
      panel.renderBelow(1);
      panel.render(1);
      if (label != null) label.render(1);
    }
  }

  // MagicLib buttons receive pointer events only. No campaign or RC10 key bindings are loaded.
  private static final class Pointer implements InputEventAPI {
    private final int x, y, button, mods;
    private final InputEventType type;
    private boolean consumed;

    Pointer(int kind, int detail, int x, int y, int mods) {
      this.x = x;
      this.y = y;
      this.mods = mods;
      type = kind == 6 ? InputEventType.MOUSE_MOVE : detail >= 4 ? InputEventType.MOUSE_SCROLL
          : kind == 4 ? InputEventType.MOUSE_DOWN : InputEventType.MOUSE_UP;
      button = kind == 6 ? 0 : detail == 2 ? 2 : detail == 3 ? 1 : detail == 4 ? 120 : detail == 5 ? -120 : detail - 1;
    }

    public int getEventValue() { return button; }
    public int getX() { return x; }
    public int getY() { return y; }
    public int getDX() { return 0; }
    public int getDY() { return 0; }
    public InputEventClass getEventClass() { return InputEventClass.MOUSE_EVENT; }
    public InputEventType getEventType() { return type; }
    public void logEvent() { System.err.println(type + " " + x + " " + y); }
    public boolean isConsumed() { return consumed; }
    public void consume() { consumed = true; }
    public boolean isMouseEvent() { return true; }
    public boolean isRepeat() { return false; }
    public boolean isKeyboardEvent() { return false; }
    public boolean isKeyUpEvent() { return false; }
    public boolean isKeyDownEvent() { return false; }
    public boolean isMouseDownEvent() { return type == InputEventType.MOUSE_DOWN; }
    public boolean isMouseUpEvent() { return type == InputEventType.MOUSE_UP; }
    public boolean isMouseMoveEvent() { return type == InputEventType.MOUSE_MOVE; }
    public boolean isMouseScrollEvent() { return type == InputEventType.MOUSE_SCROLL; }
    public boolean isLMBEvent() { return button == 0 && (isMouseUpEvent() || isMouseDownEvent()); }
    public boolean isRMBEvent() { return button == 1 && (isMouseUpEvent() || isMouseDownEvent()); }
    public boolean isLMBDownEvent() { return button == 0 && isMouseDownEvent(); }
    public boolean isLMBUpEvent() { return button == 0 && isMouseUpEvent(); }
    public boolean isRMBDownEvent() { return button == 1 && isMouseDownEvent(); }
    public boolean isRMBUpEvent() { return button == 1 && isMouseUpEvent(); }
    public char getEventChar() { return 0; }
    public boolean isShiftDown() { return (mods & 1) != 0; }
    public boolean isCtrlDown() { return (mods & 4) != 0; }
    public boolean isAltDown() { return (mods & 8) != 0; }
    public boolean isUnmodified() { return (mods & 13) == 0; }
    public boolean isDoubleClick() { return false; }
    public boolean isModifierKey() { return false; }
    public boolean isControlDownEvent(String key) { return false; }
    public boolean isControlUpEvent(String key) { return false; }
    public boolean isControlActivated(String key) { return false; }
  }

  @Override
  public long draw(long sequence, int width, int height, ByteBuffer packet) throws Exception {
    return draw(sequence, width, height, packet, false);
  }

  long draw(long sequence, int width, int height, ByteBuffer packet, boolean flipped) throws Exception {
    if (packet.getInt() != 0x31434c46) throw new IllegalArgumentException("Expected FLC1");
    int tick = packet.getInt();
    float now = packet.getFloat(), cx = packet.getFloat(), cy = packet.getFloat(), span = packet.getFloat();
    float x = packet.getFloat(), y = packet.getFloat();
    int flags = packet.getInt(), count = packet.getInt();
    if (packet.getInt() != width || packet.getInt() != height)
      throw new IllegalArgumentException("Unexpected FLC1 dimensions");
    if (this.width != width || this.height != height) layout(width, height);
    if (count < 0 || count > 56 || tick < 0 || !(span > 0) || !Float.isFinite(now + cx + cy + x + y))
      throw new IllegalArgumentException("Invalid layer context");
    List<InputEventAPI> events = new ArrayList<>(count);
    int[] indices = new int[count];
    for (int i = 0; i < count; ++i) {
      int kind = packet.getInt(), detail = packet.getInt(), u = packet.getInt(), v = packet.getInt(), mods = packet.getInt();
      if (kind < 4 || kind > 6) continue;
      indices[events.size()] = i;
      events.add(new Pointer(kind, detail, u, v, mods));
    }
    if (packet.hasRemaining()) throw new IllegalArgumentException("Trailing FLC1 data");
    float dt = Math.max(0, now - last);
    last = now;
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    glOrtho(0, width, flipped ? height : 0, flipped ? 0 : height, -1, 1);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    long result = 0;
    for (Button button : (flags & 4) != 0 ? List.of(back)
        : (flags & 2) != 0 ? List.of(guide, chart) : (flags & 1) != 0 ? List.of(guide, map, resume)
            : List.of(guide, map)) {
      button.draw(events, dt, x, y);
      for (int i = 0; i < events.size(); ++i) {
        var event = events.get(i);
        if (!event.isConsumed() || (result & (1L << indices[i])) != 0) continue;
        result |= 1L << indices[i];
        if (event.isLMBDownEvent()) result ^= button.action;
        consumed++;
      }
    }
    return result;
  }

  public static void main(String[] args) throws Exception {
    Object token = new Object();
    try (var layer = LegacyLayer.open(3, Integer.parseInt(args[0]))) {
      GLContext.useContext(token, false);
      try {
        glDisable(GL_DITHER);
        var display = new FlightLayer();
        System.err.println("Legacy display ready on " + glGetString(GL_RENDERER));
        layer.run(display);
        System.err.println("Legacy input consumed=" + display.consumed);
      } finally {
        GLContext.useContext(null);
        java.lang.ref.Reference.reachabilityFence(token);
      }
    }
  }
}
