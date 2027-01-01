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
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import javax.imageio.ImageIO;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;

/** Play the stock panel's drawing commands with this display's textures and GL state. */
final class PanelRenderer {
  private static final PanelOp[] ops = PanelOp.values();
  private final HashMap<String, Texture> textures = new HashMap<>();
  private final TextureLoader loader = new TextureLoader();
  private final IntBuffer viewport = BufferUtils.createIntBuffer(16);
  private final IntBuffer integers = BufferUtils.createIntBuffer(4);
  private final FloatBuffer floats = BufferUtils.createFloatBuffer(16);
  private final DoubleBuffer doubles = BufferUtils.createDoubleBuffer(16);
  private int[] ids = new int[256];
  private final ArrayList<Integer> transientTextures = new ArrayList<>();

  private final int units = glGetInteger(GL13.GL_MAX_TEXTURE_UNITS);
  private final PanelInput input = new PanelInput();
  // Reserve the outer GL_ALL_ATTRIB_BITS save. A failed push must never leave
  // its paired pop free to remove the display's protection.
  private final int attributeLimit = glGetInteger(GL_MAX_ATTRIB_STACK_DEPTH) - 1;
  private int attributeDepth;
  private int previousFlags = -1, pointerX, pointerY;
  private float lastX, lastY, lastSpan;

  PanelRenderer() throws ReflectiveOperationException {}

  private ByteBuffer input(ByteBuffer frame, List<InputEventAPI> events) {
    int x = input.x(), y = input.y();
    int flags = frame.getInt(32);
    boolean flight = (flags & 512) != 0;
    float cx = frame.getFloat(12), cy = frame.getFloat(16), span = frame.getFloat(20);
    int state = flags & (128 | 512);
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

  private void popAttributes() {
    if (attributeDepth > 0 && --attributeDepth < attributeLimit) glPopAttrib();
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
    while (data.hasRemaining()) {
      int id = data.getInt(), n = data.getInt();
      if (id >= ids.length) ids = Arrays.copyOf(ids, id * 2);
      if (n < 0) {
        int texture = glGenTextures();
        transientTextures.add(texture);
        ids[id] = texture;
        glBindTexture(GL_TEXTURE_2D, texture);
        for (int i = 0; i < ~n; ++i) glTexParameteri(GL_TEXTURE_2D, data.getInt(), data.getInt());
        upload(data);
        continue;
      }
      String name = StandardCharsets.UTF_8.decode(data.slice(data.position(), n)).toString();
      data.position(data.position() + n);
      Texture texture = textures.get(name);
      if (texture == null) {
        texture = load(name);
        if (texture == null) throw new IllegalStateException("Missing RC10 UI texture " + name);
        textures.put(name, texture);
      }
      ids[id] = texture.getTextureID();
    }
    // Loading an image may leave its texture bound. Start from the same state as the owner.
    GL13.glActiveTexture(GL13.GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, 0);
    glScissor(0, 0, commands.getInt(4), commands.getInt(8));
    ByteBuffer b = commands;
    while (b.hasRemaining()) {
      var op = ops[Byte.toUnsignedInt(b.get())];
      switch (op) {
        case view, screen -> {
          // RC10 selects the hidden display dimensions. Keep the active panel's framebuffer viewport.
          glGetInteger(GL_VIEWPORT, viewport);
          if (op == PanelOp.screen) com.fs.graphics.util.B.o00000(b.getFloat(), b.getFloat(), b.getFloat());
          else com.fs.graphics.util.B.o00000(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
          attributeDepth++;
          glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
        }
        case drawArrays -> arrays(b);
        case upload -> upload(b);
        case glBegin -> glBegin(b.getInt());
        case glEnd -> glEnd();
        case glColorMask -> glColorMask(b.get() != 0, b.get() != 0, b.get() != 0, b.get() != 0);
        case glEnable -> glEnable(b.getInt());
        case glDisable -> glDisable(b.getInt());
        case glPushAttrib -> {
          int mask = b.getInt();
          if (attributeDepth++ < attributeLimit) glPushAttrib(mask);
        }
        case glPopAttrib -> popAttributes();
        case glColor3b -> glColor3b(b.get(), b.get(), b.get());
        case glColor3ub -> glColor3ub(b.get(), b.get(), b.get());
        case glColor3f -> glColor3f(b.getFloat(), b.getFloat(), b.getFloat());
        case glColor3d -> glColor3d(b.getDouble(), b.getDouble(), b.getDouble());
        case glColor4b -> glColor4b(b.get(), b.get(), b.get(), b.get());
        case glColor4ub -> glColor4ub(b.get(), b.get(), b.get(), b.get());
        case glColor4f -> glColor4f(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glColor4d -> glColor4d(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
        case glNormal3b -> glNormal3b(b.get(), b.get(), b.get());
        case glNormal3i -> glNormal3i(b.getInt(), b.getInt(), b.getInt());
        case glNormal3f -> glNormal3f(b.getFloat(), b.getFloat(), b.getFloat());
        case glNormal3d -> glNormal3d(b.getDouble(), b.getDouble(), b.getDouble());
        case glColorMaterial -> glColorMaterial(b.getInt(), b.getInt());
        case glMaterialf -> glMaterialf(b.getInt(), b.getInt(), b.getFloat());
        case glMateriali -> glMateriali(b.getInt(), b.getInt(), b.getInt());
        case glMaterialfv -> glMaterial(b.getInt(), b.getInt(), floats(b, 4));
        case glMaterialiv -> glMaterial(b.getInt(), b.getInt(), ints(b, 4));
        case glLightf -> glLightf(b.getInt(), b.getInt(), b.getFloat());
        case glLighti -> glLighti(b.getInt(), b.getInt(), b.getInt());
        case glLightfv -> glLight(b.getInt(), b.getInt(), floats(b, 4));
        case glLightiv -> glLight(b.getInt(), b.getInt(), ints(b, 4));
        case glLightModelf -> glLightModelf(b.getInt(), b.getFloat());
        case glLightModeli -> glLightModeli(b.getInt(), b.getInt());
        case glLightModelfv -> glLightModel(b.getInt(), floats(b, 4));
        case glLightModeliv -> glLightModel(b.getInt(), ints(b, 4));
        case glFogf -> glFogf(b.getInt(), b.getFloat());
        case glFogi -> glFogi(b.getInt(), b.getInt());
        case glFogfv -> glFog(b.getInt(), floats(b, 4));
        case glFogiv -> glFog(b.getInt(), ints(b, 4));
        case glTexGenf -> glTexGenf(b.getInt(), b.getInt(), b.getFloat());
        case glTexGend -> glTexGend(b.getInt(), b.getInt(), b.getDouble());
        case glTexGeni -> glTexGeni(b.getInt(), b.getInt(), b.getInt());
        case glTexGenfv -> glTexGen(b.getInt(), b.getInt(), floats(b, 4));
        case glTexGendv -> glTexGen(b.getInt(), b.getInt(), doubles(b, 4));
        case glTexGeniv -> glTexGen(b.getInt(), b.getInt(), ints(b, 4));
        case glVertex2i -> glVertex2i(b.getInt(), b.getInt());
        case glVertex2f -> glVertex2f(b.getFloat(), b.getFloat());
        case glVertex2d -> glVertex2d(b.getDouble(), b.getDouble());
        case glVertex3i -> glVertex3i(b.getInt(), b.getInt(), b.getInt());
        case glVertex3f -> glVertex3f(b.getFloat(), b.getFloat(), b.getFloat());
        case glVertex3d -> glVertex3d(b.getDouble(), b.getDouble(), b.getDouble());
        case glVertex4i -> glVertex4i(b.getInt(), b.getInt(), b.getInt(), b.getInt());
        case glVertex4f -> glVertex4f(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glVertex4d -> glVertex4d(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
        case glRecti -> glRecti(b.getInt(), b.getInt(), b.getInt(), b.getInt());
        case glRectf -> glRectf(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glRectd -> glRectd(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
        case glTexCoord1f -> glTexCoord1f(b.getFloat());
        case glTexCoord1d -> glTexCoord1d(b.getDouble());
        case glTexCoord2f -> glTexCoord2f(b.getFloat(), b.getFloat());
        case glTexCoord2d -> glTexCoord2d(b.getDouble(), b.getDouble());
        case glTexCoord3f -> glTexCoord3f(b.getFloat(), b.getFloat(), b.getFloat());
        case glTexCoord3d -> glTexCoord3d(b.getDouble(), b.getDouble(), b.getDouble());
        case glTexCoord4f -> glTexCoord4f(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glTexCoord4d -> glTexCoord4d(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
        case glBindTexture -> glBindTexture(b.getInt(), ids[b.getInt()]);
        case glTexParameteri -> glTexParameteri(b.getInt(), b.getInt(), b.getInt());
        case glTexParameterf -> glTexParameterf(b.getInt(), b.getInt(), b.getFloat());
        case glTexEnvi -> glTexEnvi(b.getInt(), b.getInt(), b.getInt());
        case glTexEnvf -> glTexEnvf(b.getInt(), b.getInt(), b.getFloat());
        case glTexParameterfv -> glTexParameter(b.getInt(), b.getInt(), floats(b, 4));
        case glTexParameteriv -> glTexParameter(b.getInt(), b.getInt(), ints(b, 4));
        case glTexEnvfv -> glTexEnv(b.getInt(), b.getInt(), floats(b, 4));
        case glTexEnviv -> glTexEnv(b.getInt(), b.getInt(), ints(b, 4));
        case glMatrixMode -> glMatrixMode(b.getInt());
        case glLoadIdentity -> glLoadIdentity();
        case glPushMatrix -> glPushMatrix();
        case glPopMatrix -> glPopMatrix();
        case glLoadMatrixfv -> glLoadMatrix(floats(b, 16));
        case glLoadMatrixdv -> glLoadMatrix(doubles(b, 16));
        case glMultMatrixfv -> glMultMatrix(floats(b, 16));
        case glMultMatrixdv -> glMultMatrix(doubles(b, 16));
        case glTranslatef -> glTranslatef(b.getFloat(), b.getFloat(), b.getFloat());
        case glTranslated -> glTranslated(b.getDouble(), b.getDouble(), b.getDouble());
        case glRotatef -> glRotatef(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glRotated -> glRotated(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
        case glScalef -> glScalef(b.getFloat(), b.getFloat(), b.getFloat());
        case glScaled -> glScaled(b.getDouble(), b.getDouble(), b.getDouble());
        case glOrtho -> glOrtho(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
        case glFrustum ->
            glFrustum(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
        case glBlendFunc -> glBlendFunc(b.getInt(), b.getInt());
        case glHint -> glHint(b.getInt(), b.getInt());
        case glAlphaFunc -> glAlphaFunc(b.getInt(), b.getFloat());
        case glScissor -> glScissor(b.getInt(), b.getInt(), b.getInt(), b.getInt());
        case glViewport -> glViewport(b.getInt(), b.getInt(), b.getInt(), b.getInt());
        case glClear -> glClear(b.getInt());
        case glClearColor -> glClearColor(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glClearStencil -> glClearStencil(b.getInt());
        case glClearDepth -> glClearDepth(b.getDouble());
        case glStencilFunc -> glStencilFunc(b.getInt(), b.getInt(), b.getInt());
        case glStencilMask -> glStencilMask(b.getInt());
        case glStencilOp -> glStencilOp(b.getInt(), b.getInt(), b.getInt());
        case glDepthMask -> glDepthMask(b.get() != 0);
        case glDepthFunc -> glDepthFunc(b.getInt());
        case glDepthRange -> glDepthRange(b.getDouble(), b.getDouble());
        case glShadeModel -> glShadeModel(b.getInt());
        case glCullFace -> glCullFace(b.getInt());
        case glFrontFace -> glFrontFace(b.getInt());
        case glPolygonMode -> glPolygonMode(b.getInt(), b.getInt());
        case glPolygonOffset -> glPolygonOffset(b.getFloat(), b.getFloat());
        case glLineWidth -> glLineWidth(b.getFloat());
        case glLineStipple -> glLineStipple(b.getInt(), b.getShort());
        case glPointSize -> glPointSize(b.getFloat());
        case glLogicOp -> glLogicOp(b.getInt());
        case glEdgeFlag -> glEdgeFlag(b.get() != 0);
        case glClipPlanedv -> glClipPlane(b.getInt(), doubles(b, 4));
        case glPixelStorei -> glPixelStorei(b.getInt(), b.getInt());
        case glPixelStoref -> glPixelStoref(b.getInt(), b.getFloat());
        case glPixelTransferi -> glPixelTransferi(b.getInt(), b.getInt());
        case glPixelTransferf -> glPixelTransferf(b.getInt(), b.getFloat());
        case glPixelZoom -> glPixelZoom(b.getFloat(), b.getFloat());
        case glRasterPos2i -> glRasterPos2i(b.getInt(), b.getInt());
        case glRasterPos2f -> glRasterPos2f(b.getFloat(), b.getFloat());
        case glRasterPos2d -> glRasterPos2d(b.getDouble(), b.getDouble());
        case glRasterPos3i -> glRasterPos3i(b.getInt(), b.getInt(), b.getInt());
        case glRasterPos3f -> glRasterPos3f(b.getFloat(), b.getFloat(), b.getFloat());
        case glRasterPos3d -> glRasterPos3d(b.getDouble(), b.getDouble(), b.getDouble());
        case glRasterPos4i -> glRasterPos4i(b.getInt(), b.getInt(), b.getInt(), b.getInt());
        case glRasterPos4f -> glRasterPos4f(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat());
        case glRasterPos4d -> glRasterPos4d(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble());
        case glCopyPixels -> glCopyPixels(b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt());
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
        case glMapGrid1f -> glMapGrid1f(b.getInt(), b.getFloat(), b.getFloat());
        case glMapGrid1d -> glMapGrid1d(b.getInt(), b.getDouble(), b.getDouble());
        case glMapGrid2f -> glMapGrid2f(b.getInt(), b.getFloat(), b.getFloat(), b.getInt(), b.getFloat(),
            b.getFloat());
        case glMapGrid2d -> glMapGrid2d(b.getInt(), b.getDouble(), b.getDouble(), b.getInt(),
            b.getDouble(), b.getDouble());
        case glEvalPoint1 -> glEvalPoint1(b.getInt());
        case glEvalPoint2 -> glEvalPoint2(b.getInt(), b.getInt());
        case glEvalCoord1f -> glEvalCoord1f(b.getFloat());
        case glEvalCoord1d -> glEvalCoord1d(b.getDouble());
        case glEvalCoord2f -> glEvalCoord2f(b.getFloat(), b.getFloat());
        case glEvalCoord2d -> glEvalCoord2d(b.getDouble(), b.getDouble());
        case glEvalMesh1 -> glEvalMesh1(b.getInt(), b.getInt(), b.getInt());
        case glEvalMesh2 -> glEvalMesh2(b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt());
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
      }
    }
  }
}
