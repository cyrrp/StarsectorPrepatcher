import com.starsector.prepatcher.headless.core.FacingGuard;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.Random;
import java.util.jar.JarFile;
import static java.lang.classfile.ClassFile.ACC_PUBLIC;
import static java.lang.classfile.ClassFile.ACC_STATIC;

final class FacingCheck {
  // Execute the two actual loop bodies isolated from engine statics. Return the value
  // that would be stored by BaseEntity.setFacing instead of writing to a game object.
  private static MethodHandle isolate(byte[] input) throws Exception {
    var cf = ClassFile.of();
    var body = cf.parse(input).methods().stream()
        .filter(m -> m.methodName().equalsString("setFacing") && m.methodType().equalsString("(F)V"))
        .findFirst().orElseThrow().code().orElseThrow();
    var bytes = cf.build(ClassDesc.of("IsolatedFacing"),
        c -> c.withMethodBody("run", MethodTypeDesc.ofDescriptor("(IF)F"), ACC_PUBLIC | ACC_STATIC, b -> {
          for (var element : body) {
            if (element instanceof Instruction i) {
              if (i.opcode() == Opcode.ALOAD_0 || i.opcode() == Opcode.RETURN) continue;
              if (i instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESPECIAL) {
                b.freturn();
                continue;
              }
            }
            if (element instanceof Instruction || element instanceof java.lang.classfile.instruction.LabelTarget)
              b.with(element);
          }
        }));
    var loaded = MethodHandles.lookup().defineHiddenClass(bytes, true);
    return loaded.findStatic(loaded.lookupClass(), "run", MethodType.methodType(float.class, int.class, float.class));
  }

  private static void same(MethodHandle stock, MethodHandle checked, float x) throws Throwable {
    float a = (float) stock.invokeExact(0, x), b = (float) checked.invokeExact(0, x);
    if (Float.floatToRawIntBits(a) != Float.floatToRawIntBits(b)) throw new AssertionError(x);
  }

  public static void main(String[] args) throws Throwable {
    try (var jar = new JarFile(Path.of(args[0]).toFile())) {
      byte[] ship = jar.getInputStream(jar.getEntry(FacingGuard.SHIP + ".class")).readAllBytes();
      var stock = isolate(ship);
      FacingGuard.check(false);
      try {
        FacingGuard.check(true);
        throw new AssertionError("Missing guard accepted");
      } catch (IllegalStateException expected) {}
      var changed = FacingGuard.apply(ship);
      var guarded = isolate(changed);
      FacingTrace.apply(changed, false);
      FacingTrace.apply(jar.getInputStream(jar.getEntry(FacingTrace.BASE + ".class")).readAllBytes(), true);
      for (float x : new float[]{-0f, 0f, -360f, 360f, -720f, 720f, -1234f, Math.nextUp(360f), Float.NaN,
          Float.NEGATIVE_INFINITY, Float.MIN_VALUE, Math.nextDown(0x1p33f), 0x1p33f})
        same(stock, guarded, x);
      var rng = new Random(32);
      for (int i = 0; i < 10000; i++) same(stock, guarded, rng.nextFloat(-100_000, 100_000));
      FacingGuard.check(true);
      for (float stuck : new float[]{Math.nextUp(0x1p33f), Float.MAX_VALUE, Float.POSITIVE_INFINITY}) {
        if (stuck - 360f != stuck) throw new AssertionError(stuck);
        try {
          float ignored = (float) guarded.invokeExact(0, stuck);
          throw new AssertionError(ignored);
        } catch (IllegalStateException expected) {
          if (!expected.getMessage().contains(Float.toHexString(stuck))) throw new AssertionError(expected);
          same(stock, guarded, 721f);
          for (boolean required : new boolean[]{false, true}) {
            try {
              FacingGuard.check(required);
              throw new AssertionError("Caught failure no longer visible");
            } catch (IllegalStateException retained) {
              if (retained != expected) throw new AssertionError(retained);
            }
          }
        }
      }
    }
    System.out.println("Ship.setFacing matched 10013 terminating inputs, 3 non-progressing loops rejected");
  }
}
