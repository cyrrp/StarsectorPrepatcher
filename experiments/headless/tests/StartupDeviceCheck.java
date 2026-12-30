import com.starsector.prepatcher.agent.RepairFixture;
import com.starsector.prepatcher.headless.core.StartupDevice;
import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.*;
import java.util.Arrays;
import java.util.List;

/** Real RC10 bytes, no application agent and no initialized game classes. */
final class StartupDeviceCheck {
  private static final ClassFile CF = ClassFile.of();

  private static void reject(String name, byte[] input) {
    try {
      StartupDevice.apply(name, input);
      throw new AssertionError("Unexpected device operation accepted in " + name);
    } catch (IllegalStateException expected) {}
  }

  private static void check(String name, String target) throws Exception {
    byte[] raw;
    try (var in = StartupDeviceCheck.class.getResourceAsStream("/" + name + ".class")) {
      raw = in.readAllBytes();
    }
    var out = StartupDevice.apply(name, raw);
    var errors = CF.verify(RepairFixture.apply(name, out));
    if (!errors.isEmpty()) throw errors.getFirst();
    reject(name, out);
    var model = CF.parse(raw);
    var after = CF.parse(out).methods();
    int changed = 0;
    for (int i = 0; i < model.methods().size(); i++) {
      var m = model.methods().get(i);
      if (m.code().isEmpty()) continue;
      if (Arrays.equals(((CodeAttribute) m.code().get()).codeArray(),
          ((CodeAttribute) after.get(i).code().orElseThrow()).codeArray())) continue;
      if (!target.equals(m.methodName().stringValue() + m.methodType())) throw new AssertionError(m);
      changed++;
    }
    if (changed != 1) throw new AssertionError(name);

    // Keep the number of calls, but change the timer destination, window query or GL parameter.
    reject(name, CF.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> target.equals(m.methodName().stringValue() + m.methodType()), (b, e) -> {
          if (e instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
              && StartupDevice.TIMERS.contains(name) && List.of("J", "D").contains(f.type().stringValue()))
            b.putstatic(f.owner().asSymbol(), "anotherScale", f.typeSymbol());
          else if (e instanceof InvokeInstruction i && i.name().equalsString("isCloseRequested"))
            b.invokestatic(i.owner().asSymbol(), "isFullscreen", i.typeSymbol());
          else if (e instanceof ConstantInstruction k && Integer.valueOf(7939).equals(k.constantValue())) b.ldc(7938);
          else b.with(e);
        })));
  }

  public static void main(String[] args) throws Exception {
    for (String name : StartupDevice.TIMERS) check(name, "<clinit>()V");
    check(StartupDevice.RESOURCES, "init(Ljava/util/Map;)V");
    check(StartupDevice.BATCH, "<init>(Lcom/fs/graphics/Texture;IZ)V");
    if (StartupDevice.apply("org/lwjgl/Sys", new byte[0]) != null) throw new AssertionError("Touched LWJGL");
    System.out.println("PASS RC10 timers, loading window and VBO extension query");
  }
}
