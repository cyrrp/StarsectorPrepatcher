import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.Arrays;
import probe.HeldInput;

/** Direct polling only. Keep the original Keyboard name table and all device classes intact. */
final class InputPolling implements ClassFileTransformer {
  private static final byte[] PREFIX = "org/lwjgl/input/".getBytes(StandardCharsets.US_ASCII);
  private static final ClassDesc INPUT = ClassDesc.of("probe.HeldInput");
  private final boolean scripted;
  private static volatile Throwable failure;

  InputPolling(boolean scripted) {
    this.scripted = scripted;
  }

  static void check() {
    if (failure != null) throw new IllegalStateException("Logical input unavailable", failure);
  }

  private static boolean candidate(byte[] bytes) {
    int n = PREFIX.length;
    for (int p = 0; p <= bytes.length - n; p++) {
      if (bytes[p] == 'o' && Arrays.equals(bytes, p, p + n, PREFIX, 0, n)) return true;
    }
    return false;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (loader == null || name != null && name.startsWith("org/lwjgl/") || !candidate(input)) return null;
    try {
      var cf = ScriptHierarchy.reader(loader);
      var model = cf.parse(input);
      if (model.thisClass().asInternalName().startsWith("org/lwjgl/")) return null;
      boolean[] changed = {false};
      byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies((b, e) -> {
        if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC && poll(b, i)) changed[0] = true;
        else b.with(e);
      }));
      return changed[0] ? out : null;
    } catch (RuntimeException | LinkageError error) {
      failure = new IllegalStateException("Input in " + name, error);
      failure.printStackTrace();
      return null;
    }
  }

  private static final String KEY = "org/lwjgl/input/Keyboard";
  private static final String MOUSE = "org/lwjgl/input/Mouse";

  private boolean poll(CodeBuilder b, InvokeInstruction i) {
    boolean key = i.owner().name().equalsString(KEY);
    if (!key && !i.owner().name().equalsString(MOUSE)) return false;
    switch ((key ? KEY : MOUSE) + i.name().stringValue() + i.type().stringValue()) {
      case KEY + "isKeyDown(I)Z", MOUSE + "isButtonDown(I)Z" -> {
        if (scripted) b.invokestatic(INPUT, key ? "keyDown" : "buttonDown", i.typeSymbol());
        else b.pop().iconst_0();
      }
      case MOUSE + "getX()I", MOUSE + "getY()I" -> {
        boolean x = i.name().equalsString("getX");
        if (scripted) b.invokestatic(INPUT, x ? "x" : "y", i.typeSymbol());
        else b.loadConstant(x ? HeldInput.CENTER_X : HeldInput.CENTER_Y);
      }
      // The logical device has no queue, cursor, motion deltas or wheel impulses.
      case KEY + "poll()V", MOUSE + "poll()V" -> b.nop();
      case KEY + "isCreated()Z", MOUSE + "isCreated()Z", MOUSE + "isInsideWindow()Z", MOUSE + "hasWheel()Z" ->
        b.iconst_1();
      case KEY + "getEventNanoseconds()J", MOUSE + "getEventNanoseconds()J" -> b.lconst_0();
      case MOUSE + "getButtonCount()I" -> b.loadConstant(HeldInput.BUTTON_COUNT);
      case MOUSE + "getNativeCursor()Lorg/lwjgl/input/Cursor;" -> b.aconst_null();
      case MOUSE + "getEventX()I" -> b.loadConstant(HeldInput.CENTER_X);
      case MOUSE + "getEventY()I" -> b.loadConstant(HeldInput.CENTER_Y);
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
