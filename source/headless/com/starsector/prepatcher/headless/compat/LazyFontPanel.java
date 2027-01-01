package com.starsector.prepatcher.headless.compat;

import static com.starsector.prepatcher.headless.core.PanelOp.*;

import com.starsector.prepatcher.headless.core.PanelCommands;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.nio.FloatBuffer;

/** Replay the actual LazyFont glyph quads in each independent UI frame, including cached strings. */
public final class LazyFontPanel {
  private static final String GLYPHS = "prepatcher$glyphs";
  private static final ClassDesc BUFFER = FloatBuffer.class.describeConstable().orElseThrow();

  private LazyFontPanel() {}

  public static void draw(int mode, int first, int count, FloatBuffer data) {
    var out = PanelCommands.output();
    if (out == null || count == 0) return;
    int stride = data.remaining() / count;
    if (mode != 7 || first != 0 || stride != 4 && stride != 8 || data.remaining() != count * stride)
      throw new IllegalStateException("Unexpected LazyFont glyph layout");
    out.put((byte) glBegin.ordinal()).putInt(mode);
    for (int i = data.position(); i < data.limit(); i += stride) {
      // LazyLib appends RGBA only for spans with individual colours. Otherwise its glColor sets the base.
      if (stride == 8) out.put((byte) glColor4f.ordinal()).putFloat(data.get(i + 4)).putFloat(data.get(i + 5))
          .putFloat(data.get(i + 6)).putFloat(data.get(i + 7));
      out.put((byte) glTexCoord2f.ordinal()).putFloat(data.get(i)).putFloat(data.get(i + 1));
      out.put((byte) glVertex2f.ordinal()).putFloat(data.get(i + 2)).putFloat(data.get(i + 3));
    }
    out.put((byte) glEnd.ordinal());
  }

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var text = model.thisClass().asSymbol();
    var self = LazyFontPanel.class.describeConstable().orElseThrow();
    int[] edits = {0, 0};
    var plan = ClassTransform.transformingMethods((mb, item) -> {
      if (!(item instanceof CodeModel body)) {
        mb.with(item);
        return;
      }
      var method = body.parent().orElseThrow();
      var sig = method.methodName().stringValue() + method.methodType().stringValue();
      boolean upload = sig.equals("triggerRebuildIfNeeded()Z");
      if (!upload && !sig.equals("drawInternal(FFF)V")) {
        mb.with(item);
        return;
      }
      mb.transformCode(body, (b, e) -> {
        if (!(e instanceof InvokeInstruction i) || !i.owner().asInternalName().startsWith("org/lwjgl/opengl/")) {
          b.with(e);
          return;
        }
        switch (i.owner().asInternalName().substring("org/lwjgl/opengl/".length()) + "." + i.name() + i.type()) {
          case "GL15.glBindBuffer(II)V" -> b.pop2();
          // triggerRebuildIfNeeded creates, fills and flips a fresh FloatBuffer even for getWidth outside drawing.
          case "GL15.glBufferData(ILjava/nio/FloatBuffer;I)V" ->
            b.pop().aload(0).swap().putfield(text, GLYPHS, BUFFER).pop();
          case "GL11.glDrawArrays(III)V" -> b.aload(0).getfield(text, GLYPHS, BUFFER)
              .invokestatic(self, "draw", i.typeSymbol().insertParameterTypes(3, BUFFER));
          case "GL11.glPushClientAttrib(I)V", "GL11.glEnableClientState(I)V" -> b.pop();
          case "GL11.glPopClientAttrib()V" -> {}
          case "GL11.glColorPointer(IIIJ)V", "GL11.glVertexPointer(IIIJ)V", "GL11.glTexCoordPointer(IIIJ)V" ->
            b.pop2().pop2().pop();
          default -> {
            b.with(i);
            return;
          }
        }
        edits[upload ? 0 : 1]++;
      });
    });
    byte[] out = cf.transformClass(model, plan.andThen(ClassTransform.endHandler(
        b -> b.withField(GLYPHS, BUFFER, ClassFile.ACC_PRIVATE | ClassFile.ACC_TRANSIENT | ClassFile.ACC_SYNTHETIC))));
    if (edits[0] != 3 || edits[1] != 13) throw new IllegalStateException("Unexpected LazyFont VBO operations");
    return out;
  }
}
