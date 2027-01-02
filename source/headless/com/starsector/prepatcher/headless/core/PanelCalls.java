package com.starsector.prepatcher.headless.core;

import static java.lang.constant.ConstantDescs.*;

import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodType;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The local owner has no native GL context, including between render passes. */
final class PanelCalls {
  private static final String GL = "org/lwjgl/opengl/";
  private static final String PROJECTION = "com/fs/graphics/util/B";
  private static final String LISTS = "com/fs/graphics/util/GLListManager";
  private static final ClassDesc PANEL = PanelCommands.class.describeConstable().orElseThrow();
  private static final ClassDesc PASS = DrawPass.class.describeConstable().orElseThrow();
  private static final ClassDesc WORLD = WorldGeometry.class.describeConstable().orElseThrow();
  private static final ClassDesc BUFFER = ClassDesc.of("java.nio.ByteBuffer");
  private static final Map<String, Method> handlers = handlers(PanelState.class, PanelArrays.class);
  private static final Map<String, Method> world = handlers(WorldGeometry.class);
  private static volatile boolean gl11, projections, lists;

  static void require() {
    if (!gl11 || !projections || !lists) throw new IllegalStateException("RC10 panel recorder not installed");
  }

  private static Map<String, Method> handlers(Class<?>... types) {
    var map = new HashMap<String, Method>();
    for (var type : types) {
      for (var m : type.getDeclaredMethods()) {
        if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())) continue;
        var key = m.getName() + MethodType.methodType(m.getReturnType(), m.getParameterTypes()).descriptorString();
        if (map.put(key, m) != null) throw new IllegalStateException("Duplicate drawing handler " + key);
      }
    }
    return map;
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (LISTS.equals(name)) return displayLists(input);
    if (PROJECTION.equals(name)) return projections(input);
    if (!name.startsWith(GL)) return PanelDisplay.apply(loader, name, input);
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var required = new HashMap<String, PanelOp>();
    for (var op : PanelOp.values()) if (op.owner.equals(name)) required.put(op.method + op.descriptor, op);
    // The owner resolves the client stack, just as it resolves the array pointers.
    if (name.equals(GL + "GL11")) {
      required.put("glPushClientAttrib(I)V", null);
      required.put("glPopClientAttrib()V", null);
    }
    var plan = new HashMap<MethodModel, MethodTransform>();
    for (var m : model.methods()) {
      if (!m.flags().has(AccessFlag.PUBLIC) || !m.flags().has(AccessFlag.STATIC) || m.code().isEmpty()) continue;
      String method = m.methodName().stringValue(), descriptor = m.methodType().stringValue();
      var op = required.remove(method + descriptor);
      if (op == null && !method.startsWith("gl")) continue;
      String handler = switch (method) {
        case "glUseProgramObjectARB" -> "glUseProgram";
        case "glBindFramebufferEXT" -> "glBindFramebuffer";
        case "glGenFramebuffersEXT" -> "glGenFramebuffers";
        case "glDeleteFramebuffersEXT" -> "glDeleteFramebuffers";
        default -> method;
      };
      var call = handlers.get(handler + descriptor);
      String label = name.substring(name.lastIndexOf('/') + 1) + "." + method + descriptor;
      plan.put(m, (mb, entry) -> {
        if (entry instanceof CodeModel) mb.withCode(b -> {
          var type = m.methodTypeSymbol();
          b.invokestatic(PASS, "current", MethodTypeDesc.of(PASS)).dup().ifThen(Opcode.IFNONNULL,
              c -> record(c, type, op, call, label));
          // A plugin can issue GL commands from advance() or its constructor.
          // Reuse the normal unsupported-call result when no pass owns them.
          if (op == PanelOp.glBindTexture)
            b.pop().iload(0).iload(1).invokestatic(PANEL, "bindTexture", type).return_();
          else record(b, type, null, null, "outside draw pass " + label);
        });
        else mb.with(entry);
      });
    }
    if (!required.isEmpty()) throw new IllegalStateException("Missing RC10 " + name + " " + required.keySet());
    if (plan.isEmpty()) return null;
    byte[] result = cf.transformClass(model, (b, e) -> {
      if (e instanceof MethodModel m && plan.containsKey(m))
        b.transformMethod(m, plan.get(m));
      else b.with(e);
    });
    if (name.equals(GL + "GL11")) gl11 = true;
    return result;
  }

  // Record RC10's own GL calls, including the attribute push. Only skip the
  // final reset to the hidden display's viewport while a draw pass is active.
  private static byte[] projections(byte[] input) {
    var cf = ClassFile.of();
    var signatures = Set.of("(FFF)V", "(FFFFF)V");
    int[] matches = {0};
    byte[] result = cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("o00000") && signatures.contains(m.methodType().stringValue()), (b, e) -> {
          b.with(e);
          if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals(GL + "GL11")
              && i.name().equalsString("glTranslatef") && i.type().equalsString("(FFF)V")) {
            matches[0]++;
            b.invokestatic(PASS, "current", MethodTypeDesc.of(PASS)).ifThen(Opcode.IFNONNULL, CodeBuilder::return_);
          }
        }));
    if (matches[0] != 2) throw new IllegalStateException("Unexpected RC10 projection setup");
    projections = true;
    return result;
  }

  private static byte[] displayLists(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    String token = "L" + LISTS + "$GLListToken;";
    var entries = Set.of("callList(" + token + ")Z", "beginList()" + token, "endList()V");
    var guards = new HashSet<MethodModel>();
    for (var m : model.methods()) {
      if (!entries.contains(m.methodName().stringValue() + m.methodType().stringValue())) continue;
      var code = m.code().orElseThrow().elementStream().filter(Instruction.class::isInstance).iterator();
      if (code.next() instanceof FieldInstruction field && field.opcode() == Opcode.GETSTATIC
          && field.owner().asInternalName().equals(LISTS) && field.name().equalsString("suspend")
          && field.type().equalsString("Z")
          && code.next() instanceof Instruction branch && branch.opcode() == Opcode.IFEQ)
        guards.add(m);
    }
    if (guards.size() != entries.size()) throw new IllegalStateException("Missing RC10 display list guards");
    var result = cf.transformClass(model, ClassTransform.transformingMethodBodies(guards::contains,
        CodeTransform.ofStateful(() -> new CodeTransform() {
          private boolean first = true;
          public void accept(CodeBuilder b, CodeElement e) {
            if (first && e instanceof Instruction) {
              b.invokestatic(PASS, "suspendLists", MethodTypeDesc.of(CD_boolean));
              first = false;
            } else b.with(e);
          }
        })));
    lists = true;
    return result;
  }

  private static void invoke(CodeBuilder b, ClassDesc owner, Method method, MethodTypeDesc type) {
    for (int i = 0; i < type.parameterCount(); i++)
      b.loadLocal(TypeKind.from(type.parameterType(i)), b.parameterSlot(i));
    b.invokevirtual(owner, method.getName(), type);
  }

  // Variable payloads always end with the source Buffer. Pass the original
  // dimensions and strides to the copier, including the two-slot double signatures.
  private static void payload(CodeBuilder b, PanelOp op) {
    var data = ClassDesc.of("java.nio.Buffer");
    switch (op) {
      case glBitmap, glPolygonStipple, glDrawPixelsBytes, glDrawPixelsShorts, glDrawPixelsInts -> {
        if (op == PanelOp.glPolygonStipple) b.loadConstant(32).loadConstant(32);
        else b.iload(0).iload(1);
        if (op == PanelOp.glBitmap || op == PanelOp.glPolygonStipple)
          b.iconst_0().loadConstant(org.lwjgl.opengl.GL11.GL_BITMAP);
        else b.iload(2).iload(3);
        b.invokestatic(PANEL, "pixels", MethodTypeDesc.of(BUFFER, BUFFER, data, CD_int, CD_int, CD_int, CD_int));
      }
      case glMap1f, glMap1d, glMap2f, glMap2d -> {
        b.iload(0).iload(b.parameterSlot(3)).iload(b.parameterSlot(4));
        if (op == PanelOp.glMap1f || op == PanelOp.glMap1d) b.iconst_0().iconst_1();
        else b.iload(b.parameterSlot(7)).iload(b.parameterSlot(8));
        b.invokestatic(PANEL, "points", MethodTypeDesc.of(BUFFER, BUFFER, data, CD_int, CD_int, CD_int, CD_int, CD_int));
      }
      default -> b.loadConstant(op.elements).invokestatic(PANEL, "copy", MethodTypeDesc.of(BUFFER, BUFFER, data, CD_int));
    }
  }

  private static void record(CodeBuilder b, MethodTypeDesc type, PanelOp op, Method call, String label) {
    int pass = b.allocateLocal(TypeKind.REFERENCE);
    b.astore(pass);
    if (call != null) {
      var owner = call.getDeclaringClass().describeConstable().orElseThrow();
      if (op == PanelOp.glPopMatrix || op == PanelOp.glPopAttrib)
        b.aload(pass).getfield(PASS, "state", owner)
            .invokevirtual(owner, op == PanelOp.glPopMatrix ? "emptyMatrixStack" : "emptyAttributes",
                MethodTypeDesc.of(CD_boolean)).ifThen(CodeBuilder::return_);
      b.aload(pass).getfield(PASS, call.getDeclaringClass() == PanelState.class ? "state" : "arrays", owner);
      invoke(b, owner, call, type);
    }
    if (op != null) {
      if (op == PanelOp.glBegin || op == PanelOp.glEnd || op.method.startsWith("glVertex")
          || op.method.startsWith("glRect") || op.method.startsWith("glEval") || op == PanelOp.glClear
          || op.method.equals("glDrawPixels") || op == PanelOp.glCopyPixels || op == PanelOp.glBitmap)
        b.aload(pass).invokevirtual(PASS, switch (op) {
          case glClear -> "offscreen";
          case glCopyPixels -> "copyBlocked";
          default -> "blocked";
        }, MethodTypeDesc.of(CD_boolean)).ifThen(CodeBuilder::return_);
      // Both destinations see the same state, queries, client arrays and skipped targets.
      // World vertices stay on the owner and are never written to the panel command buffer.
      Method emit = world.get(op.method + op.descriptor);
      b.aload(pass).instanceOf(WORLD).ifThen(c -> {
        if (emit != null) invoke(c.aload(pass).checkcast(WORLD), WORLD, emit, type);
        else if (call == null && op != PanelOp.glHint)
          c.loadConstant("world " + label).invokestatic(PASS, "unsupported", MethodTypeDesc.of(CD_void, CD_String));
        c.return_();
      });
      // Eight bytes cover every fixed argument or vector component. Variable payloads reserve their own range.
      int space = 1 + 8 * (type.parameterCount() + Math.max(op.elements, 0));
      b.aload(pass).checkcast(PANEL).loadConstant(space).invokevirtual(PANEL, "reserve", MethodTypeDesc.of(BUFFER, CD_int))
          .loadConstant(op.ordinal()).invokevirtual(BUFFER, "put", MethodTypeDesc.of(BUFFER, CD_byte));
      for (int i = 0; i < type.parameterCount(); i++) {
        var param = type.parameterType(i);
        var kind = TypeKind.from(param);
        if (op == PanelOp.glBindTexture && i == 1)
          b.aload(pass).checkcast(PANEL).iload(1).invokevirtual(PANEL, "texture", MethodTypeDesc.of(CD_int, CD_int));
        else b.loadLocal(kind, b.parameterSlot(i));
        if (kind == TypeKind.REFERENCE) {
          payload(b, op);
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
