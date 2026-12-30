package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.CombatEvent.Exhaust;
import java.awt.Color;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;
import static java.lang.classfile.Opcode.*;

/** Move RC10 engine-slot trail histories to presentation. No mod-provided velocity is intercepted. */
public final class ContrailEvents implements ClassFileTransformer {
  static final String EMITTER = "com/fs/starfarer/combat/entities/G";
  private static final String ENGINE = "com/fs/starfarer/combat/entities/ContrailEngine";
  private static final String VEC = "Lorg/lwjgl/util/vector/Vector2f;";
  private static final String CREATE = "(Ljava/lang/Object;Ljava/awt/Color;FFFFFL" + ENGINE
      + "$ContrailWidthMode;Lcom/fs/starfarer/loading/specs/EngineSlot$BlendMode;)V";
  private static final String ADD = "(Ljava/lang/Object;" + VEC + VEC + "F)V";
  private static final String SLOT = "(Ljava/lang/Object;)V";
  private static final ClassDesc HERE = ContrailEvents.class.describeConstable().orElseThrow();
  private static volatile Throwable failure;
  private static volatile boolean installed;
  private static volatile ContrailEvents active;
  private final Thread owner = Thread.currentThread();
  private final boolean deferred;
  private static final class Source {
    final Object engine;
    final Exhaust.Start start;
    int segment;

    Source(Object engine, Exhaust.Start start) {
      this.engine = engine;
      this.start = start;
    }
  }
  // Bare engine identity suffices unless the consumer needs an emitter number.
  private final IdentityHashMap<Object, Object> ids;
  private final List<Exhaust> pending;
  private int sequence;
  private final Probe probe;

  interface Probe {
    void sample();
    void report(boolean deferred, int sources);
  }

  private ContrailEvents(boolean deferred, boolean recording, Probe probe) {
    this.probe = probe;
    this.deferred = deferred;
    ids = recording || deferred ? new IdentityHashMap<>() : null;
    pending = recording ? new ArrayList<>() : null;
  }

  /** Install before loading the RC10 emitter. Omit for unmodified engine trails. */
  public static void register(Instrumentation instrumentation) {
    instrumentation.addTransformer(new ContrailEvents(false, false, null));
  }

  /** Open before placement. Recording queues immutable events for drain on the battle thread. */
  public static void begin(boolean deferred, boolean record) {
    begin(deferred, record, null);
  }

  static synchronized void begin(boolean deferred, boolean record, Probe probe) {
    if (active != null) throw new IllegalStateException("Invalid contrail session");
    active = new ContrailEvents(deferred, record, probe);
  }

  public static synchronized void end() {
    var scope = active;
    if (scope != null && scope.owner != Thread.currentThread())
      throw new IllegalStateException("Contrail session belongs to another thread");
    active = null;
    if (failure != null) throw new IllegalStateException("Failed to instrument RC10 engine trails", failure);
    if (scope == null) return;
    if (!installed) throw new IllegalStateException("No emitter transformer");
    if (scope.probe != null) scope.probe.report(scope.deferred, scope.sequence);
  }

  private static ContrailEvents local() {
    var scope = active;
    return scope == null || scope.owner != Thread.currentThread() ? null : scope;
  }

  // Only values reach the subscriber. Engine slots never leave this thread.
  public static void drain(Consumer<? super Exhaust> sink) {
    var scope = local();
    if (scope == null || scope.pending == null) return;
    scope.pending.forEach(sink);
    scope.pending.clear();
  }

  public static void registerSlot(Object engine, Object slot, Color color, float width, float duration, float minSeg,
      float maxSeg, float mult, Enum<?> mode, Enum<?> blend) {
    var scope = local();
    if (scope == null || !engine.getClass().getName().equals("com.fs.starfarer.combat.entities.ContrailEngine")) return;
    if (scope.pending != null || scope.probe != null) scope.sequence = Math.incrementExact(scope.sequence);
    if (scope.pending == null) {
      if (scope.deferred) scope.ids.put(slot, engine);
      return;
    }
    int id = scope.sequence;
    var start = new Exhaust.Start(id, color.getRGB(), width, duration, minSeg, maxSeg, mult, mode.name(), blend.name());
    Source old = (Source) scope.ids.put(slot, new Source(engine, start));
    if (old != null) scope.pending.add(new Exhaust.Stop(old.start.emitter()));
    scope.pending.add(start);
  }

  public static void closeSlot(Object engine, Object slot, boolean stop) {
    var scope = local();
    if (scope == null || scope.ids == null) return;
    if (scope.pending == null) {
      if (stop && scope.ids.get(slot) == engine) scope.ids.remove(slot);
      return;
    }
    Source source = (Source) scope.ids.get(slot);
    if (source == null || source.engine != engine) return;
    if (stop) scope.ids.remove(slot);
    else source.segment++;
    int id = source.start.emitter();
    scope.pending.add(stop ? new Exhaust.Stop(id) : new Exhaust.Break(id));
  }

  public static boolean point(Object engine, Object slot, Vector2f position, Vector2f velocity, float alpha) {
    var scope = local();
    if (scope == null) return false;
    if (scope.probe != null) scope.probe.sample();
    // Extra points may target particle slots, an already closed slot, or a foreign engine.
    Object owner = scope.ids == null ? null : scope.ids.get(slot);
    if (owner == null || failure != null) return false;
    if (scope.pending == null) return owner == engine;
    Source source = (Source) owner;
    if (source.engine != engine) return false;
    scope.pending.add(new Exhaust.Point(source.start.emitter(), position.x, position.y, velocity.x, velocity.y, alpha,
        source.start, source.segment));
    return scope.deferred;
  }

  // At both G sites the velocity comes from Utils.o00000(float), is scaled locally and is
  // dead after the invocation. In contrast a direct caller of ContrailEngine may observe
  // mutations of its velocity vector. Leave all direct calls to that public method intact.
  private static void pointSite(CodeBuilder b, InvokeInstruction call) {
    int alpha = b.allocateLocal(TypeKind.FLOAT);
    int vel = b.allocateLocal(TypeKind.REFERENCE);
    int pos = b.allocateLocal(TypeKind.REFERENCE);
    int slot = b.allocateLocal(TypeKind.REFERENCE);
    b.fstore(alpha).astore(vel).astore(pos).astore(slot);
    b.dup().aload(slot).aload(pos).aload(vel).fload(alpha)
        .invokestatic(HERE, "point",
            MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;" + VEC + VEC + "F)Z"))
        .ifThenElse(skip -> skip.pop(), original -> original.aload(slot).aload(pos).aload(vel).fload(alpha).with(call));
  }

  private static void registerSite(CodeBuilder b, InvokeInstruction call) {
    var sig = call.typeSymbol();
    int[] slots = new int[sig.parameterCount()];
    for (int i = slots.length - 1; i >= 0; i--) {
      TypeKind kind = TypeKind.from(sig.parameterType(i));
      slots[i] = b.allocateLocal(kind);
      b.storeLocal(kind, slots[i]);
    }
    b.dup();
    for (int i = 0; i < slots.length; i++) b.loadLocal(TypeKind.from(sig.parameterType(i)), slots[i]);
    b.with(call);
    for (int i = 0; i < slots.length; i++) b.loadLocal(TypeKind.from(sig.parameterType(i)), slots[i]);
    b.invokestatic(HERE, "registerSlot", MethodTypeDesc
        .ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;Ljava/awt/Color;FFFFFLjava/lang/Enum;Ljava/lang/Enum;)V"));
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalStateException("Unproven RC10 trail velocity lifetime");
  }

  // Both RC10 loops put a fresh Utils direction in local 7. Check every use, including
  // the two scale paths in return(F). A retained alias would be modified by engine aging.
  private static void checkVelocity(CodeModel body, boolean extra) {
    var ops = new ArrayList<Instruction>();
    var labels = new HashMap<Label, Integer>();
    var reads = new ArrayList<Integer>();
    int store = -1;
    for (var element : body) {
      if (element instanceof LabelTarget t) labels.put(t.label(), ops.size());
      if (element instanceof ExceptionCatch || element instanceof TableSwitchInstruction
          || element instanceof LookupSwitchInstruction)
        require(false);
      if (!(element instanceof Instruction i)) continue;
      if (i instanceof StoreInstruction s && s.slot() == 7) {
        require(store < 0 && s.typeKind() == TypeKind.REFERENCE);
        store = ops.size();
      }
      if (i instanceof LoadInstruction l && l.slot() == 7) reads.add(ops.size());
      ops.add(i);
    }
    require(store > 0 && ops.get(store - 1) instanceof InvokeInstruction factory && factory.opcode() == INVOKESTATIC
        && factory.owner().asInternalName().equals("com/fs/starfarer/prototype/Utils")
        && factory.name().equalsString("o00000") && factory.type().equalsString("(F)" + VEC));
    require(reads.size() == (extra ? 4 : 5) && reads.getFirst() > store);
    for (int n = 0; n < 2; n++) {
      require(ops.get(reads.get(n) + 1) instanceof FieldInstruction f && f.opcode() == GETFIELD
          && f.name().equalsString(n == 0 ? "x" : "y") && f.type().equalsString("F"));
    }
    var scale = List.of(ALOAD, ALOAD_0, GETFIELD, INVOKEVIRTUAL, ALOAD_3, INVOKEVIRTUAL, FMUL, ALOAD_0, GETFIELD,
        INVOKEINTERFACE, ALOAD_3, INVOKEVIRTUAL, FMUL, INVOKESTATIC, FADD, INVOKEVIRTUAL, POP);
    for (int p : reads.subList(2, reads.size() - 1)) {
      var region = ops.subList(p, p + scale.size());
      require(region.stream().map(Instruction::opcode).toList().equals(scale));
      for (int j : new int[]{3, 5, 9, 11}) require(((InvokeInstruction) region.get(j)).type().equalsString("()F"));
      require(((InvokeInstruction) region.get(13)).type().equalsString("(F)F"));
      var call = (InvokeInstruction) region.get(15);
      require(call.owner().asInternalName().equals("org/lwjgl/util/vector/Vector2f")
          && call.name().equalsString("scale") && call.type().equalsString("(F)Lorg/lwjgl/util/vector/Vector;"));
    }
    int v = reads.getLast(), end = v + (extra ? 5 : 3);
    require(ops.get(v + 1) instanceof LoadInstruction l && l.slot() == 5 && ops.get(v + 2) instanceof FieldInstruction f
        && f.opcode() == GETFIELD && f.type().equalsString("F")
        && (!extra || ops.get(v + 3).opcode() == FLOAD_1 && ops.get(v + 4).opcode() == FMUL)
        && ops.get(end) instanceof InvokeInstruction add && add.owner().asInternalName().equals(ENGINE)
        && add.type().equalsString(ADD));
    for (int p = 0; p < ops.size(); p++) {
      if (!(ops.get(p) instanceof BranchInstruction jump)) continue;
      int target = labels.get(jump.target());
      if (target < store || target > end) continue;
      require(!extra && ((jump.opcode() == IFEQ && p == reads.get(2) - 1 && target == reads.get(3))
          || (jump.opcode() == GOTO && p == reads.get(3) - 1 && target == reads.get(3) + scale.size())));
    }
  }

  static byte[] apply(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var type = cf.parse(input);
    if (!type.thisClass().asInternalName().equals(EMITTER))
      throw new IllegalArgumentException("Expected engine emitter");
    var seen = new ArrayList<String>();
    var out = cf.transformClass(type, ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeModel body)) {
        mb.with(element);
        return;
      }
      var m = body.parent().orElseThrow();
      String signature = m.methodName().stringValue() + m.methodType().stringValue();
      mb.transformCode(body, (b, e) -> {
        if (e instanceof InvokeInstruction existing && existing.owner().asSymbol().equals(HERE))
          throw new IllegalStateException("Repeated RC10 trail hooks");
        if (!(e instanceof InvokeInstruction i) || !i.owner().asInternalName().equals(ENGINE)) {
          b.with(e);
          return;
        }
        if (i.opcode() != Opcode.INVOKEVIRTUAL) throw new IllegalStateException("Unexpected trail invoke");
        String method = i.name().stringValue(), descriptor = i.type().stringValue();
        if (method.equals("super") && descriptor.equals(CREATE)) {
          seen.add("init " + signature);
          registerSite(b, i);
        } else if (method.equals("super") && descriptor.equals(ADD)) {
          seen.add("sample " + signature);
          checkVelocity(body, signature.equals("Õ00000(F)V"));
          pointSite(b, i);
        } else if ((method.equals("super") || method.equals("Ó00000")) && descriptor.equals(SLOT)) {
          boolean stop = method.equals("Ó00000");
          seen.add((stop ? "stop " : "break ") + signature);
          b.dup2().with(i).ldc(stop ? 1 : 0).invokestatic(HERE, "closeSlot",
              MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;Z)V"));
        } else throw new IllegalStateException("Unexpected trail consumer " + signature);
      });
    }));
    if (!seen.equals(
        List.of("init return.super()V", "stop ø00000()V", "sample Õ00000(F)V", "break return()V", "sample return(F)V")))
      throw new IllegalStateException("Unexpected RC10 trail call sites " + seen);
    return out;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (!EMITTER.equals(name) || previous != null) return null;
    try {
      var out = apply(loader, input);
      installed = true;
      return out;
    } catch (RuntimeException | LinkageError error) {
      failure = error;
      error.printStackTrace();
      return null;
    }
  }
}
