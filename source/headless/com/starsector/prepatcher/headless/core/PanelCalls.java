package com.starsector.prepatcher.headless.core;

import static java.lang.constant.ConstantDescs.*;

import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodType;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;

/** One dispatch at the LWJGL boundary. The original methods remain live outside a panel pass. */
final class PanelCalls {
  private static final String GL = "org/lwjgl/opengl/";
  private static final String PROJECTION = "com/fs/graphics/util/B";
  private static final ClassDesc PASS = PanelCommands.class.describeConstable().orElseThrow();
  private static final ClassDesc BUFFER = ClassDesc.of("java.nio.ByteBuffer");
  private static final Map<String, Method> handlers = handlers();
  private static volatile boolean gl11, projections;

  static void require() {
    if (!gl11 || !projections) throw new IllegalStateException("RC10 panel recorder not installed");
  }

  private static Map<String, Method> handlers() {
    var map = new HashMap<String, Method>();
    for (var type : new Class<?>[] {PanelState.class, PanelArrays.class}) {
      for (var m : type.getDeclaredMethods()) {
        if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())) continue;
        var key = m.getName() + MethodType.methodType(m.getReturnType(), m.getParameterTypes()).descriptorString();
        if (map.put(key, m) != null) throw new IllegalStateException("Duplicate panel handler " + key);
      }
    }
    return map;
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    boolean projection = PROJECTION.equals(name);
    if (!projection && !name.startsWith(GL)) return PanelDisplay.apply(loader, name, input);
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var required = new HashMap<String, PanelOp>();
    for (var op : PanelOp.values()) if (op.owner.equals(name)) required.put(op.method + op.descriptor, op);
    var plan = new HashMap<MethodModel, CodeTransform>();
    for (var m : model.methods()) {
      if (!m.flags().has(AccessFlag.PUBLIC) || !m.flags().has(AccessFlag.STATIC) || m.code().isEmpty()) continue;
      String method = m.methodName().stringValue(), descriptor = m.methodType().stringValue();
      var op = required.remove(method + descriptor);
      if (op == null && (projection || !method.startsWith("gl"))) continue;
      String handler = projection ? op.name() : switch (method) {
        case "glUseProgramObjectARB" -> "glUseProgram";
        case "glBindFramebufferEXT" -> "glBindFramebuffer";
        case "glGenFramebuffersEXT" -> "glGenFramebuffers";
        case "glDeleteFramebuffersEXT" -> "glDeleteFramebuffers";
        default -> method;
      };
      var call = handlers.get(handler + descriptor);
      String label = name.substring(name.lastIndexOf('/') + 1) + "." + method + descriptor;
      plan.put(m, new CodeTransform() {
        public void atStart(CodeBuilder b) {
          b.invokestatic(PASS, "current", MethodTypeDesc.of(PASS)).dup().ifThenElse(Opcode.IFNONNULL,
              c -> record(c, m.methodTypeSymbol(), op, call, label), CodeBuilder::pop);
        }
        public void accept(CodeBuilder b, CodeElement e) { b.with(e); }
      });
    }
    if (!required.isEmpty()) throw new IllegalStateException("Missing RC10 " + name + " " + required.keySet());
    if (plan.isEmpty()) return null;
    byte[] result = cf.transformClass(model, (b, e) -> {
      if (e instanceof MethodModel m && plan.containsKey(m))
        b.transformMethod(m, MethodTransform.transformingCode(plan.get(m)));
      else b.with(e);
    });
    if (projection) projections = true;
    if (name.equals(GL + "GL11")) gl11 = true;
    return result;
  }

  private static void record(CodeBuilder b, MethodTypeDesc type, PanelOp op, Method call, String label) {
    int pass = b.allocateLocal(TypeKind.REFERENCE);
    b.astore(pass);
    if (call != null) {
      var owner = call.getDeclaringClass().describeConstable().orElseThrow();
      b.aload(pass).getfield(PASS, call.getDeclaringClass() == PanelState.class ? "state" : "arrays", owner);
      for (int i = 0; i < type.parameterCount(); i++)
        b.loadLocal(TypeKind.from(type.parameterType(i)), b.parameterSlot(i));
      b.invokevirtual(owner, call.getName(), type);
    }
    if (op != null) {
      if (op == PanelOp.glBegin || op == PanelOp.glEnd || op.method.startsWith("glVertex")
          || op.method.startsWith("glRect") || op == PanelOp.glClear)
        b.aload(pass).invokevirtual(PASS, op == PanelOp.glClear ? "offscreen" : "blocked",
            MethodTypeDesc.of(CD_boolean)).ifThen(CodeBuilder::return_);
      b.aload(pass).getfield(PASS, "commands", BUFFER)
          .loadConstant(op.ordinal()).invokevirtual(BUFFER, "put", MethodTypeDesc.of(BUFFER, CD_byte));
      for (int i = 0; i < type.parameterCount(); i++) {
        var param = type.parameterType(i);
        var kind = TypeKind.from(param);
        if (op == PanelOp.glBindTexture && i == 1)
          b.aload(pass).iload(1).invokevirtual(PASS, "texture", MethodTypeDesc.of(CD_int, CD_int));
        else b.loadLocal(kind, b.parameterSlot(i));
        if (kind == TypeKind.REFERENCE) {
          b.loadConstant(op.elements).invokestatic(PASS, "copy",
              MethodTypeDesc.of(BUFFER, BUFFER, ClassDesc.of("java.nio.Buffer"), CD_int));
        } else {
          var put = switch (kind) {
            case BYTE, BOOLEAN -> "put";
            case SHORT -> "putShort";
            case INT -> "putInt";
            case FLOAT -> "putFloat";
            case DOUBLE -> "putDouble";
            default -> throw new IllegalArgumentException("Invalid panel field in " + label);
          };
          b.invokevirtual(BUFFER, put, MethodTypeDesc.of(BUFFER, kind == TypeKind.BOOLEAN ? CD_byte : param));
        }
      }
      b.pop();
    } else if (call == null) {
      b.loadConstant(label).invokestatic(PASS, "unsupported", MethodTypeDesc.of(CD_void, CD_String));
      // A shader or readback must never enter a native context on the owner thread.
      switch (TypeKind.from(type.returnType())) {
        case VOID -> { }
        case FLOAT -> b.fconst_0();
        case DOUBLE -> b.dconst_0();
        case LONG -> b.lconst_0();
        case REFERENCE -> {
          if (type.returnType().equals(CD_String)) b.loadConstant("");
          else b.aconst_null();
        }
        default -> b.loadConstant(label.contains(".glGetUniformLocation") ? -1 : 0);
      }
    }
    b.return_(TypeKind.from(type.returnType()));
  }
}
