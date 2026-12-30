import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.security.ProtectionDomain;
import java.util.Set;

/** Explicit queries made while loading RC10 resources and initializing combat plugins. */
public final class BootGraphics implements ClassFileTransformer {
  static final String RESOURCES = "com/fs/starfarer/loading/ResourceLoaderState";
  static final String BATCH = "com/fs/graphics/F";
  static final String BOX = "org/boxutil/config/BoxConfigGUI";
  static final String BORDER = "org/boxutil/units/standard/misc/UIBorderObject";
  static final String HSI = "org/ajimu/HaloDynamics/scripts/HSIRenderer/HSICombatRendererV2";
  static final String CAMERA = "fcmmxxv/FreeCamPlugin";
  static final String CLOCK = "data/plugins/qolp_clock";
  static final String SHADERS = "org/dark/shaders/util/ShaderLib";
  static final String GRAPHICS_PLUGIN = "org/dark/shaders/ShaderModPlugin";
  static final String APPRO = "originem/al/scripts/utils/ModConfig";
  static final String RADAR = "org/lazywizard/radar/RadarSettings";
  static final String WRAPPER = "org/boxutil/define/GLWrapper";
  static final String SCREEN = "org/boxutil/manager/ShaderCore";
  static final String DATABASE = "org/boxutil/define/BoxDatabase$GLState";
  static final String TEXTURES = "org/boxutil/manager/TextureManager";
  static final String TERRAIN = "data/scripts/combat/hydrofoil/CombatRenderingScript";
  static final String ROCKS = "data/scripts/combat/hydrofoil/rendering/terrain/RockBand";
  static final String TEXT = "org/lazywizard/lazylib/ui/LazyFont$DrawableString";
  static final String CLEANUP = "org/lazywizard/lazylib/ui/LazyFont$MemoryHandler";
  private static final String INIT = "init(Lcom/fs/starfarer/api/combat/CombatEngineAPI;)V";
  private static final ClassDesc HERE = ClassDesc.of("BootGraphics");
  private static final ClassDesc STORE = CpuTextureStore.class.describeConstable().orElseThrow();
  private static final ClassDesc CPU = ClassDesc.of("CpuTexture");
  private static volatile boolean resources;
  private static volatile Throwable failure;

  public static void register(Instrumentation inst) {
    inst.addTransformer(new BootGraphics());
  }

  public static void requireInstalled() {
    if (!resources || failure != null) throw new IllegalStateException("Boot graphics unavailable", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null) return null;
    try {
      byte[] out = apply(name, input);
      if (out != null) {
        if (RESOURCES.equals(name)) resources = true;
        System.out.println("[Probe] BootGraphics " + name);
      }
      return out;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      e.printStackTrace();
      return null;
    }
  }

  static byte[] apply(String name, byte[] input) {
    return switch (name) {
      case RESOURCES -> edit(input, 3, Set.of("init(Ljava/util/Map;)V"));
      case BATCH -> edit(input, 1, Set.of("<init>(Lcom/fs/graphics/Texture;IZ)V"));
      case SHADERS -> {
        byte[] out = edit(input, 8, Set.of("init()V", "loadShader(Ljava/lang/String;Ljava/lang/String;)I"));
        yield Boolean.getBoolean("noStubs") ? omitDebugCallback(out) : out;
      }
      case GRAPHICS_PLUGIN -> edit(input, 1, Set.of("refresh()V"));
      case APPRO -> edit(input, 1, Set.of("loadSettings()V"));
      case RADAR -> edit(input, 2, Set.of("reloadSettings()V"));
      case WRAPPER -> edit(input, 1, Set.of("init()V"));
      case SCREEN -> edit(input, 2, Set.of("initScreenSize()V"));
      case DATABASE -> {
        byte[] out = edit(input, 5, Set.of("<init>()V"));
        yield Boolean.getBoolean("noStubs") ? boxFlags(out, true) : out;
      }
      case TEXTURES -> edit(input, 7, Set.of("loadTexture(Ljava/lang/String;IZZZZZ)[I"));
      case BOX -> edit(input, 16, Set.of(INIT));
      case BORDER -> edit(input, 6, Set.of("<init>(ZZ)V", "<init>([Lcom/fs/starfarer/api/graphics/SpriteAPI;)V"));
      case HSI -> edit(input, 1, Set.of("createShaderProgram(Ljava/lang/String;Ljava/lang/String;)I"));
      case CAMERA -> edit(input, 1, Set.of("<init>()V"));
      case CLOCK -> edit(input, 1, Set.of("<init>(Z)V"));
      case TEXT -> edit(input, 2,
          Set.of("<init>(Lorg/lazywizard/lazylib/ui/LazyFont;Ljava/lang/String;FFFLjava/awt/Color;)V", "dispose()V"));
      case CLEANUP -> edit(input, 1, Set.of("checkClean()V"));
      case CpuTextureHydro.LOGIC -> edit(input, 2, Set.of(INIT));
      case ROCKS, CpuTextureHydro.DISTANT -> edit(input, 2, Set.of("<clinit>()V"));
      case TERRAIN ->
        edit(input, 4, Set.of("<clinit>()V", "<init>(Ldata/scripts/combat/hydrofoil/CombatLogicScript;)V"));
      default -> name.startsWith(WRAPPER + "$") && Boolean.getBoolean("noStubs") ? boxFlags(input, false) : null;
    };
  }

  // BoxUtil 1.6.3 passes capabilities through GLWrapper.inline_init to its private
  // feature initializers. Keep their calculations and GLState limits. Every use
  // of the missing record must be a boolean read, false on the CPU backend.
  private static byte[] boxFlags(byte[] input, boolean database) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (model.flags().has(java.lang.reflect.AccessFlag.INTERFACE)) return null; // GLWrapper also declares callback interfaces.
    int[] reads = {0};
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
                    else if (pending) {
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
    if (reads[0] == 0 || database && reads[0] != 66)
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

  // LazyFont keeps this id private and logs it on construction and disposal.
  // No VBO storage is needed for string layout. Actual draw calls stay observable.
  private static int textId;
  public static synchronized int newTextId() {
    return ++textId;
  }

  // BoxUtil tests both slots and loads a source for each nonzero id.
  public static void generate(IntBuffer ids) {
    for (int i = ids.position(); i < ids.limit(); i++) ids.put(i, CpuTextureStore.allocate());
  }

  public static void image(int target, int level, int format, int width, int height, int border, int channels, int type,
      ByteBuffer pixels) {
    if (target != 3553 || level != 0) throw new UnsupportedOperationException("texture level " + target + "/" + level);
    CpuTextureStore.define(format, width, height, false);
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

  private static byte[] edit(byte[] input, int expected, Set<String> methods) {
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
                  if (Boolean.getBoolean("noStubs")) b.aconst_null(); // Unused after boxFlags.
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
      // Fixed virtual viewport established by Boot.boot(). Retain all camera calculations.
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
    } else if (owner.equals("org/lwjgl/opengl/GL15") && (name.equals(TEXT) || name.equals(CLEANUP))) {
      switch (method) {
        case "glGenBuffers()I" -> c.invokestatic(HERE, "newTextId", type);
        case "glDeleteBuffers(I)V" -> c.pop();
        default -> {
          return false;
        }
      }
    } else if (owner.equals("org/lwjgl/opengl/GL11") || owner.equals("org/boxutil/define/GLWrapper$Texture")) {
      switch (method) {
        case "glGetString(I)Ljava/lang/String;" -> c.invokestatic(HERE, "rendererInfo", type);
        case "glGetTexLevelParameteri(III)I" -> c.invokestatic(CPU, "dimension", type);
        case "glGenTextures()I" -> c.invokestatic(STORE, "allocate", type);
        case "glGenTextures(Ljava/nio/IntBuffer;)V" -> c.invokestatic(HERE, "generate", type);
        case "glBindTexture(II)V" -> c.invokestatic(CPU, "bind", type);
        case "glTexImage2D(IIIIIIIILjava/nio/ByteBuffer;)V" -> c.invokestatic(HERE, "image", type);
        // Subimage updates cannot change the allocated base-level storage.
        case "glTexSubImage2D(IIIIIIIILjava/nio/ByteBuffer;)V" -> c.pop().pop2().pop2().pop2().pop2();
        case "glTexParameteri(III)V" -> c.pop2().pop();
        default -> {
          return false;
        }
      }
    } else return false;
    return true;
  }
}
