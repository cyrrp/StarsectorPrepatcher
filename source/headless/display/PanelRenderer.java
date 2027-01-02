import static org.lwjgl.opengl.GL11.*;

import com.fs.graphics.Sprite;
import com.fs.graphics.Texture;
import com.fs.graphics.TextureLoader;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.input.InputEventAPI;
import com.starsector.prepatcher.headless.client.MissionProtocol;
import com.starsector.prepatcher.headless.core.PanelOp;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import javax.imageio.ImageIO;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL33;

/** Play the stock panel's drawing commands with this display's textures and GL state. */
final class PanelRenderer {
  private static final PanelOp[] ops = PanelOp.values();
  private final HashMap<String, Texture> textures = new HashMap<>();
  private final TextureLoader loader = new TextureLoader();
  private final IntBuffer integers = BufferUtils.createIntBuffer(4);
  private final FloatBuffer floats = BufferUtils.createFloatBuffer(16);
  private final DoubleBuffer doubles = BufferUtils.createDoubleBuffer(16);
  private IntBuffer ids = BufferUtils.createIntBuffer(256);
  private final ArrayList<Integer> transientTextures = new ArrayList<>();

  // Texture objects are cached across frames, independently of the GL attribute stack.
  private final HashMap<Long, FloatBuffer> restore = new HashMap<>();
  private final ArrayList<FloatBuffer> samplerValues = new ArrayList<>();

  private final int units = glGetInteger(GL13.GL_MAX_TEXTURE_UNITS);
  private final PanelInput input = new PanelInput();
  // Reserve the outer GL_ALL_ATTRIB_BITS save.
  final int attributeLimit = glGetInteger(GL_MAX_ATTRIB_STACK_DEPTH) - 1;
  private int attributeDepth;
  private int previousFlags = -1, pointerX, pointerY;
  private float lastX, lastY, lastSpan;

  @SuppressWarnings("restricted") // Built alongside display.jar and staged in this JVM's private working directory.
  PanelRenderer() throws ReflectiveOperationException {
    System.load(Path.of(System.mapLibraryName("panel-gl")).toAbsolutePath().toString());
  }

  private ByteBuffer input(ByteBuffer frame, List<InputEventAPI> events) {
    int x = input.x(), y = input.y();
    int flags = frame.getInt(32);
    boolean flight = (flags & 512) != 0;
    float cx = frame.getFloat(48), cy = frame.getFloat(52), span = frame.getFloat(56);
    int sector = (flags & 128) == 0 && span > 0 ? flags & MissionProtocol.SECTOR_VIEW : 0;
    boolean view = flight || sector != 0;
    int state = (flags & (128 | 512)) | sector;
    if (events.isEmpty() && (flags & 16) == 0 && state == previousFlags && x == pointerX && y == pointerY
        && (!view || cx == lastX && cy == lastY && span == lastSpan)) return null;
    previousFlags = state;
    pointerX = x;
    pointerY = y;
    int type = flight ? MissionProtocol.CAMPAIGN_FLIGHT : MissionProtocol.CAMPAIGN_INPUT;
    var packet = MissionProtocol.packet(type, (view ? 24 : 12) + events.size() * 24)
        .putInt((flags & (16 | 128)) | sector).putInt(x).putInt(y);
    if (view) packet.putFloat(lastX = cx).putFloat(lastY = cy).putFloat(lastSpan = span);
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

  private void popAttributes() {
    if (attributeDepth == 0) return;
    glPopAttrib();
    attributeDepth--;
  }

  ByteBuffer events(ByteBuffer frame, int width, int height) throws ReflectiveOperationException {
    if (frame.getInt(0) != 0x31434c46) throw new IllegalArgumentException("Expected FLC1");
    return input(frame, input.read(frame, width, height));
  }

  ByteBuffer draw(ByteBuffer frame, int width, int height) throws ReflectiveOperationException, java.io.IOException {
    var reply = events(frame, width, height);
    int flags = frame.getInt(32);
    int bytes = (flags & 512) != 0 ? frame.getInt() : frame.remaining();
    var commands = frame.slice(frame.position(), bytes).order(frame.order());
    if (commands.getInt(4) != width || commands.getInt(8) != height)
      throw new IllegalArgumentException("Unexpected RC10 panel dimensions");
    // PanelState starts afresh on each frame. Keep the display in sync even
    // when a plugin leaves a test enabled or changes a secondary texture matrix.
    glPushAttrib(GL_ALL_ATTRIB_BITS);
    glPushClientAttrib(GL_CLIENT_PIXEL_STORE_BIT);
    glMatrixMode(GL_TEXTURE);
    for (int unit = units - 1; unit >= 0; unit--) {
      GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
      glLoadIdentity();
    }
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    glOrtho(0, width, 0, height, -4000, 4000);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    glEnable(GL_TEXTURE_2D);
    glColor4f(1, 1, 1, 1);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glTranslatef(.01f, .01f, 0);
    try {
      render(commands);
    } finally {
      for (int id : transientTextures) glDeleteTextures(id);
      transientTextures.clear();
      while (attributeDepth > 0) popAttributes();
      restore.forEach((key, value) -> {
        glBindTexture(GL_TEXTURE_2D, (int) (key >>> 32));
        glTexParameter(GL_TEXTURE_2D, key.intValue(), value);
      });
      restore.clear();
      glPopClientAttrib();
      glPopAttrib();
    }
    GLListManager.nextFrame();
    return reply;
  }

  private DoubleBuffer doubles(ByteBuffer b, int count) {
    doubles.clear();
    for (int i = 0; i < count; i++) doubles.put(b.getDouble());
    return doubles.flip();
  }

  private FloatBuffer floats(ByteBuffer b, int count) {
    floats.clear();
    for (int i = 0; i < count; i++) floats.put(b.getFloat());
    return floats.flip();
  }

  private IntBuffer ints(ByteBuffer b, int count) {
    integers.clear();
    for (int i = 0; i < count; i++) integers.put(b.getInt());
    return integers.flip();
  }

  private static ByteBuffer components(ByteBuffer b) {
    int bytes = b.getInt();
    if (bytes == -1) return null; // glBitmap with no image, only a raster displacement
    var values = b.slice(b.position(), bytes).order(b.order());
    b.position(b.position() + bytes);
    return values;
  }

  private static void pointer(ByteBuffer b, int array) {
    int type = b.getInt();
    if (type == 0) {
      glDisableClientState(array);
      return;
    }
    int size = b.getInt();
    var values = components(b);
    glEnableClientState(array);
    switch (array) {
      case GL_VERTEX_ARRAY -> glVertexPointer(size, type, 0, values);
      case GL_COLOR_ARRAY -> glColorPointer(size, type, 0, values);
      case GL_TEXTURE_COORD_ARRAY -> glTexCoordPointer(size, type, 0, values);
      case GL_NORMAL_ARRAY -> glNormalPointer(type, 0, values);
      case GL_EDGE_FLAG_ARRAY -> glEdgeFlagPointer(0, values);
    }
  }

  private static void arrays(ByteBuffer b) {
    int mode = b.getInt(), count = b.getInt();
    glPushClientAttrib(GL_CLIENT_VERTEX_ARRAY_BIT);
    try {
      pointer(b, GL_VERTEX_ARRAY);
      pointer(b, GL_COLOR_ARRAY);
      pointer(b, GL_TEXTURE_COORD_ARRAY);
      pointer(b, GL_NORMAL_ARRAY);
      pointer(b, GL_EDGE_FLAG_ARRAY);
      int indexType = b.getInt();
      if (indexType == 0) glDrawArrays(mode, 0, count);
      else {
        if (b.getInt() != 1) throw new IllegalArgumentException("Invalid index width");
        glDrawElements(mode, count, indexType, components(b));
      }
    } finally {
      glPopClientAttrib();
    }
  }

  private static void upload(ByteBuffer data) {
    int w = data.getInt(), h = data.getInt();
    if (w == 0 && h == 0) return;
    int size = Math.multiplyExact(Math.multiplyExact(w, h), 4);
    glPushClientAttrib(GL_CLIENT_PIXEL_STORE_BIT);
    try {
      glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
      glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
      glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
      glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
      glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, data.slice(data.position(), size));
      data.position(data.position() + size);
    } finally {
      glPopClientAttrib();
    }
  }

  private void render(ByteBuffer data) throws java.io.IOException {
    var commands = data.duplicate().order(data.order());
    commands.limit(data.getInt());
    commands.position(12);
    data.position(commands.limit());
    // Texture names are local to this packet, even when a previous image is cached.
    BufferUtils.zeroBuffer(ids);
    while (data.hasRemaining()) {
      int id = data.getInt(), n = data.getInt();
      if (id <= 0) throw new IllegalArgumentException("Invalid panel texture name");
      if (id >= ids.capacity()) ids = BufferUtils.createIntBuffer(Math.multiplyExact(id, 2)).put(ids.clear()).clear();
      int length = n < 0 ? ~n : n;
      int texture;
      if (length == 0) {
        texture = glGenTextures();
        transientTextures.add(texture);
      } else {
        String name = StandardCharsets.UTF_8.decode(data.slice(data.position(), length)).toString();
        data.position(data.position() + length);
        Texture file = textures.get(name);
        if (file == null) {
          file = load(name);
          if (file == null) throw new IllegalStateException("Missing RC10 UI texture " + name);
          textures.put(name, file);
        }
        texture = file.getTextureID();
      }
      ids.put(id, texture);
      if (length == 0 || n < 0) glBindTexture(GL_TEXTURE_2D, texture);
      if (n < 0) {
        int count = data.getInt();
        if (count < 1) throw new IllegalArgumentException("Invalid sampler parameter count");
        for (int i = 0; i < count; ++i) parameter(ops[Byte.toUnsignedInt(data.get())], GL_TEXTURE_2D, data);
      }
      if (length == 0) upload(data);
    }
    // Loading an image may leave its texture bound. Start from the same state as the owner.
    GL13.glActiveTexture(GL13.GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, 0);
    glScissor(0, 0, commands.getInt(4), commands.getInt(8));
    ByteBuffer b = commands;
    while (b.hasRemaining()) {
      int next = play(b, b.position(), b.limit(), ids);
      if (next < 0) throw new IllegalArgumentException("Invalid scalar panel command");
      b.position(next);
      if (!b.hasRemaining()) return;
      command(ops[Byte.toUnsignedInt(b.get())], b);
    }
  }

  // Both the single mapped packet and a reassembled packet are direct buffers.
  private static native int play(ByteBuffer commands, int start, int limit, IntBuffer textures);

  private void parameter(PanelOp op, int target, ByteBuffer b) {
    int name = b.getInt();
    if (target == GL_TEXTURE_2D) {
      int id = glGetInteger(GL_TEXTURE_BINDING_2D);
      if (id > 0 && !transientTextures.contains(id)) {
        int parameter = name >= GL33.GL_TEXTURE_SWIZZLE_R && name <= GL33.GL_TEXTURE_SWIZZLE_A
            ? GL33.GL_TEXTURE_SWIZZLE_RGBA : name;
        long key = ((long) id << 32) | Integer.toUnsignedLong(parameter);
        restore.computeIfAbsent(key, k -> {
          if (samplerValues.size() == restore.size()) samplerValues.add(BufferUtils.createFloatBuffer(4));
          var saved = samplerValues.get(restore.size());
          glGetTexParameter(target, parameter, saved);
          return saved;
        });
      }
    }
    switch (op) {
      case glTexParameteri -> glTexParameteri(target, name, b.getInt());
      case glTexParameterf -> glTexParameterf(target, name, b.getFloat());
      case glTexParameterfv -> glTexParameter(target, name, floats(b, 4));
      case glTexParameteriv -> glTexParameter(target, name, ints(b, 4));
      default -> throw new IllegalArgumentException("Invalid sampler parameter");
    }
  }

  private void command(PanelOp op, ByteBuffer b) {
    switch (op) {
      case drawArrays -> arrays(b);
      case upload -> upload(b);
      case glPushAttrib -> {
        int mask = b.getInt();
        if (attributeDepth < attributeLimit) {
          glPushAttrib(mask);
          attributeDepth++;
        }
      }
      case glPopAttrib -> popAttributes();
      case glMaterialfv -> glMaterial(b.getInt(), b.getInt(), floats(b, 4));
      case glMaterialiv -> glMaterial(b.getInt(), b.getInt(), ints(b, 4));
      case glLightfv -> glLight(b.getInt(), b.getInt(), floats(b, 4));
      case glLightiv -> glLight(b.getInt(), b.getInt(), ints(b, 4));
      case glLightModelfv -> glLightModel(b.getInt(), floats(b, 4));
      case glLightModeliv -> glLightModel(b.getInt(), ints(b, 4));
      case glFogfv -> glFog(b.getInt(), floats(b, 4));
      case glFogiv -> glFog(b.getInt(), ints(b, 4));
      case glTexGenfv -> glTexGen(b.getInt(), b.getInt(), floats(b, 4));
      case glTexGendv -> glTexGen(b.getInt(), b.getInt(), doubles(b, 4));
      case glTexGeniv -> glTexGen(b.getInt(), b.getInt(), ints(b, 4));
      case glTexParameteri, glTexParameterf, glTexParameterfv, glTexParameteriv -> parameter(op, b.getInt(), b);
      case glTexEnvfv -> glTexEnv(b.getInt(), b.getInt(), floats(b, 4));
      case glTexEnviv -> glTexEnv(b.getInt(), b.getInt(), ints(b, 4));
      case glLoadMatrixfv -> glLoadMatrix(floats(b, 16));
      case glLoadMatrixdv -> glLoadMatrix(doubles(b, 16));
      case glMultMatrixfv -> glMultMatrix(floats(b, 16));
      case glMultMatrixdv -> glMultMatrix(doubles(b, 16));
      case glClipPlanedv -> glClipPlane(b.getInt(), doubles(b, 4));
      case glPolygonStipple -> glPolygonStipple(components(b));
      case glBitmap -> glBitmap(b.getInt(), b.getInt(), b.getFloat(), b.getFloat(), b.getFloat(),
          b.getFloat(), components(b));
      case glDrawPixelsBytes -> glDrawPixels(b.getInt(), b.getInt(), b.getInt(), b.getInt(), components(b));
      case glDrawPixelsShorts -> glDrawPixels(b.getInt(), b.getInt(), b.getInt(), b.getInt(),
          components(b).asShortBuffer());
      case glDrawPixelsInts -> glDrawPixels(b.getInt(), b.getInt(), b.getInt(), b.getInt(),
          components(b).asIntBuffer());
      case glPixelMapfv -> glPixelMap(b.getInt(), components(b).asFloatBuffer());
      case glPixelMapuiv -> glPixelMapu(b.getInt(), components(b).asIntBuffer());
      case glPixelMapusv -> glPixelMapu(b.getInt(), components(b).asShortBuffer());
      case glMap1f -> glMap1f(b.getInt(), b.getFloat(), b.getFloat(), b.getInt(), b.getInt(),
          components(b).asFloatBuffer());
      case glMap1d -> glMap1d(b.getInt(), b.getDouble(), b.getDouble(), b.getInt(), b.getInt(),
          components(b).asDoubleBuffer());
      case glMap2f -> glMap2f(b.getInt(), b.getFloat(), b.getFloat(), b.getInt(), b.getInt(),
          b.getFloat(), b.getFloat(), b.getInt(), b.getInt(), components(b).asFloatBuffer());
      case glMap2d -> glMap2d(b.getInt(), b.getDouble(), b.getDouble(), b.getInt(), b.getInt(),
          b.getDouble(), b.getDouble(), b.getInt(), b.getInt(), components(b).asDoubleBuffer());
      case glActiveTexture -> GL13.glActiveTexture(b.getInt());
      case glMultiTexCoord1f -> GL13.glMultiTexCoord1f(b.getInt(), b.getFloat());
      case glMultiTexCoord1d -> GL13.glMultiTexCoord1d(b.getInt(), b.getDouble());
      case glMultiTexCoord2f -> GL13.glMultiTexCoord2f(b.getInt(), b.getFloat(), b.getFloat());
      case glMultiTexCoord2d -> GL13.glMultiTexCoord2d(b.getInt(), b.getDouble(), b.getDouble());
      case glMultiTexCoord3f -> GL13.glMultiTexCoord3f(b.getInt(), b.getFloat(), b.getFloat(), b.getFloat());
      case glMultiTexCoord3d -> GL13.glMultiTexCoord3d(b.getInt(), b.getDouble(), b.getDouble(), b.getDouble());
      case glMultiTexCoord4f ->
          GL13.glMultiTexCoord4f(b.getInt(), b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
      case glMultiTexCoord4d ->
          GL13.glMultiTexCoord4d(b.getInt(), b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
      case glBlendEquation -> GL14.glBlendEquation(b.getInt());
      case glBlendColor -> GL14.glBlendColor(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
      case glBlendFuncSeparate -> GL14.glBlendFuncSeparate(b.getInt(), b.getInt(), b.getInt(), b.getInt());
      case glBlendEquationSeparate -> GL20.glBlendEquationSeparate(b.getInt(), b.getInt());
      case glStencilFuncSeparate -> GL20.glStencilFuncSeparate(b.getInt(), b.getInt(), b.getInt(), b.getInt());
      case glStencilMaskSeparate -> GL20.glStencilMaskSeparate(b.getInt(), b.getInt());
      case glStencilOpSeparate -> GL20.glStencilOpSeparate(b.getInt(), b.getInt(), b.getInt(), b.getInt());
      default -> throw new IllegalStateException("Unhandled panel command " + op);
    }
  }
}
