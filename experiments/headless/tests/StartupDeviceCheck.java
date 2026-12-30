import com.starsector.prepatcher.agent.RepairFixture;
import com.starsector.prepatcher.headless.core.StartupDevice;
import com.starsector.prepatcher.headless.core.PluginOrder;
import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.*;
import java.util.ArrayList;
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

  // The standalone core jar has no Monitor, BootGraphics or ResourceOrder on its class path.
  private static void loading(byte[] out, int windows) {
    var model = CF.parse(out);
    int display = 0;
    for (var m : model.methods()) if (m.methodName().equalsString("init"))
      for (var op : m.code().orElseThrow()) if (op instanceof InvokeInstruction i) {
        if (i.owner().asInternalName().equals("org/lwjgl/opengl/Display")) display++;
        if (i.name().equalsString("renderBg") || i.name().equalsString("renderProgress"))
          throw new AssertionError("Loading screen still active");
      }
    if (display != windows || StartupDevice.omittedLoadingCalls(model) != 5)
      throw new AssertionError("Unexpected window or drawing calls");
  }

  private static void rejectOrder(byte[] input) {
    try {
      PluginOrder.apply(input, true, true);
      throw new AssertionError("Unexpected plugin registration accepted");
    } catch (IllegalStateException expected) {}
  }

  private static void order(byte[] input, int windows) throws Exception {
    loading(input, windows);
    for (boolean indexed : new boolean[]{true, false}) for (boolean fr : new boolean[]{true, false}) {
      byte[] out = PluginOrder.apply(input, indexed, fr);
      loading(out, windows);
      var errors = CF.verify(RepairFixture.apply(StartupDevice.RESOURCES, out));
      if (!errors.isEmpty()) throw errors.getFirst();
      int priority = 0, plugins = 0;
      for (var m : CF.parse(out).methods()) if (m.methodName().equalsString("init"))
        for (var op : m.code().orElseThrow()) if (op instanceof InvokeInstruction i
            && i.owner().asSymbol().equals(PluginOrder.class.describeConstable().orElseThrow())) {
          if (i.name().equalsString("partition")) priority++;
          if (i.name().equalsString("plugins")) plugins++;
        }
      if (priority != (indexed ? 1 : 0) || plugins != (fr ? 1 : 0)) throw new AssertionError("Wrong order hooks");
      if (indexed || fr) rejectOrder(out);
      else if (out != input) throw new AssertionError("Changed default RC10 order");
    }
    rejectOrder(CF.transformClass(CF.parse(input), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("init"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.name().equalsString("Õ00000") && i.type().equalsString("()V")
              && i.owner().asInternalName().equals("com/fs/starfarer/loading/scripts/ScriptStore")) b.nop();
          else b.with(e);
        })));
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
    if (name.equals(StartupDevice.RESOURCES)) {
      rejectOrder(raw);
      order(out, 0);
      order(StartupDevice.omitLoadingScreen(raw), 3);
      PluginOrder.check(false);
      reject(name, CF.transformClass(model, ClassTransform.transformingMethodBodies(
          m -> m.methodName().equalsString("init"), (b, e) -> {
            if (e instanceof InvokeInstruction i && i.name().equalsString("renderBg")) b.pop();
            else b.with(e);
          })));
    }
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
    Object a = new Object(), b = new Object(), c = new Object(), d = new Object();
    var all = new ArrayList<>(List.of(a, b, d, b, c, a, d));
    var chosen = new ArrayList<>(List.of(b, b, c));
    var expected = new ArrayList<>(all);
    if (expected.removeAll(chosen) != PluginOrder.partition(all, chosen) || !all.equals(expected)
        || !chosen.equals(List.of(b, b, c))) throw new AssertionError("Resource order with repeated entries");
    check(StartupDevice.BATCH, "<init>(Lcom/fs/graphics/Texture;IZ)V");
    if (StartupDevice.apply("org/lwjgl/Sys", new byte[0]) != null) throw new AssertionError("Touched LWJGL");
    System.out.println("PASS RC10 timers, loading window and VBO extension query");
  }
}
