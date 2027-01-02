package com.starsector.prepatcher.headless.core;

import java.util.StringJoiner;

/** Build-time only. Decode primitive GL 1.1 arguments in panel wire order. */
public final class PanelCases {
  public static void main(String[] args) {
    for (PanelOp op : PanelOp.values()) {
      if (!op.owner.equals("org/lwjgl/opengl/GL11") || op.elements != 0
          || op == PanelOp.glPushAttrib || op == PanelOp.glPopAttrib
          || op == PanelOp.glTexParameteri || op == PanelOp.glTexParameterf) continue;
      var parameters = new StringJoiner(", ");
      int bytes = 1;
      for (int i = 1; op.descriptor.charAt(i) != ')'; i++) {
        String type = switch (op.descriptor.charAt(i)) {
          case 'B' -> op.method.endsWith("ub") ? "uint8_t" : "int8_t";
          case 'Z' -> "uint8_t";
          case 'S' -> "uint16_t";
          case 'I' -> "int32_t";
          case 'F' -> "float";
          case 'D' -> "double";
          default -> throw new IllegalStateException(op.name());
        };
        String read = "readArg<" + type + ">(p+" + bytes + ")";
        if (op.descriptor.charAt(i) == 'Z') read += " != 0";
        parameters.add(op == PanelOp.glBindTexture && i == 2 ? "ids[id]" : read);
        bytes += switch (type) {
          case "uint8_t", "int8_t" -> 1;
          case "uint16_t" -> 2;
          case "double" -> 8;
          default -> 4;
        };
      }
      System.out.printf("case %d: { if (end-i < %d) return -1; ", op.ordinal(), bytes);
      if (op == PanelOp.glBindTexture)
        System.out.print("auto id=readArg<int32_t>(p+5); if(id<0 || id>=count || (id && !ids[id])) return -1; ");
      System.out.printf("%s(%s); i+=%d; break; }%n", op.method, parameters, bytes);
    }
  }
}
