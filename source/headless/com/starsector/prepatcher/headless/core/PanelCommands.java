package com.starsector.prepatcher.headless.core;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;

import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.HashMap;

/** Capture the UI pass on the campaign thread. All device work belongs to the display process. */
public final class PanelCommands extends DrawPass {
  private static int textureUnits = 2, attributeLimit;

  public static int attributeLimit() { return attributeLimit; }

  // Zero preserves the unbounded owner used by journals without a display limit.
  public static void attributeLimit(int limit) {
    if (limit < 0) throw new IllegalArgumentException("Invalid display attribute limit");
    attributeLimit = limit;
  }

  public static int textureUnits() { return textureUnits; }

  public static void textureUnits(int units) {
    if (units < 1) throw new IllegalArgumentException("Invalid display texture units");
    textureUnits = units;
  }

  public int texture(int id) {
    if (id > 0) {
      var image = PanelImage.get(id);
      boolean memory = ShipMaterials.resource(id) == null;
      state.missingTexture(memory && (image == null || image.rgba() == null));
      if (memory && image == null) {
        unsupported("glBindTexture without a source image");
        return 0;
      }
      if (!textures.get(id)) {
        textures.set(id);
        if (image != null) initial.put(id, image);
      }
    } else state.missingTexture(false);
    return id;
  }

  private static ByteBuffer range(ByteBuffer out, Buffer data, long bytes) {
    var source = MemorySegment.ofBuffer(data);
    if (bytes < 0 || bytes > source.byteSize()) throw new IllegalArgumentException("Invalid panel buffer range");
    if (bytes > out.remaining() - 4L) out = ((PanelCommands) current()).reserve(Math.toIntExact(bytes + 4));
    out.putInt((int) bytes);
    MemorySegment.copy(source, 0, MemorySegment.ofBuffer(out), 0, bytes);
    return out.position(out.position() + (int) bytes);
  }

  public static ByteBuffer points(ByteBuffer out, Buffer data, int target,
      int uStride, int uOrder, int vStride, int vOrder) {
    int dimensions = switch (target) {
      case GL_MAP1_INDEX, GL_MAP2_INDEX, GL_MAP1_TEXTURE_COORD_1, GL_MAP2_TEXTURE_COORD_1 -> 1;
      case GL_MAP1_TEXTURE_COORD_2, GL_MAP2_TEXTURE_COORD_2 -> 2;
      case GL_MAP1_NORMAL, GL_MAP2_NORMAL, GL_MAP1_VERTEX_3, GL_MAP2_VERTEX_3,
           GL_MAP1_TEXTURE_COORD_3, GL_MAP2_TEXTURE_COORD_3 -> 3;
      default -> 4;
    };
    long count = (uOrder - 1L) * uStride + (vOrder - 1L) * vStride + dimensions;
    return range(out, data, count * (data instanceof DoubleBuffer ? 8 : 4));
  }

  private static int pixelBits(int format, int type) {
    int components = switch (format) {
      case GL_RGBA, GL_BGRA, org.lwjgl.opengl.EXTAbgr.GL_ABGR_EXT -> 4;
      case GL_RGB, GL_BGR -> 3;
      case GL_LUMINANCE_ALPHA, org.lwjgl.opengl.GL30.GL_RG -> 2;
      default -> 1;
    };
    return switch (type) {
      case GL_BITMAP -> 1;
      case GL_BYTE, GL_UNSIGNED_BYTE -> components * 8;
      case GL_SHORT, GL_UNSIGNED_SHORT, org.lwjgl.opengl.GL30.GL_HALF_FLOAT -> components * 16;
      case GL_INT, GL_UNSIGNED_INT, GL_FLOAT -> components * 32;
      case GL_UNSIGNED_BYTE_3_3_2, GL_UNSIGNED_BYTE_2_3_3_REV -> 8;
      case GL_UNSIGNED_SHORT_5_6_5, GL_UNSIGNED_SHORT_5_6_5_REV, GL_UNSIGNED_SHORT_4_4_4_4,
           GL_UNSIGNED_SHORT_4_4_4_4_REV, GL_UNSIGNED_SHORT_5_5_5_1, GL_UNSIGNED_SHORT_1_5_5_5_REV -> 16;
      case GL_UNSIGNED_INT_8_8_8_8, GL_UNSIGNED_INT_8_8_8_8_REV, GL_UNSIGNED_INT_10_10_10_2,
           GL_UNSIGNED_INT_2_10_10_10_REV -> 32;
      default -> 0;
    };
  }

  public static ByteBuffer pixels(ByteBuffer out, Buffer data, int width, int height, int format, int type) {
    // A zero-size glBitmap can move the raster position with a null source.
    if (width == 0 || height == 0) return out.putInt(data == null ? -1 : 0);
    int bits = pixelBits(format, type);
    if (bits == 0) return copy(out, data, -1);
    var client = current().arrays;
    int alignment = client.pixelStore(GL_UNPACK_ALIGNMENT);
    int length = client.pixelStore(GL_UNPACK_ROW_LENGTH);
    long stride = ((length == 0 ? width : (long) length) * bits + 7) / 8;
    stride = (stride + alignment - 1) & -alignment;
    long rows = height - 1L + client.pixelStore(GL_UNPACK_SKIP_ROWS);
    long last = width + (long) client.pixelStore(GL_UNPACK_SKIP_PIXELS);
    long bytes = rows * stride + (last * bits + 7) / 8;
    // LWJGL also checks the tightly packed extent when rows overlap. Preserve
    // complete elements for the ShortBuffer and IntBuffer entry points.
    long packed = ((long) width * bits + 7) / 8 * height;
    int element = data instanceof IntBuffer ? 4 : data instanceof ShortBuffer ? 2 : 1;
    return range(out, data, (Math.max(bytes, packed) + element - 1) & -element);
  }

  // Buffer arguments are live only until the caller reuses them. Preserve the source position.
  public static ByteBuffer copy(ByteBuffer out, Buffer data, int size) {
    if (size < 0) return range(out, data, MemorySegment.ofBuffer(data).byteSize());
    for (int i = data.position(), end = i + size; i < end; i++) {
      if (data instanceof FloatBuffer f) out.putFloat(f.get(i));
      else if (data instanceof DoubleBuffer d) out.putDouble(d.get(i));
      else out.putInt(((IntBuffer) data).get(i));
    }
    return out;
  }

  private final BitSet textures = new BitSet();
  private final HashMap<Integer, PanelImage> initial = new HashMap<>();
  private ByteBuffer commands = ByteBuffer.allocate(256 << 10).order(ByteOrder.LITTLE_ENDIAN);

  /** Reserve before writing. Retrying the render pass could advance game or mod state twice. */
  public ByteBuffer reserve(int bytes) {
    if (commands.remaining() < bytes) {
      int capacity = Math.max(Math.addExact(commands.position(), bytes), commands.capacity() + commands.capacity() / 2);
      commands = ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN).put(commands.flip());
    }
    return commands;
  }

  private final Method dim;
  private final Field alpha;
  private com.fs.graphics.Sprite cursor;

  public PanelCommands() throws ReflectiveOperationException {
    Class.forName("org.lwjgl.opengl.GL11", false, getClass().getClassLoader());
    Class.forName("com.fs.graphics.util.B", false, getClass().getClassLoader());
    Class.forName("com.fs.graphics.util.GLListManager", false, getClass().getClassLoader());
    HeadlessAgent.checkTransformations();
    PanelCalls.require();
    dim = CampaignState.class.getDeclaredMethod("dimBackground", float.class, float.class, float.class);
    dim.setAccessible(true);
    alpha = CampaignState.class.getDeclaredField("extraAlphaMult");
    alpha.setAccessible(true);
  }

  public ByteBuffer draw(CampaignState state, CampaignEngine engine) throws ReflectiveOperationException {
    var settings = com.fs.starfarer.api.Global.getSettings();
    return capture(() -> {
      engine.renderInScreenCoordsUnderUI();
      if (!state.isHideUI() || state.getDialogType() != null) {
        var panel = state.getScreenPanel();
        panel.bringToTop(state.getMessageDisplay());
        panel.render(1f);
        state.getOverlayPanelForCodex().render(1f);
      }
      engine.renderInScreenCoords();
      float brightness = state.getFader().getBrightness() * alpha.getFloat(state);
      if (brightness < 1f) dim.invoke(state, settings.getScreenWidth(), settings.getScreenHeight(), 1f - brightness);
      state.setSuppressFuelRangeRenderingOneFrame(false);
      if (PilotControls.activeWindow()) {
        if (cursor == null) cursor = CampaignCombat.pointer("green");
        cursor.render(PilotControls.x(), PilotControls.y() - cursor.getHeight());
      }
    });
  }

  ByteBuffer capture(Render<ReflectiveOperationException> render) throws ReflectiveOperationException {
    textures.clear();
    initial.clear();
    var settings = com.fs.starfarer.api.Global.getSettings();
    int width = (int) settings.getScreenWidth(), height = (int) settings.getScreenHeight();
    commands.clear().putInt(0).putInt(width).putInt(height);
    record(width, height, render);
    state.closeMatrices(this);
    // Include each initial binding, even if an earlier frame never reached the display.
    commands.putInt(0, commands.position());
    for (int id = textures.nextSetBit(1); id >= 0; id = textures.nextSetBit(id + 1)) {
      var image = initial.get(id);
      var file = ShipMaterials.resource(id);
      byte[] name = file == null ? null : file.getBytes(StandardCharsets.UTF_8);
      int n = name == null ? 0 : name.length;
      int count = image == null ? 0 : image.parameters().size();
      reserve(8 + n + (count > 0 ? 4 + 21 * count : 0) + (name == null ? image.size() : 0))
          .putInt(id).putInt(count > 0 ? ~n : n);
      if (name != null) commands.put(name);
      if (count > 0) {
        commands.putInt(count);
        image.parameters().forEach((key, value) -> value.write(commands, key));
      }
      if (name == null) image.write(commands);
    }
    return commands.flip();
  }
}
