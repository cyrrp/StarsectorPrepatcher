import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import com.starsector.prepatcher.headless.CombatEvent.Arc;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.EmpArcEntityAPI;
import com.fs.starfarer.api.combat.EmpArcEntityAPI.EmpArcParams;
import java.awt.Color;
import java.lang.classfile.*;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;

/** Keep EMP damage, target selection, lifetime and flicker in RC10. Tessellate only on a client. */
public final class ArcGeometry implements ClassFileTransformer {
  static final String SYSTEM = "com/fs/starfarer/combat/systems/O0" + "O".repeat(254);
  static final String GRAPHIC = SYSTEM + "$oo";
  private static final String ENTITY = "com/fs/starfarer/combat/systems/EmpArcEntity";
  private static final String COMBAT = "com/fs/starfarer/api/combat/CombatEntityAPI";
  private static final String SHIP = "Lcom/fs/starfarer/combat/entities/Ship;";
  private static final String VEC = "Lorg/lwjgl/util/vector/Vector2f;";
  private static final String ENTITY_INIT = "(" + SHIP + VEC + "L" + COMBAT + ";L" + COMBAT
      + ";Lcom/fs/starfarer/api/combat/DamageType;FFFLjava/lang/String;FLjava/awt/Color;Ljava/awt/Color;"
      + "ZLcom/fs/starfarer/api/combat/EmpArcEntityAPI$EmpArcParams;)V";
  private static final String INPUT =
      VEC + VEC + "Ljava/awt/Color;Ljava/awt/Color;" + "Lcom/fs/starfarer/api/combat/EmpArcEntityAPI$EmpArcParams;";
  private static final ClassDesc HERE = ClassDesc.of("ArcGeometry");
  private static final boolean DEFER = Boolean.getBoolean("deferArcs");
  private static volatile Throwable failure;
  private static int builds;
  private static boolean installed;

  private static final class Pending {
    final Object graphic;
    final int fringe, core;
    final float segmentLength, reduction, zigzag, flicker;
    float x, y, toX, toY, width = 30f;
    boolean valid = true;

    Pending(Object graphic, Vector2f start, Vector2f end, Color fringe, Color core, EmpArcParams params) {
      this.graphic = graphic;
      x = start.x;
      y = start.y;
      toX = end.x;
      toY = end.y;
      this.fringe = fringe == null ? 0 : fringe.getRGB();
      this.core = core == null ? 0 : core.getRGB();
      segmentLength = params.segmentLengthMult;
      reduction = params.zigZagReductionFactor;
      zigzag = params.maxZigZagMult;
      flicker = params.flickerRateMult;
    }

    Arc world() {
      return new Arc(x, y, toX, toY, fringe, core, width, segmentLength, reduction, zigzag, flicker);
    }
  }
  private static ArrayList<Pending> pending;

  static void recording(boolean enabled) {
    pending = enabled ? new ArrayList<>() : null;
  }

  /** Deliver primitive values in construction order. No engine objects escape this tick. */
  static void drain(Consumer<Arc> consumer) {
    if (pending == null) return;
    for (var item : pending) if (item.valid) consumer.accept(item.world());
    pending.clear();
  }

  public static boolean build() {
    if (!SimulationRandom.active()) return true;
    builds++;
    return !DEFER;
  }

  public static void record(Object graphic, Vector2f start, Vector2f end, Color fringe, Color core,
      EmpArcParams params) {
    if (pending == null || !SimulationRandom.active()) return;
    pending.add(new Pending(graphic, start, end, fringe, core, params));
  }

  private static Pending find(Object graphic) {
    if (pending == null || !SimulationRandom.active()) return null;
    for (int i = pending.size() - 1; i >= 0; i--) {
      Pending item = pending.get(i);
      if (item.graphic == graphic) return item;
    }
    return null;
  }

  public static void setWidth(Object graphic, float width) {
    Pending item = find(graphic);
    if (item != null) item.width = width;
  }

  public static void translate(Object graphic, Vector2f origin) {
    Pending item = find(graphic);
    if (item == null) return;
    item.x += origin.x;
    item.y += origin.y;
    item.toX += origin.x;
    item.toY += origin.y;
  }

  public static void translateShip(Object graphic, CombatEntityAPI ship) {
    if (pending != null && SimulationRandom.active()) translate(graphic, ship.getLocation());
  }

  // This setter replaces the initial target with a world-space shield contact or
  // ship center. Out-of-range ships can leave no target until a later call.
  public static void retarget(Object graphic, EmpArcEntityAPI entity) {
    Pending item = find(graphic);
    if (item == null) return;
    Vector2f end = entity.getTargetLocation();
    item.valid = end != null;
    if (item.valid) {
      item.toX = end.x;
      item.toY = end.y;
    }
  }

  static void report() {
    if (failure != null) throw new IllegalStateException("EMP arc separation failed", failure);
    if (installed) System.out.printf("[Probe] arc geometry deferred=%s builds=%d%n", DEFER, builds);
  }

  /** The shared sampler pass must have isolated every draw in this builder first. */
  private static void verifySampler(ClassModel model) {
    int draws = 0;
    for (var m : model.methods()) {
      String name = m.methodName().stringValue(), descriptor = m.methodType().stringValue();
      boolean builder = name.equals("super") && descriptor.equals("(Ljava/util/List;Z)V");
      Instruction last = null;
      for (var element : m.code().orElseThrow()) {
        if (element instanceof FieldInstruction field && field.owner().asInternalName().equals(GRAPHIC)
            && field.type().equalsString("Ljava/util/List;") && !builder && !name.equals("<init>")
            && !(name.equals("Ó00000") && descriptor.equals("(F)V"))
            && !(name.equals("super") && descriptor.equals("(" + VEC + VEC + "F)V")))
          throw new IllegalStateException("Unknown reader of arc geometry " + name + descriptor);
        if (builder && element instanceof InvokeInstruction i) {
          var owner = i.owner().asInternalName();
          if (owner.equals("SimulationRandom") && i.name().equalsString("draw") && i.type().equalsString("(I)D")) {
            if (!(last instanceof ConstantInstruction k)
                || !Integer.valueOf(SimulationRandom.Domain.ARC_GEOMETRY.ordinal()).equals(k.constantValue()))
              throw new IllegalStateException("Shared random stream in EMP geometry");
            draws++;
          } else if (owner.equals("java/lang/Math") && i.name().equalsString("random")) {
            throw new IllegalStateException("Unscoped EMP draw");
          }
        }
        if (element instanceof Instruction i) last = i;
      }
    }
    if (draws != 3) throw new IllegalStateException("Unexpected RC10 arc sampler " + draws);
  }

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    verifySampler(model);
    int[] counts = new int[3];
    byte[] out = cf.transformClass(model,
        ClassTransform.transformingMethods(
            m -> m.methodName().equalsString("<init>") && m.methodType().equalsString("(" + INPUT + ")V")
                || (m.methodName().equalsString("Ó00000") || m.methodName().equalsString("Õ00000"))
                    && m.methodType().equalsString("(F)V"),
            (method, element) -> {
              if (!(element instanceof CodeModel body)) {
                method.with(element);
                return;
              }
              String name = body.parent().orElseThrow().methodName().stringValue();
              boolean init = name.equals("<init>");
              method.transformCode(body, (b, e) -> {
                if (e instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKEVIRTUAL
                    && call.owner().asInternalName().equals(GRAPHIC) && call.name().equalsString("super")
                    && call.type().equalsString("(Ljava/util/List;Z)V")) {
                  counts[init ? 0 : 1]++;
                  b.invokestatic(HERE, "build", MethodTypeDesc.ofDescriptor("()Z"));
                  b.ifThenElse(yes -> yes.with(e), no -> no.pop2().pop());
                  if (init) b.aload(0).aload(1).aload(2).aload(3).aload(4).aload(5).invokestatic(HERE, "record",
                      MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;" + INPUT + ")V"));
                  return;
                }
                if (name.equals("Õ00000") && e instanceof Instruction i && i.opcode() == Opcode.RETURN) {
                  counts[2]++;
                  b.aload(0).fload(1).invokestatic(HERE, "setWidth",
                      MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;F)V"));
                }
                b.with(e);
              });
            }));
    for (int n : counts) if (n != 1) throw new IllegalStateException("Unexpected EMP geometry control flow");
    verifySampler(cf.parse(out));
    return out;
  }

  // At spawn, the ship system and the anchored branch of EmpArcEntity pass relative
  // coordinates. EmpArcVisual and the unanchored branch already pass world positions.
  private static byte[] anchors(ClassLoader loader, byte[] input, boolean entity) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    var method = model.methods().stream().filter(m -> m.methodName().equalsString(entity ? "<init>" : "super")
        && m.methodType().equalsString(entity ? ENTITY_INIT : "()V")).findFirst().orElseThrow();
    var transform =
        ClassTransform.transformingMethods(m -> m == method, MethodTransform.transformingCode(new CodeTransform() {
          int origin, reads, translated, world;
          boolean relative;

          @Override
          public void atStart(CodeBuilder b) {
            if (entity) {
              origin = b.allocateLocal(TypeKind.REFERENCE);
              b.aconst_null().astore(origin);
            }
          }

          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            b.with(e);
            if (!(e instanceof InvokeInstruction i)) return;
            String owner = i.owner().asInternalName();
            if (entity && owner.equals(COMBAT) && i.name().equalsString("getLocation")
                && i.type().equalsString("()" + VEC)) {
              // Keep the existing pointAnchor read. A mod may implement this accessor.
              b.dup().astore(origin);
              reads++;
            }
            if (owner.equals("com/fs/starfarer/loading/specs/voidsuper")
                && i.name().equalsString("computeRelativePosition")
                && i.type().equalsString("(L" + COMBAT + ";)" + VEC))
              relative = true;
            if (!owner.equals(GRAPHIC) || !i.name().equalsString("<init>")
                || !i.type().equalsString("(" + INPUT + ")V"))
              return;
            if (!relative) {
              world++;
              return;
            }
            if (entity) {
              b.dup().aload(origin).invokestatic(HERE, "translate",
                  MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;" + VEC + ")V"));
            } else {
              b.dup().aload(0).getfield(model.thisClass().asSymbol(), "ship", ClassDesc.ofDescriptor(SHIP))
                  .invokestatic(HERE, "translateShip",
                      MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;L" + COMBAT + ";)V"));
            }
            relative = false;
            translated++;
          }

          @Override
          public void atEnd(CodeBuilder b) {
            if (translated != 1 || relative || reads != (entity ? 1 : 0) || world != reads)
              throw new IllegalStateException("Unexpected RC10 arc coordinate spaces");
          }
        }));
    int[] retargets = {0};
    if (entity) {
      var setter = model.methods().stream()
          .filter(m -> m.methodName().equalsString("setTargetToShipCenter")
              && m.methodType().equalsString("(" + VEC + "Lcom/fs/starfarer/api/combat/ShipAPI;)V"))
          .findFirst().orElseThrow();
      transform = transform
          .andThen(ClassTransform.transformingMethods(m -> m == setter, MethodTransform.transformingCode((b, e) -> {
            if (e instanceof Instruction i && i.opcode() == Opcode.RETURN) {
              retargets[0]++;
              b.aload(0).getfield(model.thisClass().asSymbol(), "graphic", ClassDesc.ofInternalName(GRAPHIC)).aload(0)
                  .invokestatic(HERE, "retarget", MethodTypeDesc
                      .ofDescriptor("(Ljava/lang/Object;Lcom/fs/starfarer/api/combat/EmpArcEntityAPI;)V"));
            }
            b.with(e);
          })));
    }
    byte[] out = cf.transformClass(model, transform);
    if (entity && retargets[0] != 1) throw new IllegalStateException("Unexpected RC10 arc retarget exit");
    return out;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!GRAPHIC.equals(name) && !ENTITY.equals(name) && !SYSTEM.equals(name)) return null;
    try {
      if (!GRAPHIC.equals(name)) return anchors(loader, input, ENTITY.equals(name));
      byte[] out = apply(input);
      installed = true;
      return out;
    } catch (RuntimeException | LinkageError problem) {
      failure = problem;
      problem.printStackTrace();
      return null;
    }
  }
}
