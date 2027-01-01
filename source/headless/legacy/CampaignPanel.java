import static org.lwjgl.opengl.GL11.*;

import com.fs.graphics.Sprite;
import com.fs.graphics.Texture;
import com.fs.graphics.TextureLoader;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.input.InputEventAPI;
import com.starsector.prepatcher.headless.client.MissionProtocol;
import com.starsector.prepatcher.headless.core.PanelOp;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import javax.imageio.ImageIO;

/** Play the stock panel's drawing commands with this display's textures and GL state. */
final class CampaignPanel {
  private static final PanelOp[] ops = PanelOp.values();
  private final HashMap<String, Texture> textures = new HashMap<>();
  private final TextureLoader loader = new TextureLoader();
  private final java.nio.IntBuffer viewport = org.lwjgl.BufferUtils.createIntBuffer(16);
  private int[] ids = new int[256];

  private final PanelInput input = new PanelInput();
  private final Sprite cursor = new Sprite("graphics/cursors/cursor_green.png");
  private ByteBuffer reply;
  private int previousFlags = -1, pointerX, pointerY;
  private float lastX, lastY, lastSpan;

  CampaignPanel() throws ReflectiveOperationException {}

  ByteBuffer reply() { return reply; }

  private ByteBuffer input(ByteBuffer frame, List<InputEventAPI> events) {
    int x = input.x(), y = input.y();
    int flags = frame.getInt(32);
    boolean flight = (flags & 512) != 0;
    float cx = frame.getFloat(12), cy = frame.getFloat(16), span = frame.getFloat(20);
    int state = flags & (128 | 256 | 512 | 1024);
    if (events.isEmpty() && (flags & 16) == 0 && state == previousFlags && x == pointerX && y == pointerY
        && (!flight || cx == lastX && cy == lastY && span == lastSpan)) return null;
    previousFlags = state;
    pointerX = x;
    pointerY = y;
    int type = flight ? MissionProtocol.CAMPAIGN_FLIGHT : MissionProtocol.CAMPAIGN_INPUT;
    var packet = MissionProtocol.packet(type, (flight ? 24 : 12) + events.size() * 24)
        .putInt(flags & (16 | 128)).putInt(x).putInt(y);
    if (flight) packet.putFloat(lastX = cx).putFloat(lastY = cy).putFloat(lastSpan = span);
    for (var event : events) {
      int mods = (event.isShiftDown() ? 1 : 0) | (event.isCtrlDown() ? 2 : 0)
          | (event.isAltDown() ? 4 : 0) | (event.isDoubleClick() ? 8 : 0);
      packet.put((byte) event.getEventType().ordinal()).put((byte) mods).putChar(event.getEventChar())
          .putInt(event.getX()).putInt(event.getY()).putInt(event.getEventValue()).putInt(event.getDX()).putInt(event.getDY());
    }
    return packet.flip();
  }

  private Texture load(String name) throws java.io.IOException {
    if (name.startsWith("mods/")) {
      var path = Path.of("../..").resolve(name).normalize();
      if (!path.startsWith("../../mods")) throw new java.io.IOException("Invalid UI image path");
      var image = ImageIO.read(path.toFile());
      if (image == null) throw new java.io.IOException("Cannot read UI image " + name);
      return loader.Ò00000(name, image);
    }
    com.fs.starfarer.api.Global.getSettings().loadTexture(name);
    return new Sprite(name).getTexture();
  }

  long draw(ByteBuffer frame, int width, int height) throws ReflectiveOperationException, java.io.IOException {
    if (frame.getInt(0) != 0x31434c46) throw new IllegalArgumentException("Expected FLC1");
    var events = input.read(frame, width, height);
    int flags = frame.getInt(32);
    int bytes = (flags & 512) != 0 ? frame.getInt() : frame.remaining();
    var commands = frame.slice(frame.position(), bytes).order(frame.order());
    if (commands.getInt(4) != width || commands.getInt(8) != height)
      throw new IllegalArgumentException("Unexpected RC10 panel dimensions");
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    glOrtho(0, width, 0, height, -4000, 4000);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    glEnable(GL_TEXTURE_2D);
    glColor4f(1, 1, 1, 1);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glPushMatrix();
    glTranslatef(.01f, .01f, 0);
    render(commands);
    glPopMatrix();
    // In the title and combat the recorded commands already include RC10's cursor.
    if ((flags & 256) != 0) {
      cursor.setNormalBlend();
      cursor.render(input.x(), input.y() - cursor.getHeight());
    }
    GLListManager.nextFrame();
    reply = input(frame, events);
    return (1L << frame.getInt(36)) - 1;
  }

  private void render(ByteBuffer data) throws java.io.IOException {
    var commands = data.duplicate().order(data.order());
    commands.limit(data.getInt());
    commands.position(12);
    data.position(commands.limit());
    while (data.hasRemaining()) {
      int id = data.getInt(), n = data.getInt();
      String name = StandardCharsets.UTF_8.decode(data.slice(data.position(), n)).toString();
      data.position(data.position() + n);
      if (id >= ids.length) ids = Arrays.copyOf(ids, id * 2);
      Texture texture = textures.get(name);
      if (texture == null) {
        texture = load(name);
        if (texture == null) throw new IllegalStateException("Missing RC10 UI texture " + name);
        textures.put(name, texture);
      }
      ids[id] = texture.getTextureID();
    }
    ByteBuffer b = commands;
    while (b.hasRemaining()) {
      var op = ops[b.get()];
      switch (op) {
        case view, screen -> {
          // RC10 selects the hidden display dimensions. Keep the active panel's framebuffer viewport.
          glGetInteger(GL_VIEWPORT, viewport);
          if (op == PanelOp.screen) com.fs.graphics.util.B.o00000(b.getFloat(), b.getFloat(), b.getFloat());
          else com.fs.graphics.util.B.o00000(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
          glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
        }
        case popView -> com.fs.graphics.util.B.Õ00000();
        case glVertex3d -> glVertex3d(b.getDouble(), b.getDouble(), b.getDouble());
        case glColor3d -> glColor3d(b.getDouble(), b.getDouble(), b.getDouble());
        case glColor4f -> glColor4f(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glRectf -> glRectf(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glPushAttrib -> glPushAttrib(b.getInt());
        case glPopAttrib -> glPopAttrib();
        case glBegin -> glBegin(b.getInt());
        case glEnd -> glEnd();
        case glBindTexture -> glBindTexture(b.getInt(), ids[b.getInt()]);
        case glBlendFunc -> glBlendFunc(b.getInt(), b.getInt());
        case glColor4ub -> glColor4ub(b.get(), b.get(), b.get(), b.get());
        case glColorMask -> glColorMask(b.get() != 0, b.get() != 0, b.get() != 0, b.get() != 0);
        case glEnable -> glEnable(b.getInt());
        case glDisable -> glDisable(b.getInt());
        case glPushMatrix -> glPushMatrix();
        case glPopMatrix -> glPopMatrix();
        case glRotatef -> glRotatef(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glScalef -> glScalef(b.getFloat(), b.getFloat(), b.getFloat());
        case glTranslatef -> glTranslatef(b.getFloat(), b.getFloat(), b.getFloat());
        case glTexCoord2f -> glTexCoord2f(b.getFloat(), b.getFloat());
        case glVertex2f -> glVertex2f(b.getFloat(), b.getFloat());
        case glHint -> glHint(b.getInt(), b.getInt());
        case glLineWidth -> glLineWidth(b.getFloat());
        case glScissor -> glScissor(b.getInt(), b.getInt(), b.getInt(), b.getInt());
        case glAlphaFunc -> glAlphaFunc(b.getInt(), b.getFloat());
        case glStencilFunc -> glStencilFunc(b.getInt(), b.getInt(), b.getInt());
        case glStencilOp -> glStencilOp(b.getInt(), b.getInt(), b.getInt());
        case glTexParameteri -> glTexParameteri(b.getInt(), b.getInt(), b.getInt());
      }
    }
  }
}
