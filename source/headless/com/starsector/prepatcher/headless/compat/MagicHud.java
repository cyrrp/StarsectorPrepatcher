package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.DrawPass;
import com.starsector.prepatcher.headless.core.PanelCommands;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

/** Suppress only the two known status-bar renderers when no HUD is attached. */
public final class MagicHud {
  private static final Map<String, String> UI = Map.of("data/scripts/util/MagicUIInternal$Companion",
      "1bc05445b23033f355bdfbef5d6fe8b8c92a480f887a9d88b1ccbc259be59693", "org/magiclib/util/MagicUIInternal$Companion",
      "7237d8b47e7c2531e08e9f31da8964caef369585cd925f39a285604e6314a91b");

  private MagicHud() {}

  public static byte[] apply(String name, byte[] input) throws NoSuchAlgorithmException {
    String expected = UI.get(name);
    if (expected == null) return null;
    if (!expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input))))
      throw new IllegalStateException("Unknown MagicUI class");
    // These two companion methods contain solely if(OpenGL15) drawStatusBarMap().
    var cf = ClassFile.of();
    int[] checks = {0, 0};
    var out = cf.transformClass(cf.parse(input), ClassTransform.transformingMethods(
        m -> m.methodName().equalsString("callRenderMethods$MagicLib") && m.methodType().equalsString("()V"),
        (mb, e) -> {
          if (e instanceof CodeModel body) {
            mb.transformCode(body, (b, op) -> {
              if (op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                  && i.owner().asInternalName().equals("org/lwjgl/opengl/GLContext")
                  && i.name().equalsString("getCapabilities")
                  && i.type().equalsString("()Lorg/lwjgl/opengl/ContextCapabilities;")) {
                checks[0]++;
                var pass = DrawPass.class.describeConstable().orElseThrow();
                b.invokestatic(pass, "current", MethodTypeDesc.of(pass));
              } else if (op instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
                  && f.owner().asInternalName().equals("org/lwjgl/opengl/ContextCapabilities")
                  && f.name().equalsString("OpenGL15") && f.type().equalsString("Z")) {
                checks[1]++;
                b.instanceOf(PanelCommands.class.describeConstable().orElseThrow());
              } else b.with(op);
            });
          } else mb.with(e);
        }));
    if (checks[0] != 1 || checks[1] != 1)
      throw new IllegalStateException("Expected one MagicUI capability check");
    return out;
  }
}
