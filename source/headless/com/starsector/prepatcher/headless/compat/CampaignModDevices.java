package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

/** Campaign callbacks only. Pass the result through ModDevices for the QoL clock constructor. */
public final class CampaignModDevices {
  public static final String SHADER = "DeCell/CPG/Shader";
  public static final String SENSORS = "com/dp/mnemonicsensors/MnemonicSensorsEveryFrameScript";
  public static final String CLOCK = "data/plugins/qolp_clock";
  public static final String TRUCK = "ConfigMenu/ConfigPlugin";
  private static final String HYDRO = "data/scripts/combat/hydrofoil/rendering/";
  public static final java.util.Map<String, Integer> BUFFERS = java.util.Map.of(HYDRO + "terrain/StaticMolecularCloud", 4,
      HYDRO + "gunfx/DynamicMolecularCloud", 16, HYDRO + "gunfx/LiveExplosion", 6);

  private CampaignModDevices() {}

  public static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (SHADER.equals(name)) return shader(input);
    if (SENSORS.equals(name)) return sensors(input);
    if (CLOCK.equals(name)) return clock(input);
    if (TRUCK.equals(name)) return trucking(input);
    if (name != null && BUFFERS.containsKey(name)) return cleanup(loader, name, input);
    return null;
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
    return result;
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
    return result;
  }
}
