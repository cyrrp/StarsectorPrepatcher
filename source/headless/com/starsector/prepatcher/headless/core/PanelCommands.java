package com.starsector.prepatcher.headless.core;

import static java.lang.constant.ConstantDescs.*;

import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import java.lang.classfile.*;
import java.lang.constant.*;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;

/** Capture the UI pass on the campaign thread. All device work belongs to the display process. */
public final class PanelCommands {
  private static final ThreadLocal<PanelCommands> pass = new ThreadLocal<>();
  private static final ClassDesc SELF = PanelCommands.class.describeConstable().orElseThrow();
  private static final ClassDesc BUFFER = ClassDesc.of("java.nio.ByteBuffer");
  private static volatile boolean installed, projections;

  public static ByteBuffer output() {
    var p = pass.get();
    return p == null ? null : p.commands;
  }

  public static void texture(int id) {
    if (id > 0) pass.get().textures.set(id);
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    boolean projection = "com/fs/graphics/util/B".equals(name);
    if (!projection && !"org/lwjgl/opengl/GL11".equals(name)) return null;
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var plan = new java.util.IdentityHashMap<MethodModel, PanelOp>();
    for (var op : PanelOp.values()) {
      if (projection != (op.projection != null)) continue;
      String methodName = projection ? op.projection : op.name();
      var method = model.methods().stream().filter(m -> m.methodName().equalsString(methodName)
          && m.methodType().equalsString(op.descriptor) && m.flags().has(AccessFlag.PUBLIC)
          && m.flags().has(AccessFlag.STATIC) && m.code().isPresent()).findFirst()
          .orElseThrow(() -> new IllegalStateException("Missing RC10 " + name + "." + methodName + op.descriptor));
      plan.put(method, op);
    }
    byte[] result = cf.transformClass(model, (b, e) -> {
      if (!(e instanceof MethodModel m) || !plan.containsKey(m)) {
        b.with(e);
        return;
      }
      var op = plan.get(m);
      b.transformMethod(m, MethodTransform.transformingCode(new CodeTransform() {
        public void atStart(CodeBuilder code) {
          code.invokestatic(SELF, "output", MethodTypeDesc.of(BUFFER)).dup().ifThenElse(Opcode.IFNONNULL, active -> {
            active.loadConstant(op.ordinal()).invokevirtual(BUFFER, "put", MethodTypeDesc.of(BUFFER, CD_byte));
            if (op == PanelOp.glBindTexture)
              active.iload(1).invokestatic(SELF, "texture", MethodTypeDesc.of(CD_void, CD_int));
            int i = 0;
            for (var type : m.methodTypeSymbol().parameterList()) {
              if (type.equals(CD_double))
                active.dload(i).invokevirtual(BUFFER, "putDouble", MethodTypeDesc.of(BUFFER, CD_double));
              else if (type.equals(CD_float))
                active.fload(i).invokevirtual(BUFFER, "putFloat", MethodTypeDesc.of(BUFFER, CD_float));
              else if (type.equals(CD_int))
                active.iload(i).invokevirtual(BUFFER, "putInt", MethodTypeDesc.of(BUFFER, CD_int));
              else active.iload(i).invokevirtual(BUFFER, "put", MethodTypeDesc.of(BUFFER, CD_byte));
              i += type.equals(CD_double) ? 2 : 1;
            }
            active.pop().return_();
          }, CodeBuilder::pop);
        }
        public void accept(CodeBuilder out, CodeElement element) { out.with(element); }
      }));
    });
    if (projection) projections = true;
    else installed = true;
    return result;
  }

  private final BitSet textures = new BitSet();
  // FLC1 header and events plus the CUI1 length and optional RPL1 field share the same slot.
  private static final int PANEL_BYTES = (4 << 20) - 48 - 56 * 20 - 4 - 8 - HudCommands.MAX_RIPPLES * 64;
  private final ByteBuffer commands = ByteBuffer.allocate(PANEL_BYTES).order(ByteOrder.LITTLE_ENDIAN);
  private final Method dim;
  private final Field alpha;

  public PanelCommands() throws ReflectiveOperationException {
    Class.forName("org.lwjgl.opengl.GL11", false, getClass().getClassLoader());
    Class.forName("com.fs.graphics.util.B", false, getClass().getClassLoader());
    HeadlessAgent.checkTransformations();
    if (!installed || !projections) throw new IllegalStateException("RC10 panel recorder not installed");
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
    commands.clear().putInt(0).putInt((int) settings.getScreenWidth()).putInt((int) settings.getScreenHeight());
    boolean previous = GLListManager.suspend;
    GLListManager.suspend = true;
    pass.set(this);
    try {
      render.draw();
    } finally {
      pass.remove();
      GLListManager.suspend = previous;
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
