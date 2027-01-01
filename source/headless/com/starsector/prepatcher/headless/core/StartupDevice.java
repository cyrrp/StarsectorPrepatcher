package com.starsector.prepatcher.headless.core;

import static java.lang.constant.ConstantDescs.*;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** RC10 consumers of the loading window, extension list and timer resolution. No LWJGL class is changed. */
public final class StartupDevice {
  public static final String RESOURCES = "com/fs/starfarer/loading/ResourceLoaderState";
  public static final String BATCH = "com/fs/graphics/F";
  public static final String GRID = "com/fs/starfarer/combat/E/G";
  public static final String GRAPHICS = "com/fs/graphics/util/B";
  private static final String PROFILER = "com/fs/profiler/Profiler";
  public static final Set<String> TIMERS = Set.of(GRID, GRAPHICS, PROFILER);

  private static final String INIT = "init(Ljava/util/Map;)V";
  private static final ClassDesc HERE = StartupDevice.class.describeConstable().orElseThrow();
  private static final MethodTypeDesc BG = MethodTypeDesc.of(CD_void, CD_Object);
  private static final MethodTypeDesc BAR = MethodTypeDesc.of(CD_void, CD_Object, CD_float);

  private StartupDevice() {}

  /** Bind only for a live client. The loader class can be resolved before the owner starts. */
  @FunctionalInterface
  public interface Screen {
    void draw(Object loader, float fraction) throws Exception;
  }

  public static final ScopedValue<Screen> SCREEN = ScopedValue.newInstance();

  public static void progress(Object loader) throws Exception {
    progress(loader, 0f);
  }

  public static void progress(Object loader, float fraction) throws Exception {
    if (SCREEN.isBound()) SCREEN.get().draw(loader, fraction);
  }

  /** Apply before defining an RC10 consumer. Unrelated classes return null. */
  public static byte[] apply(String name, byte[] input) {
    return apply(name, input, false);
  }

  /** For an external device that handles the window itself. Keep both VSync calls and its close query. */
  public static byte[] omitLoadingScreen(byte[] input) {
    return apply(RESOURCES, input, true);
  }

  private static byte[] apply(String name, byte[] input, boolean keepWindow) {
    if (name == null) return null;
    String method = switch (name) {
      case RESOURCES -> INIT;
      case BATCH -> "<init>(Lcom/fs/graphics/Texture;IZ)V";
      case GRID, GRAPHICS, PROFILER -> "<clinit>()V";
      default -> null;
    };
    if (method == null) return null;
    var cf = ClassFile.of();
    var model = cf.parse(input);
    require(model.thisClass().asInternalName().equals(name), name);
    var before = instructions(model, method);
    var sites = new ArrayList<Integer>();
    int draws = 0;
    for (int i = 0; i < before.size(); i++) {
      if (!(before.get(i) instanceof InvokeInstruction call)) continue;
      if (RESOURCES.equals(name) && drawing(call)) {
        require(call.opcode() == Opcode.INVOKEVIRTUAL && (draws++ == 0
            ? call.name().equalsString("renderBg") && call.type().equalsString("()V")
            : call.name().equalsString("renderProgress") && call.type().equalsString("(F)V")), name);
        continue;
      }
      if (!deviceCall(call)) continue;
      require(call.opcode() == Opcode.INVOKESTATIC, name);
      String target = call.owner().asInternalName() + "." + call.name() + call.type();
      switch (name) {
        case RESOURCES -> require(target.equals(sites.size() == 1
            ? "org/lwjgl/opengl/Display.isCloseRequested()Z" : "org/lwjgl/opengl/Display.setVSyncEnabled(Z)V"), name);
        case BATCH -> require(target.equals("org/lwjgl/opengl/GL11.glGetString(I)Ljava/lang/String;")
            && i > 0 && constant(before.get(i - 1), 7939), name);
        default -> require(target.equals("org/lwjgl/Sys.getTimerResolution()J"), name);
      }
      sites.add(i);
    }
    require(sites.size() == (RESOURCES.equals(name) ? 3 : 1), name);
    if (TIMERS.contains(name)) checkScale(name, before, sites.getFirst());
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> matches(m, method), (b, e) -> {
      if (RESOURCES.equals(name) && e instanceof InvokeInstruction draw && drawing(draw)) {
        boolean bg = draw.name().equalsString("renderBg");
        if (!keepWindow) b.invokestatic(HERE, "progress", bg ? BG : BAR);
        else if (bg) b.pop();
        else b.pop2();
      } else if (keepWindow || !(e instanceof InvokeInstruction call) || !deviceCall(call)) b.with(e);
      else if (RESOURCES.equals(name)) {
        // Preserve evaluation of both VSync arguments. No window can request shutdown.
        if (call.name().equalsString("isCloseRequested")) b.iconst_0();
        else b.pop();
      } else if (BATCH.equals(name)) b.pop().ldc(""); // GL_EXTENSIONS, including the VBO check
      else b.ldc(1000L);
    }));
    var after = instructions(cf.parse(out), method);
    int first = sites.getFirst();
    require(after.size() == before.size() + (BATCH.equals(name) ? 1 : 0)
        && (keepWindow || after.stream().noneMatch(i -> i instanceof InvokeInstruction call && deviceCall(call))), name);
    switch (name) {
      case RESOURCES -> {
        require(draws == 5 && omittedLoadingCalls(after) == draws, name);
        if (!keepWindow) require(after.get(first).opcode() == Opcode.POP
            && after.get(sites.get(1)).opcode() == Opcode.ICONST_0 && after.get(sites.get(2)).opcode() == Opcode.POP, name);
      }
      case BATCH -> require(after.get(first).opcode() == Opcode.POP && constant(after.get(first + 1), ""), name);
      default -> {
        require(constant(after.get(first), 1000L), name);
        checkScale(name, after, first);
      }
    }
    return out;
  }

  private static boolean drawing(InvokeInstruction call) {
    return call.owner().asInternalName().equals(RESOURCES) && call.name().stringValue().startsWith("render");
  }

  /** Recheck the loading calls after later transformations, irrespective of changes to instruction offsets. */
  public static int omittedLoadingCalls(ClassModel model) {
    return omittedLoadingCalls(instructions(model, INIT));
  }

  private static boolean observed(Instruction op, MethodTypeDesc type) {
    return op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asSymbol().equals(HERE) && i.name().equalsString("progress") && i.typeSymbol().equals(type);
  }

  private static int omittedLoadingCalls(List<Instruction> code) {
    int backgrounds = 0, progress = 0;
    Instruction last = null;
    for (var op : code) {
      if (op instanceof InvokeInstruction call && drawing(call)) return 0;
      if (last instanceof LoadInstruction load && load.slot() == 0
          && (op.opcode() == Opcode.POP || observed(op, BG))) backgrounds++;
      if (last != null && last.opcode() == Opcode.FDIV
          && (op.opcode() == Opcode.POP2 || observed(op, BAR))) progress++;
      last = op;
    }
    return backgrounds == 1 ? backgrounds + progress : 0;
  }

  private static boolean deviceCall(InvokeInstruction call) {
    return switch (call.owner().asInternalName()) {
      case "org/lwjgl/Sys", "org/lwjgl/opengl/Display", "org/lwjgl/opengl/GL11" -> true;
      default -> false;
    };
  }

  private static void checkScale(String name, List<Instruction> code, int at) {
    String field = switch (name) {
      case GRID -> "ticksPS";
      case PROFILER -> "õ00000";
      default -> "o00000";
    };
    if (GRID.equals(name)) require(at > 0 && at == code.size() - 3 && code.getLast().opcode() == Opcode.RETURN, name);
    if (PROFILER.equals(name)) require(code.get(++at).opcode() == Opcode.L2D, name);
    require(code.get(at + 1) instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
        && f.owner().asInternalName().equals(name) && f.name().equalsString(field)
        && f.type().equalsString(PROFILER.equals(name) ? "D" : "J"), name);
  }

  private static boolean constant(Instruction op, Object value) {
    return op instanceof ConstantInstruction k && value.equals(k.constantValue());
  }

  private static boolean matches(MethodModel m, String method) {
    return method.equals(m.methodName().stringValue() + m.methodType());
  }

  private static List<Instruction> instructions(ClassModel model, String method) {
    return model.methods().stream().filter(m -> matches(m, method)).findFirst().orElseThrow().code().orElseThrow()
        .elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
  }

  private static void require(boolean valid, String name) {
    if (!valid) throw new IllegalStateException("Unexpected RC10 device operation in " + name);
  }
}
