package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.HudCommands;
import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import org.lwjgl.util.vector.Vector2f;

import static java.lang.constant.ConstantDescs.*;

/** Read initial GraphicsLib 1.12.4 requests before the disabled shader drops them. */
public final class RippleCapture {
  private static final String PKG = "org/dark/shaders/distortion/";
  static final String TARGET = PKG + "DistortionShader";

  private RippleCapture() {}

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var add = model.methods().stream().filter(m -> m.methodName().equalsString("addDistortion")
        && m.methodType().equalsString("(L" + PKG + "DistortionAPI;)V")
        && m.flags().has(AccessFlag.STATIC) && m.code().isPresent()).findFirst().orElseThrow();
    return cf.transformClass(model, ClassTransform.transformingMethodBodies(add::equals, new CodeTransform() {
      @Override public void atStart(CodeBuilder b) {
        var next = b.newLabel();
        var type = ClassDesc.ofInternalName(PKG + "RippleDistortion");
        var vector = Vector2f.class.describeConstable().orElseThrow();
        int r = b.allocateLocal(TypeKind.REFERENCE);
        // Compare class identity in the shader's own loader. Never dispatch to mod overrides.
        b.invokestatic(HudCommands.class.describeConstable().orElseThrow(), "acceptsRipple", MethodTypeDesc.of(CD_boolean))
            .ifeq(next).aload(0).ifnull(next).aload(0).invokevirtual(CD_Object, "getClass", MethodTypeDesc.of(CD_Class))
            .ldc(type).if_acmpne(next).aload(0).checkcast(type).astore(r)
            .aload(r).invokevirtual(type, "getLocation", MethodTypeDesc.of(vector))
            .aload(r).invokevirtual(type, "getVelocity", MethodTypeDesc.of(vector));
        String[] fields = {"Size", "DeltaSize", "MaxSize", "Intensity", "DeltaIntensity", "MaxIntensity",
            "CurrentFrame", "FrameRate", "ArcStart", "ArcEnd", "ArcAttenuationWidth", "RemainingLifetime",
            "AutoFadeSizeTime", "AutoFadeIntensityTime", "AutoAnimateFrameStart", "AutoAnimateFrameRate"};
        for (String field : fields) b.aload(r).invokevirtual(type, "get" + field, MethodTypeDesc.of(CD_float));
        b.aload(r).invokevirtual(type, "isFlipped", MethodTypeDesc.of(CD_boolean))
            .invokestatic(RippleCapture.class.describeConstable().orElseThrow(), "accept", MethodTypeDesc.ofDescriptor(
                "(" + vector.descriptorString().repeat(2) + "F".repeat(fields.length) + "Z)V")).labelBinding(next);
      }

      @Override public void accept(CodeBuilder b, CodeElement e) { b.with(e); }
    }));
  }

  public static void accept(Vector2f p, Vector2f v, float size, float growth, float limit, float power, float slope,
      float maxPower, float frame, float rate, float start, float end, float attenuation, float life,
      float fadeSize, float fadePower, float autoStart, float autoRate, boolean flipped) {
    if (p == null || v == null || life >= 0 || fadeSize != 0 || fadePower != 0 || autoStart != 0 || autoRate != 0
        || size < 0 || growth < 0 || limit < size || (size == 0 && (growth == 0 || limit == 0))
        || power <= 0 || slope >= 0 || frame < 0 || frame >= 60
        || rate <= 0 || !Float.isFinite((60 - frame) / rate)
        || start < 0 || start > 360 || end < 0 || end > 360 || attenuation < 0) return;
    if (!Float.isFinite(p.x) || !Float.isFinite(p.y) || !Float.isFinite(v.x) || !Float.isFinite(v.y)
        || !Float.isFinite(size) || !Float.isFinite(growth) || !Float.isFinite(limit) || !Float.isFinite(power)
        || !Float.isFinite(slope) || !Float.isFinite(maxPower) || !Float.isFinite(frame) || !Float.isFinite(rate)
        || !Float.isFinite(start) || !Float.isFinite(end) || !Float.isFinite(attenuation) || !Float.isFinite(life)) return;
    HudCommands.ripple(new HudCommands.Ripple(p.x, p.y, v.x, v.y, size, growth, limit, power, slope,
        frame, rate, start, end, attenuation, flipped));
  }
}
