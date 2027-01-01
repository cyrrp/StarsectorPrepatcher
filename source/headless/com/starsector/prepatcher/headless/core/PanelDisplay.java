package com.starsector.prepatcher.headless.core;

import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.stream.Collectors;

/** Resolve the viewport in 2D draw helpers before LWJGL attempts to initialise its native Display. */
final class PanelDisplay {
  private static final ClassDesc COMMANDS = DrawPass.class.describeConstable().orElseThrow();
  private static final MethodTypeDesc CURRENT = MethodTypeDesc.of(COMMANDS);

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (name.startsWith("org/lwjgl/") || !InputQueries.mentionsDisplay(input)) return null;
    return resolve(loader, input);
  }

  private static String metric(InvokeInstruction i) {
    if (i.opcode() != Opcode.INVOKESTATIC || !i.owner().asInternalName().equals(InputQueries.DISPLAY)) return null;
    String key = i.name().stringValue() + i.type().stringValue();
    return switch (key) {
      case "getWidth()I", "getHeight()I", "getPixelScaleFactor()F" -> key;
      default -> null;
    };
  }

  private static boolean projection(MethodModel method) {
    if (method.code().isEmpty()) return false;
    boolean query = false, draw = false;
    for (var e : method.code().orElseThrow()) if (e instanceof InvokeInstruction i) {
      if (metric(i) != null) query = true;
      if (i.opcode() == Opcode.INVOKESTATIC && i.owner().asInternalName().equals("org/lwjgl/opengl/GL11")
          && (i.name().equalsString("glViewport") && i.type().equalsString("(IIII)V")
              || i.name().equalsString("glOrtho") && i.type().equalsString("(DDDDDD)V"))) draw = true;
      if (draw && query) return true;
    }
    return false;
  }

  private static byte[] resolve(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    var methods = model.methods().stream().filter(PanelDisplay::projection).collect(Collectors.toSet());
    if (methods.isEmpty()) return null;
    return cf.transformClass(model, ClassTransform.transformingMethodBodies(methods::contains, (b, e) -> {
      String key = e instanceof InvokeInstruction i ? metric(i) : null;
      if (key == null) {
        b.with(e);
        return;
      }
      b.invokestatic(COMMANDS, "current", CURRENT).ifThenElse(Opcode.IFNONNULL, active -> {
        if (key.equals("getPixelScaleFactor()F")) active.fconst_1();
        else {
          var settings = ClassDesc.of("com.fs.starfarer.api.SettingsAPI");
          active.invokestatic(ClassDesc.of("com.fs.starfarer.api.Global"), "getSettings", MethodTypeDesc.of(settings))
              .invokeinterface(settings, key.equals("getWidth()I") ? "getScreenWidthPixels" : "getScreenHeightPixels",
                  MethodTypeDesc.ofDescriptor("()F")).f2i();
        }
      }, original -> original.with(e));
    }));
  }
}
