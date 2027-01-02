package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Set;

/** CPU resource and startup operations in mod classes, before Prepatcher. */
public final class ModDevices {
  private ModDevices() {}

  public static final String BOX = "org/boxutil/config/BoxConfigGUI";
  public static final String BORDER = "org/boxutil/units/standard/misc/UIBorderObject";
  public static final String HSI = "org/ajimu/HaloDynamics/scripts/HSIRenderer/HSICombatRendererV2";
  public static final String CAMERA = "fcmmxxv/FreeCamPlugin";
  public static final String CLOCK = "data/plugins/qolp_clock";
  public static final String SHADERS = "org/dark/shaders/util/ShaderLib";
  public static final String GRAPHICS_PLUGIN = "org/dark/shaders/ShaderModPlugin";
  public static final String APPRO = "originem/al/scripts/utils/ModConfig";
  public static final String RADAR = "org/lazywizard/radar/RadarSettings";
  public static final String WRAPPER = "org/boxutil/define/GLWrapper";
  public static final String SCREEN = "org/boxutil/manager/ShaderCore";
  public static final String DATABASE = "org/boxutil/define/BoxDatabase$GLState";
  public static final String TEXTURES = "org/boxutil/manager/TextureManager";
  public static final String TERRAIN = "data/scripts/combat/hydrofoil/CombatRenderingScript";
  public static final String ROCKS = "data/scripts/combat/hydrofoil/rendering/terrain/RockBand";
  private static final String INIT = "init(Lcom/fs/starfarer/api/combat/CombatEngineAPI;)V";
  private static final ClassDesc HERE = ModDevices.class.describeConstable().orElseThrow();
  private static final ClassDesc STORE = CpuTextureStore.class.describeConstable().orElseThrow();

  /** Use original=true with unmodified LWJGL, false with the diagnostic classes. */
  public static byte[] apply(String name, byte[] input, boolean original) {
    return apply(name, input, original, false);
  }

  static byte[] apply(String name, byte[] input, boolean original, boolean record) {
    boolean local = original && record;
    if (name == null) return null;
    return switch (name) {
      case SHADERS -> {
        if (local) yield omitDebugCallback(input);
        byte[] out = edit(input, original, 8, Set.of("init()V", "loadShader(Ljava/lang/String;Ljava/lang/String;)I"));
        yield original ? omitDebugCallback(out) : out;
      }
      case GRAPHICS_PLUGIN -> edit(input, original, 1, Set.of("refresh()V"));
      case APPRO -> edit(input, original, 1, Set.of("loadSettings()V"));
      case RADAR -> edit(input, original, 2, Set.of("reloadSettings()V"));
      case WRAPPER -> edit(input, original, 1, Set.of("init()V"));
      case SCREEN -> edit(input, original, 2, Set.of("initScreenSize()V"));
      case DATABASE -> {
        byte[] out = edit(input, original, 5, Set.of("<init>()V"));
        yield original ? boxFlags(out, true) : out;
      }
      case TEXTURES -> edit(input, original, 7, Set.of("loadTexture(Ljava/lang/String;IZZZZZ)[I"));
      case BOX -> edit(NoGpuBoxUtil.apply(input), original, 16, Set.of(INIT));
      case BORDER ->
        edit(input, original, 6, Set.of("<init>(ZZ)V", "<init>([Lcom/fs/starfarer/api/graphics/SpriteAPI;)V"));
      case HSI -> local ? null : edit(input, original, 1, Set.of("createShaderProgram(Ljava/lang/String;Ljava/lang/String;)I"));
      case CAMERA -> edit(input, original, 1, Set.of("<init>()V"));
      case CLOCK -> edit(input, original, 1, Set.of("<init>(Z)V"));
      // Hydrofoil matches unmodified code, before viewport calls in the same class are rewritten.
      case CpuTextureHydro.LOGIC -> edit(CpuTextureHydro.apply(name, input), original, 2, Set.of(INIT));
      case CpuTextureHydro.DISTANT -> edit(CpuTextureHydro.apply(name, input), original, 2, Set.of("<clinit>()V"));
      case CpuTextureHydro.ATLAS, CpuTextureHydro.SETTINGS, CpuTextureHydro.CORVUS ->
        CpuTextureHydro.apply(name, input);
      case ROCKS -> edit(input, original, 2, Set.of("<clinit>()V"));
      case TERRAIN ->
        edit(input, original, 4, Set.of("<clinit>()V", "<init>(Ldata/scripts/combat/hydrofoil/CombatLogicScript;)V"));
      default ->
        original && name.startsWith(WRAPPER + "$") ? boxFlags(input, false) : LazyFontBuffers.apply(name, input);
    };
  }

  // BoxUtil 1.6.3 passes capabilities through GLWrapper.inline_init to its private
  // feature initializers. Keep their calculations and GLState limits. Every use
  // of the missing record must be a boolean read, false on the CPU backend.
  private static byte[] boxFlags(byte[] input, boolean database) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (model.flags().has(java.lang.reflect.AccessFlag.INTERFACE)) return null; // GLWrapper also declares callback interfaces.
    int[] reads = {0, 0};
    byte[] out =
        cf.transformClass(model,
            ClassTransform.transformingMethodBodies(
                m -> database ? m.methodName().equalsString("<init>") && m.methodType().equalsString("()V")
                    : m.methodName().equalsString("init")
                        && m.methodType().equalsString("(Lorg/lwjgl/opengl/ContextCapabilities;)V"),
                new CodeTransform() {
                  boolean pending;

                  public void accept(CodeBuilder b, CodeElement e) {
                    if (!(e instanceof Instruction)) b.with(e);
                    else if (database && e instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
                        && f.owner().asInternalName().equals(DATABASE)
                        && f.name().equalsString("MAX_SHADER_STORAGE_BLOCK_SIZE") && f.type().equalsString("J")) {
                      // BoxUtil shares its instance limit with CPU trail nodes. Their Java
                      // byte count still applies when the absent shader buffer has size 0.
                      reads[1]++;
                      b.pop().loadConstant((long) Integer.MAX_VALUE);
                    } else if (pending) {
                      if (!(e instanceof FieldInstruction f) || f.opcode() != Opcode.GETFIELD
                          || !f.owner().asInternalName().equals("org/lwjgl/opengl/ContextCapabilities")
                          || !f.type().equalsString("Z"))
                        throw new IllegalStateException("Unexpected capabilities use in " + model.thisClass());
                      pending = false;
                      reads[0]++;
                      b.iconst_0();
                    } else if (e instanceof LoadInstruction l && l.typeKind() == TypeKind.REFERENCE
                        && l.slot() == (database ? 1 : 0))
                      pending = true;
                    else b.with(e);
                  }
                }));
    if (reads[0] == 0 || database && (reads[0] != 66 || reads[1] != 1))
      throw new IllegalStateException("Unexpected feature reads in " + model.thisClass() + ": " + reads[0]);
    return out;
  }

  // GraphicsLib 1.12.4 constructs a native KHR callback even before deciding whether
  // shaders are supported. Its sole consumer enables GL debug output, which stays guarded.
  private static byte[] omitDebugCallback(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    String callback = "org/lwjgl/opengl/KHRDebugCallback";
    String handler = SHADERS + "$QuickHandler";
    int uses = 0;
    for (var m : model.methods()) {
      if (m.code().isEmpty()) continue;
      for (var e : m.code().get()) {
        if (e instanceof FieldInstruction f && f.owner().asInternalName().equals(SHADERS)
            && f.name().equalsString("debugHandler") && f.opcode() == Opcode.GETSTATIC) {
          if (!m.methodName().equalsString("enableDebugLog") || !m.methodType().equalsString("()V"))
            throw new IllegalStateException("Unexpected debug handler consumer");
          uses++;
        }
      }
    }
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("<clinit>") && m.methodType().equalsString("()V")).findFirst()
        .orElseThrow();
    var code = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    int site = -1;
    for (int i = 0; i + 6 < code.size(); i++) {
      if (!(code.get(i) instanceof NewObjectInstruction n && n.className().asInternalName().equals(callback))) continue;
      if (uses != 1 || site != -1 || code.get(i + 1).opcode() != Opcode.DUP
          || !(code.get(i + 2) instanceof NewObjectInstruction h && h.className().asInternalName().equals(handler))
          || code.get(i + 3).opcode() != Opcode.DUP || !constructor(code.get(i + 4), handler, "()V")
          || !constructor(code.get(i + 5), callback, "(L" + callback + "$Handler;)V")
          || !(code.get(i + 6) instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
              && f.owner().asInternalName().equals(SHADERS) && f.name().equalsString("debugHandler")
              && f.type().equalsString("L" + callback + ";")))
        throw new IllegalStateException("Unknown KHR callback construction");
      site = i;
    }
    if (site < 0) throw new IllegalStateException("Missing debug callback");
    int at = site;
    int[] index = {0};
    return cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("<clinit>") && m.methodType().equalsString("()V"), (b, e) -> {
          if (!(e instanceof Instruction)) b.with(e);
          else {
            int i = index[0]++;
            if (i == at) b.aconst_null();
            else if (i < at || i >= at + 6) b.with(e);
          }
        }));
  }

  private static boolean constructor(Instruction ins, String owner, String descriptor) {
    return ins instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESPECIAL
        && i.owner().asInternalName().equals(owner) && i.name().equalsString("<init>")
        && i.type().equalsString(descriptor);
  }

  // BoxUtil tests both slots and loads a source for each nonzero id.
  public static void generate(IntBuffer ids) {
    for (int i = ids.position(); i < ids.limit(); i++) ids.put(i, CpuTextureStore.allocate());
  }

  public static void image(int target, int level, int format, int width, int height, int border, int channels, int type,
      ByteBuffer pixels) {
    if (target != 3553 || level != 0) throw new UnsupportedOperationException("texture level " + target + "/" + level);
    CpuTextureStore.upload(format, width, height, border, channels, type, pixels);
  }

  public static String rendererInfo(int parameter) {
    return switch (parameter) {
      case 7936 -> "Headless";
      case 7937 -> "No native renderer";
      case 7938 -> "0.0";
      case 7939 -> "";
      default -> throw new UnsupportedOperationException("renderer info " + parameter);
    };
  }

  private static byte[] edit(byte[] input, boolean original, int expected, Set<String> methods) {
    ClassFile cf = ClassFile.of();
    ClassModel model = cf.parse(input);
    int[] changed = {0};
    String name = model.thisClass().asInternalName();
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> methods.contains(m.methodName().stringValue() + m.methodType().stringValue()), new CodeTransform() {
          boolean capabilities, textureLimit;

          public void accept(CodeBuilder b, CodeElement e) {
            if (!(e instanceof Instruction)) {
              b.with(e);
              return;
            }
            if (capabilities) {
              if (!(e instanceof FieldInstruction field) || field.opcode() != Opcode.GETFIELD
                  || !field.owner().asInternalName().equals("org/lwjgl/opengl/ContextCapabilities")
                  || !field.type().equalsString("Z")
                  || !Set.of("OpenGL15", "OpenGL20", "OpenGL30", "GL_EXT_framebuffer_object",
                      "GL_ARB_framebuffer_object", "GL_ARB_texture_non_power_of_two")
                      .contains(field.name().stringValue())) {
                throw new IllegalStateException("Unexpected capabilities use in " + name);
              }
              capabilities = false;
              b.iconst_0();
              changed[0]++;
              return;
            }
            if (textureLimit) {
              textureLimit = false;
              if (!(e instanceof InvokeInstruction i)
                  || !i.owner().asInternalName().equals("org/boxutil/define/GLWrapper$Operation$Get")
                  || !i.name().equalsString("glGetInteger") || !i.type().equalsString("(I)I")) {
                throw new IllegalStateException("Unexpected BoxUtil size query");
              }
              b.sipush((short) 16384);
              changed[0]++;
              return;
            }
            if (name.equals(DATABASE) && e instanceof java.lang.classfile.instruction.ConstantInstruction i
                && Integer.valueOf(3379).equals(i.constantValue())) {
              textureLimit = true;
              return;
            }
            if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC) {
              if (i.owner().asInternalName().equals("org/lwjgl/opengl/GLContext")
                  && i.name().equalsString("getCapabilities")
                  && i.type().equalsString("()Lorg/lwjgl/opengl/ContextCapabilities;")) {
                if (name.equals(WRAPPER) || name.equals(DATABASE)) {
                  if (original) b.aconst_null(); // Unused after boxFlags.
                  else {
                    var none = ClassDesc.of("org.lwjgl.opengl.ContextCapabilities");
                    b.new_(none).dup().invokespecial(none, "<init>", MethodTypeDesc.ofDescriptor("()V"));
                  }
                  changed[0]++;
                } else capabilities = true;
                return;
              }
              if (replace(name, b, i)) {
                changed[0]++;
                return;
              }
            }
            b.with(e);
          }
        }));
    if (changed[0] != expected) throw new IllegalStateException(name + " startup calls " + changed[0] + "/" + expected);
    return result;
  }

  private static boolean replace(String name, CodeBuilder c, InvokeInstruction i) {
    String owner = i.owner().asInternalName();
    String method = i.name().stringValue() + i.type().stringValue();
    MethodTypeDesc type = i.typeSymbol();
    if (name.equals(SHADERS) && owner.equals(SHADERS) && method.equals("createShader(Ljava/lang/String;I)I")) {
      // ShaderLib's regular no-program path when either stage could not be compiled.
      // Keep source loading and the caller's handling of an unavailable program.
      c.pop2().iconst_0();
    } else if (owner.equals("org/lwjgl/opengl/Display")) {
      // Fixed virtual viewport established by GameResources. Retain all camera calculations.
      switch (method) {
        case "getWidth()I" -> c.sipush((short) 1024);
        case "getHeight()I" -> c.sipush((short) 768);
        case "getPixelScaleFactor()F" -> c.fconst_1();
        case "processMessages()V" -> {
          if (!name.equals(GRAPHICS_PLUGIN)) return false;
          // No window queue. Keep a nonempty protected range for GraphicsLib's catch block.
          c.nop();
        }
        case "isCloseRequested()Z", "isFullscreen()Z" -> c.iconst_0();
        case "setVSyncEnabled(Z)V" -> c.pop();
        default -> {
          return false;
        }
      }
    } else if (owner.equals("org/lwjgl/opengl/GL11") || owner.equals("org/boxutil/define/GLWrapper$Texture")) {
      switch (method) {
        case "glGetString(I)Ljava/lang/String;" -> c.invokestatic(HERE, "rendererInfo", type);
        case "glGetTexLevelParameteri(III)I" -> c.invokestatic(STORE, "dimension", type);
        case "glGenTextures()I" -> c.invokestatic(STORE, "allocate", type);
        case "glGenTextures(Ljava/nio/IntBuffer;)V" -> c.invokestatic(HERE, "generate", type);
        case "glBindTexture(II)V" -> c.invokestatic(STORE, "bind", type);
        case "glTexImage2D(IIIIIIIILjava/nio/ByteBuffer;)V" -> c.invokestatic(HERE, "image", type);
        // Subimage updates cannot change the allocated base-level storage.
        case "glTexSubImage2D(IIIIIIIILjava/nio/ByteBuffer;)V" -> c.pop().pop2().pop2().pop2().pop2();
        case "glTexParameteri(III)V" -> c.invokestatic(STORE, "parameter", type);
        default -> {
          return false;
        }
      }
    } else return false;
    return true;
  }
}
