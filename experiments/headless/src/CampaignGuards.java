import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Only active for a disposable campaign. Keep the exact CampaignState type for UI plugins. */
final class CampaignGuards implements ClassFileTransformer {
  static final String STATE = "com/fs/starfarer/campaign/CampaignState";
  private static final String CURSOR = "com/fs/starfarer/F/B";
  private static final boolean NO_STUBS = Boolean.getBoolean("noStubs");
  static final String GRID = "com/fs/starfarer/combat/E/G";
  private static final boolean ENCOUNTER = Boolean.getBoolean("encounter");
  static final String PROGRESS = "com/fs/starfarer/campaign/save/B";
  static final String SAVE_PROGRESS = "com/fs/starfarer/util/do";
  static final String LOAD_PROGRESS = "com/fs/starfarer/util/oOoO";
  static final String SHADER = "DeCell/CPG/Shader";
  static final String SENSORS = "com/dp/mnemonicsensors/MnemonicSensorsEveryFrameScript";
  static final String CLOCK = "data/plugins/qolp_clock";
  static final String TRUCK = "ConfigMenu/ConfigPlugin";
  private static final String HYDRO = "data/scripts/combat/hydrofoil/rendering/";
  static final java.util.Map<String, Integer> BUFFERS = java.util.Map.of(HYDRO + "terrain/StaticMolecularCloud", 4,
      HYDRO + "gunfx/DynamicMolecularCloud", 16, HYDRO + "gunfx/LiveExplosion", 6);
  private static volatile ClassLoader guarded;
  private static volatile Throwable failure;

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    try {
      if (STATE.equals(name)) {
        byte[] result = autosave(input);
        if (ENCOUNTER || NO_STUBS) result = encounterDevice(loader, result, false);
        guarded = loader;
        return result;
      }
      if (NO_STUBS && CURSOR.equals(name)) return cursor(loader, input);
      // With the original LWJGL, CoreTimer applies this same grid edit in every scenario.
      if (ENCOUNTER && !NO_STUBS && GRID.equals(name)) return encounterDevice(loader, input, true);
      if (PROGRESS.equals(name)) return progress(input);
      if (SAVE_PROGRESS.equals(name) || LOAD_PROGRESS.equals(name)) return progressClock(input);
      if (SHADER.equals(name)) return shader(input);
      if (SENSORS.equals(name)) return sensors(input);
      if (CLOCK.equals(name)) return clock(input);
      if (TRUCK.equals(name)) return trucking(input);
      if (name != null && BUFFERS.containsKey(name)) return cleanup(loader, name, input);
      return null;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      e.printStackTrace();
      return null;
    }
  }

  // RC10's software cursor path stores the selected cursor and returns without creating
  // a native Cursor. Choose that branch here only and leave the global software flag intact.
  static byte[] cursor(ClassLoader loader, byte[] input) {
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
  // simulator branch and all result callbacks. G.ticksPS is the scale of the millisecond
  // Sys.getTime stub. Only the grid class's standalone benchmark reads it.
  static byte[] encounterDevice(ClassLoader loader, byte[] input, boolean grid) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    String owner = grid ? GRID : STATE;
    String method = grid ? "<clinit>" : "prepare";
    var target =
        model.methods().stream().filter(m -> m.methodName().equalsString(method) && m.methodType().equalsString("()V"))
            .findFirst().orElseThrow();
    var code = target.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    int at = code.size() - (grid ? 3 : 4);
    if (!model.thisClass().asInternalName().equals(owner) || at < 1 || code.getLast().opcode() != Opcode.RETURN
        || !(grid ? clockTail(code, at) : cursorTail(code, at)))
      throw new IllegalStateException("Unknown encounter device operation in " + owner + "." + method);
    int[] index = {0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString(method) && m.methodType().equalsString("()V"), (b, e) -> {
          if (e instanceof Instruction && index[0]++ == at) {
            if (grid) b.ldc(1000L);
            else b.pop();
          } else b.with(e);
        }));
    if (index[0] != code.size()) throw new IllegalStateException("Encounter device transform failed in " + owner);
    return out;
  }

  private static boolean clockTail(java.util.List<Instruction> code, int at) {
    return call(code.get(at), "org/lwjgl/Sys", "getTimerResolution", "()J")
        && code.get(at + 1) instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
        && f.owner().asInternalName().equals(GRID) && f.name().equalsString("ticksPS") && f.type().equalsString("J");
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

  // Keep Space Truckin's own current settings, including the faction and commodity lists.
  // The form uses the same virtual dimensions as the rest of the CPU session.
  private static byte[] trucking(byte[] input) {
    var cf = ClassFile.of();
    int[] seen = new int[3];
    String dialog = "Lcom/fs/starfarer/api/campaign/InteractionDialogAPI;";
    String desc = "(" + dialog + "Lcom/fs/starfarer/api/campaign/CustomVisualDialogDelegate$DialogCallbacks;"
        + "Lcom/fs/starfarer/api/ui/CustomPanelAPI;)V";
    var settings = ClassDesc.of("com.fs.starfarer.api.SettingsAPI");
    var button = ClassDesc.of("com.fs.starfarer.api.ui.ButtonAPI");
    var result = cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("init") && m.methodType().equalsString(desc), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals("org/lwjgl/opengl/Display") && i.type().equalsString("()I")) {
            boolean width = i.name().equalsString("getWidth");
            if (width || i.name().equalsString("getHeight")) {
              seen[width ? 0 : 1]++;
              b.invokestatic(ClassDesc.of("com.fs.starfarer.api.Global"), "getSettings", MethodTypeDesc.of(settings))
                  .invokeinterface(settings, width ? "getScreenWidthPixels" : "getScreenHeightPixels",
                      MethodTypeDesc.ofDescriptor("()F"))
                  .f2i();
              return;
            }
          }
          if (e instanceof Instruction i && i.opcode() == Opcode.RETURN) {
            seen[2]++;
            b.aload(1).aload(0).aload(0).getfield(ClassDesc.ofInternalName(TRUCK), "applyButton", button).invokestatic(
                ClassDesc.of("com.starsector.prepatcher.headless.compat.CampaignDialogs"), "truckingForm",
                MethodTypeDesc.ofDescriptor("(" + dialog
                    + "Lcom/fs/starfarer/api/campaign/CustomUIPanelPlugin;Lcom/fs/starfarer/api/ui/ButtonAPI;)V"));
          }
          b.with(e);
        }));
    for (int n : seen) if (n != 1) throw new IllegalStateException("Unknown Space Truckin config init");
    return result;
  }

  // At campaign start no terrain or explosion vertex arrays have been allocated. Do not
  // drop CombatEndScript.clear: it also releases entities from the actual sector.
  private static byte[] cleanup(ClassLoader loader, String name, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    int[] changed = {0};
    byte[] result = cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("clearAndNull") && m.methodType().equalsString("()V"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.name().equalsString("clear")) {
            String type = i.owner().asInternalName();
            if ((type.equals("java/nio/FloatBuffer") || type.equals("java/nio/ByteBuffer"))
                && i.type().equalsString("()L" + type + ";")) {
              // Buffer.clear returns its receiver. The original POP consumes that
              // receiver even when it is null and there was nothing to release.
              b.dup().ifThen(Opcode.IFNONNULL, yes -> yes.with(i));
              changed[0]++;
              return;
            }
          }
          b.with(e);
        }));
    if (changed[0] != BUFFERS.get(name)) throw new IllegalStateException("Unknown Hydrofoil cleanup in " + name);
    System.out.println("[Campaign] optional render buffers in " + name);
    return result;
  }

  static void require(Class<?> type) {
    if (failure != null || guarded == null || guarded != type.getClassLoader()
        || !type.getName().equals(STATE.replace('/', '.'))) {
      throw new IllegalStateException("Missing campaign guard", failure);
    }
  }

  // QoL Pack 1.5.2 samples the host calendar and draws a HUD clock. The script remains
  // registered, including its original isDone and runWhilePaused answers.
  private static byte[] clock(byte[] input) {
    var cf = ClassFile.of();
    int[] changed = {0};
    byte[] result = cf.transformClass(cf.parse(input), ClassTransform.transformingMethods(
        m -> m.methodName().equalsString("advance") && m.methodType().equalsString("(F)V"), (method, e) -> {
          if (e instanceof CodeModel body) {
            if (body.elementStream()
                .noneMatch(part -> part instanceof InvokeInstruction i && i.owner().asInternalName().equals(CLOCK)
                    && i.name().equalsString("openGL11ForText")))
              throw new IllegalStateException("Unexpected QoL clock handler");
            method.withCode(CodeBuilder::return_);
            changed[0]++;
          } else method.with(e);
        }));
    if (changed[0] != 1) throw new IllegalStateException("Missing QoL clock handler");
    System.out.println("[Campaign] QoL wall clock display detached");
    return result;
  }

  // Mnemonic Sensors 0.2.3 calls its own presentation method unconditionally at the end of
  // advance. Preserve the custom entity, MS_TMPKEY visibility history and contact projection.
  private static byte[] sensors(byte[] input) {
    var cf = ClassFile.of();
    int[] omitted = {0};
    String desc = "(Lcom/fs/starfarer/api/campaign/CampaignEngineLayers;Lcom/fs/starfarer/api/combat/ViewportAPI;)V";
    byte[] result = cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("advance") && m.methodType().equalsString("(F)V"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.owner().asInternalName().equals(SENSORS) && i.name().equalsString("render")
              && i.type().equalsString(desc)) {
            b.pop2().pop();
            omitted[0]++;
          } else b.with(e);
        }));
    if (omitted[0] != 1) throw new IllegalStateException("Unexpected Mnemonic Sensors advance");
    System.out.println("[Campaign] Mnemonic Sensors contact tracking without compass drawing");
    return result;
  }

  // The string overload still records the progress message. The float-only
  // overload paints that message, the bar and tip, then swaps the display.
  // The timer only determines when to report the byte count. Preserve both the
  // Prepatcher interval hook in o00000 and the stream's forced final notification.
  // Use the monotonic millisecond clock directly, with no LWJGL timer or device.
  static byte[] progressClock(byte[] input) {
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
                      b.invokestatic(ClassDesc.of("java.lang.System"), "nanoTime", MethodTypeDesc.ofDescriptor("()J"))
                          .ldc(1_000_000L).ldiv();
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

  // CPG still opens both source files and constructs a Shader. There is no GPU to compile it.
  private static byte[] shader(byte[] input) {
    ClassFile cf = ClassFile.of();
    int[] count = {0};
    String desc = "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)LDeCell/CPG/Shader;";
    byte[] result = cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("fromFile") && m.methodType().equalsString(desc), (c, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.owner().asInternalName().equals(SHADER) && i.name().equalsString("init")
              && i.type().equalsString("()LDeCell/CPG/Shader;")) {
            count[0]++;
          } else c.with(e);
        }));
    if (count[0] != 1) throw new IllegalStateException("CPG Shader.fromFile changed");
    System.out.println("[Campaign] CPG shader source only");
    return result;
  }
}
