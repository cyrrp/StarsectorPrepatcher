import com.starsector.prepatcher.agent.RepairFixture;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatEvent.Debris;
import com.starsector.prepatcher.headless.core.DebrisEvents;
import com.starsector.prepatcher.headless.core.Rc10RandomCalls;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.MTD_void;

import java.awt.Color;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;

/** Offline. Read RC10 bytecode as a resource and run only the four spawn methods in a minimal test class. */
public final class DebrisEventsTest extends ClassLoader {
  private static final String TARGET = "com/fs/starfarer/renderers/damage/DebrisParticleSystem";
  private static final ClassFile CF = ClassFile.of();

  public static void main(String[] args) throws Exception {
    byte[] original;
    try (var resource = ClassLoader.getSystemResourceAsStream(TARGET + ".class")) {
      original = resource.readAllBytes();
    }

    boolean events = Boolean.parseBoolean(args[0]);
    var chain = new ArrayList<ClassFileTransformer>();
    Instrumentation inst = (Instrumentation) Proxy.newProxyInstance(Instrumentation.class.getClassLoader(),
        new Class<?>[]{Instrumentation.class}, (proxy, method, values) -> {
          check(method.getName().equals("addTransformer") && values.length == 1, method.toString());
          chain.add((ClassFileTransformer) values[0]);
          return null;
        });
    DebrisEvents.register(inst, events);
    check(chain.size() == 1, "debris registration");
    var transformer = chain.getFirst();
    try {
      DebrisEvents.requireInstalled();
      throw new AssertionError("Registration alone must not count as installation");
    } catch (IllegalStateException expected) {
      check(expected.getCause() == null, "unexpected transform failure");
    }
    check(transformer.transform(null, "unrelated", null, null, original) == null, "unrelated class");
    // Simulate a previous transform elsewhere on the same class.
    byte[] prior = CF.transformClass(CF.parse(original),
        ClassTransform.transformingMethods(m -> m.methodName().equalsString("render"), (b, e) -> {
          if (e instanceof java.lang.classfile.CodeModel) b.withCode(c -> c.return_());
          else b.with(e);
        }));
    prior = RepairFixture.apply(TARGET, prior);
    var loader = DebrisEventsTest.class.getClassLoader();
    byte[] result = transformer.transform(loader, TARGET, null, null, prior);
    var rng = new Rc10RandomCalls();
    check(rng.transform(loader, TARGET, null, null, result) == null, "unexpected RNG transformation");
    rng.check();
    DebrisEvents.requireInstalled();
    var errors = CF.verify(result);
    check(errors.isEmpty(), errors.toString());
    var after = CF.parse(result);
    checkSurface(CF.parse(prior), after, events);
    new DebrisEventsTest().exercise(after, events);

    byte[] missing = CF.transformClass(CF.parse(original), ClassTransform.dropping(e -> e instanceof MethodModel m
        && m.methodName().equalsString("spawnDebris") && m.methodType().stringValue().endsWith("Ljava/awt/Color;)V")));
    reject(transformer, missing);
    reject(transformer, result);
    System.out.println("DebrisEvents OK, events=" + events);
  }

  private static void reject(ClassFileTransformer transformer, byte[] input) throws Exception {
    try {
      transformer.transform(null, TARGET, null, null, input);
      throw new AssertionError("Unexpected or partial rewrite accepted");
    } catch (IllegalStateException expected) {
      // Instrumentation would swallow the exception. The host must still reject the class.
    }
    try {
      DebrisEvents.requireInstalled();
      throw new AssertionError("Failed transform not reported");
    } catch (IllegalStateException expected) {
      check(expected.getCause() instanceof IllegalStateException, "failure lost");
    }
  }

  private static void checkSurface(ClassModel before, ClassModel after, boolean events) {
    check(before.methods().size() == after.methods().size(), "method count");
    int changed = 0;
    for (int i = 0; i < before.methods().size(); i++) {
      var a = before.methods().get(i);
      var b = after.methods().get(i);
      check(a.methodName().equalsString(b.methodName().stringValue())
          && a.methodTypeSymbol().equals(b.methodTypeSymbol()), "method order or descriptor");
      var body = (CodeAttribute) b.code().orElseThrow();
      boolean same = Arrays.equals(((CodeAttribute) a.code().orElseThrow()).codeArray(), body.codeArray());
      if (!same) {
        changed++;
        if (!events) check(Arrays.equals(body.codeArray(), new byte[]{(byte) Opcode.RETURN.bytecode()}),
            "unobserved debris method must be empty");
        check(b.methodName().equalsString("spawnDebris"), "lost earlier transformation");
      }
      if (!b.methodName().equalsString("spawnDebris")) continue;
      for (var element : body) {
        if (element instanceof InvokeInstruction call) {
          String owner = call.owner().asInternalName();
          check(call.owner().asSymbol().equals(DebrisEvents.class.describeConstable().orElseThrow())
              || owner.equals(TARGET) || (owner.equals("java/lang/Math") && call.name().equalsString("min")),
              "unexpected call " + call);
        }
      }
    }
    check(changed == 2, "must replace just the two visual bodies");
  }

  private void exercise(ClassModel model, boolean capture) throws Exception {
    byte[] shell = CF.build(model.thisClass().asSymbol(), builder -> {
      builder.withFlags(ClassFile.ACC_PUBLIC);
      builder.withMethodBody("<init>", MTD_void, ClassFile.ACC_PUBLIC,
          b -> b.aload(0).invokespecial(CD_Object, "<init>", MTD_void).return_());
      for (var m : model.methods()) {
        if (m.methodName().equalsString("spawnDebris")) builder.with(m);
      }
    });
    Class<?> type = defineClass(null, shell, 0, shell.length);
    Object system = type.getConstructor().newInstance();
    Class<?> v = Vector2f.class, f = float.class, size = loadClass(TARGET.replace('/', '.') + "$o");
    var hit = type.getMethod("spawnDebris", v, v, f, f, f);
    var cone = type.getMethod("spawnDebris", v, v, f, f, f, f);
    var burst = type.getMethod("spawnDebris", v, v, size, int.class, f, f, f, f, f, Color.class);

    // No viewport, advance, textures or groups. Null inputs prove the disabled path reads no vector/size.
    hit.invoke(system, null, null, 90f, 900f, 100f);
    burst.invoke(system, null, null, null, 2, 1f, 2f, 3f, 4f, 5f, null);

    var events = new ArrayList<CombatEvent>();
    var point = new Vector2f(11, 12);
    var velocity = new Vector2f(-3, 4);
    var large = size.getEnumConstants()[2];
    Consumer<CombatEvent> sink = events::add;
    DebrisEvents.observe(sink);
    hit.invoke(system, point, velocity, 90f, 900f, 100f);
    hit.invoke(system, point, velocity, 80f, 900f, 0f);
    burst.invoke(system, point, velocity, large, 2, 1f, 2f, 3f, 4f, 5f, new Color(0x78123456, true));
    burst.invoke(system, point, velocity, large, 0, 1f, 2f, 3f, 4f, 5f, null);
    cone.invoke(system, point, velocity, 6f, 45f, 80f, 40f);
    point.set(0, 0);
    velocity.set(0, 0);
    DebrisEvents.observe(null);
    hit.invoke(system, point, velocity, 1f, 1f, 1f);
    check(events.equals(!capture ? List.of() : List.of(new Debris.Hit(11, 12, -3, 4, 90, 900, 100),
        new Debris.Burst(11, 12, -3, 4, "LARGE", 2, 1, 2, 3, 4, 5, 0x123456),
        new Debris.Burst(11, 12, -3, 4, "MEDIUM", 1, 6, 90, 5, 25, 360, null),
        new Debris.Burst(11, 12, -3, 4, "SMALL", 1, 6, 45, 5, 50, 720, null))), events.toString());
  }

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }
}
