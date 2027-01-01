package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;

/** Capture the UI pass on the campaign thread. All device work belongs to the display process. */
public final class PanelCommands extends DrawPass {
  private static int textureUnits;

  public static int textureUnits() { return textureUnits; }

  public static void textureUnits(int units) {
    if (units < 1) throw new IllegalArgumentException("Invalid display texture units");
    textureUnits = units;
  }

  public int texture(int id) {
    boolean missing = id != 0 && ShipMaterials.resource(id) == null;
    state.missingTexture(missing);
    if (missing) {
      unsupported("glBindTexture without an RC10 image");
      return 0;
    }
    if (id > 0) textures.set(id);
    return id;
  }

  // Buffer arguments are live only until the caller reuses them. Preserve the source position.
  public static ByteBuffer copy(ByteBuffer out, Buffer data, int size) {
    if (size < 0) {
      var source = MemorySegment.ofBuffer(data);
      int bytes = Math.toIntExact(source.byteSize());
      out.putInt(bytes);
      if (bytes > out.remaining()) throw new BufferOverflowException();
      MemorySegment.copy(source, 0, MemorySegment.ofBuffer(out), 0, bytes);
      return out.position(out.position() + bytes);
    }
    for (int i = data.position(), end = i + size; i < end; i++) {
      if (data instanceof FloatBuffer f) out.putFloat(f.get(i));
      else if (data instanceof DoubleBuffer d) out.putDouble(d.get(i));
      else out.putInt(((IntBuffer) data).get(i));
    }
    return out;
  }

  private final BitSet textures = new BitSet();
  // FLC1 header and events plus the CUI1 length and optional RPL1 field share the same slot.
  private static final int PANEL_BYTES = (4 << 20) - 48 - 56 * 20 - 4 - 8 - HudCommands.MAX_RIPPLES * 64;
  public final ByteBuffer commands = ByteBuffer.allocate(PANEL_BYTES).order(ByteOrder.LITTLE_ENDIAN);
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

  @FunctionalInterface
  interface Render {
    void draw() throws ReflectiveOperationException;
  }

  ByteBuffer capture(Render render) throws ReflectiveOperationException {
    try {
      return record(render);
    } catch (java.nio.BufferOverflowException e) {
      throw new IllegalStateException("RC10 panel exceeds " + PANEL_BYTES + " bytes", e);
    }
  }

  private ByteBuffer record(Render render) throws ReflectiveOperationException {
    textures.clear();
    var settings = com.fs.starfarer.api.Global.getSettings();
    int width = (int) settings.getScreenWidth(), height = (int) settings.getScreenHeight();
    commands.clear().putInt(0).putInt(width).putInt(height);
    begin(width, height);
    try {
      render.draw();
    } finally {
      end();
    }
    // Each frame carries its own resource names. A slow display may skip any earlier frame.
    commands.putInt(0, commands.position());
    for (int id = textures.nextSetBit(1); id >= 0; id = textures.nextSetBit(id + 1)) {
      byte[] name = ShipMaterials.resource(id).getBytes(StandardCharsets.UTF_8);
      commands.putInt(id).putInt(name.length).put(name);
    }
    return commands.flip();
  }
}
