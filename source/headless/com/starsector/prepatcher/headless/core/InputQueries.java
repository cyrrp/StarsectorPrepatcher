package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.Arrays;

/** Logical device calls. Keep the original Keyboard name table. */
public final class InputQueries implements ClassFileTransformer {
  private static final byte[] PREFIX = "org/lwjgl/input/".getBytes(StandardCharsets.US_ASCII);
  static final String DISPLAY = "org/lwjgl/opengl/Display";
  private static final byte[] DISPLAY_MARKER = DISPLAY.getBytes(StandardCharsets.US_ASCII);
  private static final int CENTER_X = 512, CENTER_Y = 384, BUTTON_COUNT = 3;

  private static volatile IllegalStateException failure;

  private final ClassDesc provider;
  private final boolean fullGame;

  /** A null provider uses the neutral logical device. */
  public InputQueries(ClassDesc provider) {
    this(provider, false);
  }

  InputQueries(ClassDesc provider, boolean fullGame) {
    this.provider = provider;
    this.fullGame = fullGame;
  }

  public static void register(Instrumentation inst, ClassDesc provider) {
    inst.addTransformer(new InputQueries(provider), true);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    try {
      return apply(loader, name, input, provider, fullGame);
    } catch (RuntimeException | LinkageError error) {
      if (failure == null) failure = new IllegalStateException("Logical input unavailable in " + name, error);
      return null;
    }
  }

  public static void check() {
    if (failure != null) throw failure;
  }

  private static boolean contains(byte[] bytes, byte[] prefix) {
    int n = prefix.length;
    for (int p = 0; p <= bytes.length - n; p++) {
      if (bytes[p] == 'o' && Arrays.equals(bytes, p, p + n, prefix, 0, n)) return true;
    }
    return false;
  }

  private static boolean mentionsDisplay(byte[] input) {
    return contains(input, DISPLAY_MARKER);
  }

  /** Replace direct device polls with neutral input, or a host's static keyDown/buttonDown/x/y methods. */
  public static byte[] apply(ClassLoader loader, String name, byte[] input, ClassDesc provider) {
    return apply(loader, name, input, provider, false);
  }

  private static byte[] apply(ClassLoader loader, String name, byte[] input, ClassDesc provider, boolean fullGame) {
    if (fullGame && "org/lwjgl/input/Cursor".equals(name)) return cursor(input, provider);
    if (loader == null || name != null && name.startsWith("org/lwjgl/")) return null;
    boolean steering = fullGame && CampaignDevice.STATE.equals(name);
    boolean hover = fullGame && "com/fs/starfarer/campaign/F".equals(name);
    if (!steering && !hover && !contains(input, PREFIX) && !(fullGame && mentionsDisplay(input))) return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    if (model.thisClass().asInternalName().startsWith("org/lwjgl/")) return null;
    boolean transfer = model.thisClass().asInternalName().equals("com/fs/starfarer/combat/B")
        && ClassDesc.of(InputQueries.class.getPackageName(), "PilotControls").equals(provider);
    boolean room = fullGame && model.thisClass().asInternalName().equals("com/fs/starfarer/combat/new/floatsuper");
    int[] focus = {0}, fullscreen = {0}, projections = {0};
    boolean[] changed = {false};
    int[] centers = {0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeModel body)) {
        mb.with(element);
        return;
      }
      var method = body.parent().orElseThrow();
      boolean scroll = room && method.methodName().equalsString("handleScrollControls")
          && method.methodType().equalsString("()V");
      boolean shuttle = transfer && method.methodName().equalsString("o00000")
          && method.methodType().equalsString("(Lcom/fs/starfarer/combat/entities/Ship;"
              + "Lcom/fs/starfarer/combat/entities/Ship;Lorg/lwjgl/util/vector/Vector2f;)V");
      boolean picking = steering && method.methodName().equalsString("controlPlayerFleet")
              && method.methodType().equalsString("(" + CampaignDevice.EVENTS + "F)V")
          || hover && method.methodName().equalsString("o00000")
              && method.methodType().equalsString("(F" + CampaignDevice.EVENTS + ")V");
      mb.transformCode(body, (b, e) -> {
        if (picking && e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
            && i.owner().name().equalsString("com/fs/starfarer/campaign/CampaignEngine")
            && i.name().equalsString("getViewport")
            && i.type().equalsString("()Lcom/fs/starfarer/combat/CombatViewport;")) {
          b.invokestatic(provider, "sectorView", i.typeSymbol().insertParameterTypes(0, i.owner().asSymbol()));
          projections[0]++;
          return;
        }
        if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC) {
          if (fullGame && i.owner().name().equalsString(DISPLAY)
              && display(b, i.name().stringValue() + i.type().stringValue())) {
            changed[0] = true;
            return;
          }
          if (scroll && i.owner().name().equalsString(DISPLAY)
              && i.name().equalsString("isFullscreen") && i.type().equalsString("()Z")) {
            b.iconst_0(); // the client has a window, even while maximized
            fullscreen[0]++;
            return;
          }
          if (fullGame && i.owner().name().equalsString(DISPLAY) && i.type().equalsString("()Z")
              && (i.name().equalsString("isActive") || scroll && i.name().equalsString("isVisible"))) {
            b.invokestatic(provider, "activeWindow", i.typeSymbol());
            if (scroll) focus[0]++;
            changed[0] = true;
            return;
          }
          if (fullGame && i.owner().name().equalsString(MOUSE) && i.name().equalsString("setNativeCursor")
              && i.type().equalsString("(Lorg/lwjgl/input/Cursor;)Lorg/lwjgl/input/Cursor;")) {
            // No OS cursor is installed, so both this return value and getNativeCursor are null.
            b.invokestatic(provider, "selectCursor", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V")).aconst_null();
            changed[0] = true;
            return;
          }
          if (shuttle && i.owner().name().equalsString(MOUSE) && i.name().equalsString("setCursorPosition")
              && i.type().equalsString("(II)V")) {
            b.invokestatic(provider, "centerCursor", i.typeSymbol());
            centers[0]++;
            return;
          }
          if (poll(b, i, provider)) {
            changed[0] = true;
            return;
          }
        }
        b.with(e);
      });
    }));
    if (room && (focus[0] != 4 || fullscreen[0] != 2))
      throw new IllegalStateException("Expected four RC10 map focus checks and two fullscreen queries");
    if (transfer && centers[0] != 1) throw new IllegalStateException("Expected one RC10 transfer cursor move");
    if (projections[0] != (steering ? 3 : hover ? 1 : 0))
      throw new IllegalStateException("Unknown RC10 campaign pointer projection");
    return changed[0] || transfer || projections[0] != 0 ? out : null;
  }

  // Shader constructors also read these before the first draw. RC10 already uses pixels.
  public static boolean display(CodeBuilder b, String key) {
    switch (key) {
      case "getWidth()I", "getHeight()I" -> {
        var settings = ClassDesc.of("com.fs.starfarer.api.SettingsAPI");
        b.invokestatic(ClassDesc.of("com.fs.starfarer.api.Global"), "getSettings", MethodTypeDesc.of(settings))
            .invokeinterface(settings, key.equals("getWidth()I") ? "getScreenWidthPixels" : "getScreenHeightPixels",
                MethodTypeDesc.ofDescriptor("()F")).f2i();
      }
      case "getPixelScaleFactor()F" -> b.fconst_1(); // Settings dimensions already in pixels.
      default -> { return false; }
    }
    return true;
  }

  // Some mods create a transparent pointer unconditionally, even without cursor capabilities.
  // LWJGL's constructor and destroy() would open Display on the simulation thread.
  private static byte[] cursor(byte[] input, ClassDesc provider) {
    var cf = ClassFile.of();
    return cf.transformClass(cf.parse(input), ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeModel body)) {
        mb.with(element);
        return;
      }
      var method = body.parent().orElseThrow();
      switch (method.methodName().stringValue() + method.methodType().stringValue()) {
        case "<init>(IIIIILjava/nio/IntBuffer;Ljava/nio/IntBuffer;)V" ->
            mb.withCode(b -> b.aload(0).invokespecial(java.lang.constant.ConstantDescs.CD_Object, "<init>",
                java.lang.constant.ConstantDescs.MTD_void).aload(0).aload(6)
                .invokestatic(provider, "registerCursor", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/nio/IntBuffer;)V"))
                .return_());
        case "destroy()V" -> mb.withCode(b -> b.return_());
        case "getCapabilities()I", "getMaxCursorSize()I", "getMinCursorSize()I" -> mb.withCode(b -> b.iconst_0().ireturn());
        default -> mb.with(element);
      }
    }));
  }

  private static final String KEY = "org/lwjgl/input/Keyboard";
  private static final String MOUSE = "org/lwjgl/input/Mouse";

  private static boolean poll(CodeBuilder b, InvokeInstruction i, ClassDesc provider) {
    boolean key = i.owner().name().equalsString(KEY);
    if (!key && !i.owner().name().equalsString(MOUSE)) return false;
    switch ((key ? KEY : MOUSE) + i.name().stringValue() + i.type().stringValue()) {
      case KEY + "isKeyDown(I)Z", MOUSE + "isButtonDown(I)Z" -> {
        if (provider != null) b.invokestatic(provider, key ? "keyDown" : "buttonDown", i.typeSymbol());
        else b.pop().iconst_0();
      }
      case MOUSE + "getX()I", MOUSE + "getY()I" -> {
        boolean x = i.name().equalsString("getX");
        if (provider != null) b.invokestatic(provider, x ? "x" : "y", i.typeSymbol());
        else b.loadConstant(x ? CENTER_X : CENTER_Y);
      }
      // The logical device has no queue, cursor, motion deltas or wheel impulses.
      case KEY + "poll()V", MOUSE + "poll()V" -> b.nop();
      case KEY + "isCreated()Z", MOUSE + "isCreated()Z", MOUSE + "isInsideWindow()Z", MOUSE + "hasWheel()Z" ->
        b.iconst_1();
      case KEY + "getEventNanoseconds()J", MOUSE + "getEventNanoseconds()J" -> b.lconst_0();
      case MOUSE + "getButtonCount()I" -> b.loadConstant(BUTTON_COUNT);
      case MOUSE + "getNativeCursor()Lorg/lwjgl/input/Cursor;" -> b.aconst_null();
      case MOUSE + "getEventX()I" -> b.loadConstant(CENTER_X);
      case MOUSE + "getEventY()I" -> b.loadConstant(CENTER_Y);
      case MOUSE + "getEventButton()I" -> b.iconst_m1();
      case KEY + "next()Z", KEY + "getEventKey()I", KEY + "getEventCharacter()C", KEY + "getEventKeyState()Z",
          KEY + "isRepeatEvent()Z", KEY + "areRepeatEventsEnabled()Z", MOUSE + "next()Z", MOUSE + "isGrabbed()Z",
          MOUSE + "getDX()I", MOUSE + "getDY()I", MOUSE + "getDWheel()I", MOUSE + "getEventButtonState()Z",
          MOUSE + "getEventDX()I", MOUSE + "getEventDY()I", MOUSE + "getEventDWheel()I" ->
        b.iconst_0();
      default -> {
        return false;
      }
    }
    return true;
  }
}
