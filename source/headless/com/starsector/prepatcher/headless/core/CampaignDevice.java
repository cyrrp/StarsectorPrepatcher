package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

/** RC10 campaign state, cursor and save/load progress. Apply before Prepatcher. */
public final class CampaignDevice {
  public static final String STATE = "com/fs/starfarer/campaign/CampaignState";
  private static final String CURSOR = "com/fs/starfarer/F/B";
  public static final String PROGRESS = "com/fs/starfarer/campaign/save/B";
  public static final String SAVE_PROGRESS = "com/fs/starfarer/util/do";
  public static final String LOAD_PROGRESS = "com/fs/starfarer/util/oOoO";
  private static volatile ClassLoader guarded;

  static final String EVENTS = "Lcom/fs/starfarer/util/o" + "O".repeat(255) + "/new;";

  private CampaignDevice() {}

  /** Original LWJGL without a native cursor or mouse capture. StartupDevice owns the grid timer. */
  public static byte[] apply(ClassLoader loader, String name, byte[] input) {
    return apply(loader, name, input, true, true);
  }

  /** Device-specific selection for hosts with their own cursor or mouse implementation. */
  public static byte[] apply(ClassLoader loader, String name, byte[] input, boolean softwareCursor, boolean skipGrab) {
    if (STATE.equals(name)) {
      byte[] result = autosave(input);
      if (skipGrab) result = encounterCursor(loader, result);
      guarded = loader;
      return result;
    }
    if (softwareCursor && CURSOR.equals(name)) return cursor(loader, input);
    if (PROGRESS.equals(name)) return progress(input);
    if (SAVE_PROGRESS.equals(name) || LOAD_PROGRESS.equals(name)) return progressClock(input);
    return null;
  }

  public static void require(Class<?> type) {
    if (guarded == null || guarded != type.getClassLoader() || !type.getName().equals(STATE.replace('/', '.')))
      throw new IllegalStateException("Missing campaign guard");
  }

  private static void milliseconds(CodeBuilder code) {
    code.invokestatic(ClassDesc.of("java.lang.System"), "nanoTime", MethodTypeDesc.ofDescriptor("()J"))
        .ldc(1_000_000L).ldiv();
  }

  /** The window keeps presenting the last completed frame during a synchronous save. */
  static byte[] interactiveSaves(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    String events = "(" + EVENTS + "F)V";
    int[] seen = new int[3];
    var result = cf.transformClass(cf.parse(input), (b, e) -> {
      if (e instanceof MethodModel m && m.methodName().equalsString("doubleRender")
          && m.methodType().equalsString("()V")) {
        b.transformMethod(m, MethodTransform.transformingCode((code, op) -> {
          if (op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.owner().asInternalName().equals(STATE) && i.name().equalsString("render")
              && i.type().equalsString("(F)V")) {
            code.pop2();
            seen[0]++;
          } else if (op instanceof Instruction i && call(i, "org/lwjgl/opengl/Display", "update", "()V"))
            seen[1]++;
          else code.with(op);
        }));
      } else if (e instanceof MethodModel m && m.methodName().equalsString("processInput")
          && m.methodType().equalsString(events)) {
        b.transformMethod(m, MethodTransform.transformingCode((code, op) -> {
          if (op instanceof Instruction i && call(i, "com/fs/graphics/util/B", "Ô00000", "()J")) {
            milliseconds(code);
            seen[2]++;
          } else code.with(op);
        }));
      } else b.with(e);
    });
    if (seen[0] != 3 || seen[1] != 3 || seen[2] != 4) throw new IllegalStateException("Unknown RC10 save controls");
    return result;
  }

  // RC10's software cursor path stores the selected cursor and returns without creating
  // a native Cursor. Choose that branch here only and leave the global software flag intact.
  private static byte[] cursor(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    String type = "Lcom/fs/starfarer/F/B$o;";
    var target = model.methods().stream()
        .filter(m -> m.methodName().equalsString("o00000") && m.methodType().equalsString("(" + type + ")V"))
        .findFirst().orElseThrow();
    var code = target.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    int site = -1;
    for (int i = 0; i + 4 < code.size(); i++) {
      if (!(code.get(i) instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
          && f.owner().asInternalName().equals(CURSOR) && f.name().equalsString("Ó00000")
          && f.type().equalsString("Z")))
        continue;
      if (site != -1 || code.get(i + 1).opcode() != Opcode.IFEQ || code.get(i + 2).opcode() != Opcode.ALOAD_0
          || !(code.get(i + 3) instanceof FieldInstruction put && put.opcode() == Opcode.PUTSTATIC
              && put.owner().asInternalName().equals(CURSOR) && put.name().equalsString("Ô00000")
              && put.type().equalsString(type))
          || code.get(i + 4).opcode() != Opcode.RETURN)
        throw new IllegalStateException("Unknown software cursor path");
      site = i;
    }
    if (!model.thisClass().asInternalName().equals(CURSOR) || site < 0)
      throw new IllegalStateException("Missing software cursor path");
    int at = site;
    int[] index = {0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("o00000") && m.methodType().equalsString("(" + type + ")V"), (b, e) -> {
          if (e instanceof Instruction && index[0]++ == at) b.iconst_1();
          else b.with(e);
        }));
    if (index[0] != code.size()) throw new IllegalStateException("Cursor transform failed");
    return out;
  }

  // At the end of prepare() RC10 releases mouse capture on entry and after a battle.
  // The headless mouse is always ungrabbed. Preserve the cursor transition, the separate
  // simulator branch and all result callbacks.
  private static byte[] encounterCursor(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    String method = "prepare";
    var target =
        model.methods().stream().filter(m -> m.methodName().equalsString(method) && m.methodType().equalsString("()V"))
            .findFirst().orElseThrow();
    var code = target.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    int at = code.size() - 4;
    if (!model.thisClass().asInternalName().equals(STATE) || at < 1 || code.getLast().opcode() != Opcode.RETURN
        || !cursorTail(code, at))
      throw new IllegalStateException("Unknown encounter device operation in " + STATE + "." + method);
    int[] index = {0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString(method) && m.methodType().equalsString("()V"), (b, e) -> {
          if (e instanceof Instruction && index[0]++ == at) b.pop();
          else b.with(e);
        }));
    if (index[0] != code.size()) throw new IllegalStateException("Encounter device transform failed in " + STATE);
    return out;
  }

  private static boolean cursorTail(java.util.List<Instruction> code, int at) {
    return code.get(at - 1).opcode() == Opcode.ICONST_0
        && call(code.get(at), "org/lwjgl/input/Mouse", "setGrabbed", "(Z)V")
        && code.get(at + 1) instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
        && f.owner().asInternalName().equals("com/fs/starfarer/F/B$o") && f.name().equalsString("Ó00000")
        && f.type().equalsString("Lcom/fs/starfarer/F/B$o;")
        && call(code.get(at + 2), "com/fs/starfarer/F/B", "o00000", "(Lcom/fs/starfarer/F/B$o;)V");
  }

  private static boolean call(Instruction site, String owner, String name, String desc) {
    return site instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asInternalName().equals(owner) && i.name().equalsString(name) && i.type().equalsString(desc);
  }

  // The string overload still records the progress message. The float-only
  // overload paints that message, the bar and tip, then swaps the display.
  // The timer only determines when to report the byte count. Preserve both the
  // Prepatcher interval hook in o00000 and the stream's forced final notification.
  // Use the monotonic millisecond clock directly, with no LWJGL timer or device.
  private static byte[] progressClock(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    String constructor = switch (model.thisClass().asInternalName()) {
      case SAVE_PROGRESS -> "(Ljava/io/OutputStream;JFFLcom/fs/starfarer/campaign/save/B;)V";
      case LOAD_PROGRESS -> "(Ljava/io/File;Lcom/fs/starfarer/campaign/save/B;)V";
      default -> throw new IllegalStateException("Not a progress stream");
    };
    int[] seen = new int[2];
    var out = cf.transformClass(model,
        ClassTransform
            .transformingMethods(m -> m.methodName().equalsString("<init>") && m.methodType().equalsString(constructor)
                || m.methodName().equalsString("o00000") && m.methodType().equalsString("(Z)V"), (m, e) -> {
                  if (!(e instanceof CodeModel body)) {
                    m.with(e);
                    return;
                  }
                  int slot = body.parent().orElseThrow().methodName().equalsString("<init>") ? 0 : 1;
                  m.transformCode(body, (b, op) -> {
                    if (op instanceof Instruction i && call(i, "com/fs/graphics/util/B", "Ô00000", "()J")) {
                      seen[slot]++;
                      milliseconds(b);
                    } else b.with(op);
                  });
                }));
    if (seen[0] != 1 || seen[1] != 1) throw new IllegalStateException("RC10 progress clock changed");
    return out;
  }

  private static byte[] progress(byte[] input) {
    ClassFile cf = ClassFile.of();
    int[] changed = {0};
    byte[] result = cf.transformClass(cf.parse(input), ClassTransform.transformingMethods(
        m -> m.methodName().equalsString("o00000") && m.methodType().equalsString("(F)V"), (method, e) -> {
          if (e instanceof CodeModel) {
            changed[0]++;
            method.withCode(CodeBuilder::return_);
          } else method.with(e);
        }));
    if (changed[0] != 1) throw new IllegalStateException("RC10 progress display changed");
    return result;
  }

  private static byte[] autosave(byte[] input) {
    ClassFile cf = ClassFile.of();
    int[] changed = new int[2];
    var error = ClassDesc.of("java.lang.AssertionError");
    byte[] result = cf.transformClass(cf.parse(input), (builder, element) -> {
      if (element instanceof MethodModel m) {
        String signature = m.methodName().stringValue() + m.methodType().stringValue();
        boolean tick = signature.equals("advanceAutosave(F)V");
        if (tick || signature.equals("autosave()V")) {
          builder.transformMethod(m, (method, part) -> {
            if (part instanceof CodeModel) {
              changed[tick ? 0 : 1]++;
              method.withCode(code -> {
                if (tick) code.return_();
                else code.new_(error).dup().ldc("Unexpected autosave")
                    .invokespecial(error, "<init>", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V")).athrow();
              });
            } else method.with(part);
          });
          return;
        }
      }
      builder.with(element);
    });
    if (changed[0] != 1 || changed[1] != 1) throw new IllegalStateException("RC10 autosave methods changed");
    return result;
  }
}
