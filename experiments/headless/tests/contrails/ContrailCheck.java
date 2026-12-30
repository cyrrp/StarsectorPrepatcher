package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatEvent.Exhaust;
import com.fs.starfarer.combat.entities.ContrailEngine;
import com.fs.starfarer.prototype.Utils;
import com.starsector.prepatcher.agent.RepairFixture;
import java.awt.Color;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.instrument.*;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

public final class ContrailCheck {
  private static final String G = ContrailEvents.EMITTER;
  private static final String ENGINE = "com/fs/starfarer/combat/entities/ContrailEngine";
  private static final ClassFile CF = ClassFile.of();
  private static final Map<String, Method> calls = new HashMap<>();
  private static byte[] emitted;
  private static int textureLookups;
  private static boolean cli;

  public static void premain(String args, Instrumentation inst) {
    cli = "cli".equals(args);
    if (cli) ContrailProbe.register(inst);
    else ContrailEvents.register(inst);
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader l, String name, Class<?> c, ProtectionDomain d, byte[] input) {
        if (G.equals(name)) emitted = input;
        var fixed = RepairFixture.apply(name, input);
        if (!ENGINE.equals(name)) return fixed;
        // Registration needs one texture. The real map, add, break, stop and advance code stays intact.
        return CF.transformClass(CF.parse(fixed), ClassTransform.transformingMethodBodies((b, e) -> {
          if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals("com/fs/graphics/void")
              && i.type().equalsString("(Ljava/lang/String;)Lcom/fs/graphics/Texture;")) {
            textureLookups++;
            b.pop().aconst_null();
          } else b.with(e);
        }));
      }
    });
  }

  private static void check(boolean ok, String reason) {
    if (!ok) throw new AssertionError(reason);
  }

  // Run each rewritten call site with an explicit input stack, without creating a ship or combat scene.
  private static void copySite(ClassBuilder target, MethodModel m) {
    var elements = m.code().orElseThrow().elementList();
    int hook = -1, original = -1;
    for (int k = 0; k < elements.size(); k++) {
      if (!(elements.get(k) instanceof InvokeInstruction i)) continue;
      if (i.owner().asSymbol().equals(ContrailEvents.class.describeConstable().orElseThrow())) hook = k;
      if (i.owner().asInternalName().equals(ENGINE)) original = k;
    }
    if (hook < 0 && original < 0) return;
    check(hook >= 0 && original >= 0, "missing original or hook");
    var call = (InvokeInstruction) elements.get(original);
    var type = call.typeSymbol().insertParameterTypes(0, call.owner().asSymbol());
    String name = switch (call.typeSymbol().parameterCount()) {
      case 9 -> "start";
      case 4 -> m.methodName().equalsString("return") ? "point" : "extra";
      default -> call.name().equalsString("super") ? "interrupt" : "stop";
    };
    int from = Math.min(hook, original), to = Math.max(hook, original);
    int n = switch (name) {
      case "start" -> 19;
      case "point", "extra" -> 9;
      default -> 1;
    };
    while (n > 0) if (elements.get(--from) instanceof Instruction) n--;
    while (to + 1 < elements.size() && !(elements.get(to + 1) instanceof Instruction)) to++;
    var slice = elements.subList(from, to + 1);
    target.withMethodBody(name, type, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
      for (int i = 0; i < type.parameterCount(); i++)
        code.loadLocal(TypeKind.from(type.parameterType(i)), code.parameterSlot(i));
      var labels = new HashMap<Label, Label>();
      for (var e : slice) {
        if (e instanceof BranchInstruction j)
          code.branch(j.opcode(), labels.computeIfAbsent(j.target(), k -> code.newLabel()));
        else if (e instanceof LabelTarget t) code.labelBinding(labels.computeIfAbsent(t.label(), k -> code.newLabel()));
        else if (e instanceof Instruction) code.with(e);
      }
      code.return_();
    });
  }

  private static void reject(byte[] bytes) {
    try {
      ContrailEvents.apply(ContrailCheck.class.getClassLoader(), bytes);
      throw new AssertionError("unproven trail site accepted");
    } catch (IllegalStateException expected) {}
  }

  private static void structure() throws Exception {
    byte[] raw;
    try (var stream = ClassLoader.getSystemResourceAsStream(G + ".class")) {
      raw = stream.readAllBytes();
    }
    Class.forName(G.replace('/', '.'), false, ContrailCheck.class.getClassLoader());
    check(emitted != null, "emitter missing");
    var errors = CF.verify(RepairFixture.apply(G, emitted));
    check(errors.isEmpty(), errors.toString());
    var methods = CF.parse(emitted).methods();
    var shell = CF.build(ClassDesc.of(ContrailCheck.class.getPackageName(), "TrailSites"),
        b -> methods.forEach(m -> copySite(b, m)));
    for (var m : MethodHandles.lookup().defineClass(shell).getDeclaredMethods()) calls.put(m.getName(), m);
    check(calls.size() == 5, "incomplete hooks");
    reject(emitted);
    reject(CF.transformClass(CF.parse(raw),
        ClassTransform.dropping(e -> e instanceof MethodModel m && m.methodName().equalsString("ø00000"))));
    for (String method : List.of("return", "Õ00000")) {
      for (boolean after : List.of(true, false)) {
        reject(CF.transformClass(CF.parse(raw), ClassTransform.transformingMethodBodies(
            m -> m.methodName().equalsString(method) && m.methodType().equalsString("(F)V"), (b, e) -> {
              if (!after && e instanceof InvokeInstruction i && i.owner().asInternalName().endsWith("/Utils")
                  && i.type().equalsString("(F)Lorg/lwjgl/util/vector/Vector2f;"))
                b.pop().aload(6); // alias the location
              else {
                b.with(e);
                if (after && e instanceof InvokeInstruction i && i.owner().asInternalName().equals(ENGINE))
                  b.aload(7).pop();
              }
            })));
      }
    }
  }

  private static void start(Object engine, Object key) throws Exception {
    var method = calls.get("start");
    var types = method.getParameterTypes();
    method.invoke(null, engine, key, Color.RED, 4f, 1f, 2f, 50f, 3f,
        Arrays.stream(types[8].getEnumConstants()).filter(e -> e.toString().equals("WIDEN")).findFirst().orElseThrow(),
        Arrays.stream(types[9].getEnumConstants()).filter(e -> e.toString().equals("GLOW")).findFirst().orElseThrow());
  }

  private static void exercise(boolean defer, boolean record) throws Exception {
    var engine = new ContrailEngine();
    check(textureLookups == 1, "unexpected texture lookup " + textureLookups);
    var other = new ContrailEngine();
    Object key = new String("slot"), equal = new String("slot");
    start(other, key);
    if (cli) ContrailProbe.begin(defer ? "defer" : "trace", record);
    else ContrailEvents.begin(defer, record);
    var point = calls.get("point");
    var extra = calls.get("extra");
    var interrupt = calls.get("interrupt");
    var stop = calls.get("stop");
    var advance = engine.getClass().getMethod("super", float.class);
    var pos = new Vector2f(1, 2);
    var velocity = Utils.o00000(0f);
    check(velocity != Utils.o00000(0f), "direction factory reuses aliased velocity");
    start(engine, key);
    var foreign = new Vector2f(4, 0);
    point.invoke(null, other, key, pos, foreign, .5f);
    advance.invoke(other, .25f);
    check(foreign.x == 3f, "suppressed a point on a foreign engine");
    check(!ContrailEvents.point(engine, equal, pos, foreign, 0f), "unregistered key compared by value");
    // Keep the game type out of synthetic method descriptors inspected before premain.
    Object receiver = engine;
    var crossThread =
        new java.util.concurrent.FutureTask<>(() -> ContrailEvents.point(receiver, key, pos, foreign, 0f));
    Thread.startVirtualThread(crossThread);
    check(!crossThread.get(), "suppressed a point from a different thread");
    point.invoke(null, engine, key, pos, velocity, .5f);
    pos.set(10, 2);
    var v = new Vector2f(3, 4);
    extra.invoke(null, engine, key, pos, v, .25f);
    advance.invoke(engine, .25f);
    check(velocity.x == (defer ? 1f : .75f) && v.x == (defer ? 3f : 2.25f), "wrong original branch");
    check(pos.equals(new Vector2f(10, 2)), "position changed");
    pos.set(20, 2);
    v.set(-1, -2);
    interrupt.invoke(null, engine, key);
    extra.invoke(null, engine, key, pos, v, 0f);
    check(engine.Ò00000(key), "break removed the active emitter");
    stop.invoke(null, other, key);
    start(engine, key);
    stop.invoke(null, engine, key);
    stop.invoke(null, engine, key);
    interrupt.invoke(null, engine, key);
    advance.invoke(engine, .01f);
    check(!engine.Ò00000(key), "engine retained stopped slot");
    check(!ContrailEvents.point(engine, key, pos, v, .75f), "dead source suppressed");
    var output = new ArrayList<CombatEvent>();
    ContrailEvents.drain(output::add);
    ContrailEvents.drain(output::add);
    var first = new Exhaust.Start(1, -65536, 4, 1, 2, 50, 3, "WIDEN", "GLOW");
    check(
        output.equals(record ? List.of(first, new Exhaust.Point(1, 1, 2, 1, 0, .5f, first, 0),
            new Exhaust.Point(1, 10, 2, 3, 4, .25f, first, 0), new Exhaust.Break(1),
            new Exhaust.Point(1, 20, 2, -1, -2, 0, first, 1), new Exhaust.Stop(1),
            new Exhaust.Start(2, -65536, 4, 1, 2, 50, 3, "WIDEN", "GLOW"), new Exhaust.Stop(2)) : List.of()),
        "Contrail records");
    if (record) for (var event : output) if (event instanceof Exhaust.Point sample)
      check(sample.start() == output.getFirst(), "Expected the original immutable start");
    if (!cli) start(engine, key);
    ContrailEvents.end();
    check(!ContrailEvents.point(engine, key, pos, v, .75f), "session was not cleared");
    ContrailEvents.drain(event -> {
      throw new AssertionError("event escaped session");
    });
  }

  public static void main(String[] args) throws Exception {
    structure();
    for (boolean defer : List.of(false, true)) for (boolean record : List.of(false, true)) exercise(defer, record);
    System.out.println("ContrailEvents OK");
  }
}
