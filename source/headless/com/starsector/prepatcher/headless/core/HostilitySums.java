package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.campaign.Faction;
import com.fs.starfarer.campaign.FactionManager;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The RC10 commodity constructor and the single-market accessibility query both build a
 * faction-weight vector, then sum the weights of each faction's enemies. Consecutive goods
 * often repeat exactly that quadratic pass. Keep one result on the campaign thread.
 * In verification mode every original pass still runs and checks the predicted sums.
 */
public final class HostilitySums {
  public static final String AGGREGATE = "com/fs/starfarer/campaign/econ/reach/CommodityMarketData$o";
  public static final String RELATION = "com/fs/starfarer/campaign/FactionManager$Relation";
  private static final String MAP = "Ljava/util/Map;";
  private static final String ARGS = "(" + MAP + MAP + ")";
  private static final ClassDesc HERE = HostilitySums.class.describeConstable().orElseThrow();
  private static final AtomicLong revision = new AtomicLong();
  private static volatile boolean sumsInstalled, changeInstalled;
  private static Thread owner;
  private static Snapshot last;
  private static Probe probe;
  private static volatile RuntimeException failure;

  private HostilitySums() {}

  /** An optional observer can request the original pass to verify a predicted result. */
  public interface Probe {
    void visit();
    boolean verify(int factions, boolean hit);
    void checked();
  }

  public static boolean installed() {
    return sumsInstalled && changeInstalled;
  }

  public static void start() {
    start(null);
  }

  public static void start(Probe observer) {
    owner = Thread.currentThread();
    last = null;
    probe = observer;
  }

  /** New relations can populate both map directions. A changed value may cross a reputation tier. */
  public static void changed() {
    revision.incrementAndGet();
  }

  private static final class Table {
    private static final VarHandle FIELD;
    static {
      try {
        var lookup = MethodHandles.privateLookupIn(FactionManager.class, MethodHandles.lookup());
        FIELD = lookup.findVarHandle(FactionManager.class, "relations", Map.class);
      } catch (ReflectiveOperationException e) {
        throw new ExceptionInInitializerError(e);
      }
    }

    static Map<?, ?> get(FactionManager manager) {
      return (Map<?, ?>) FIELD.get(manager);
    }
  }

  private static final class Snapshot {
    final FactionManager manager;
    final Map<?, ?> relations;
    final int count;
    final FactionAPI[] factions;
    final String[] ids;
    final int[] weights;
    final Integer[] penalties;
    final long version;

    Snapshot(FactionManager manager, Map<?, ?> relations, Map<FactionAPI, Integer> weights, long version) {
      this.manager = manager;
      this.relations = relations;
      this.count = relations.size();
      this.version = version;
      int n = weights.size();
      factions = new FactionAPI[n];
      ids = new String[n];
      this.weights = new int[n];
      penalties = new Integer[n];
      int i = 0;
      for (var entry : weights.entrySet()) {
        factions[i] = entry.getKey();
        ids[i] = factions[i].getId();
        this.weights[i++] = entry.getValue();
      }
    }

    boolean matches(FactionManager manager, Map<?, ?> table, Map<FactionAPI, Integer> weights, long version) {
      if (version != this.version || manager != this.manager || table != relations || table.size() != count
          || weights.size() != factions.length)
        return false;
      int i = 0;
      for (var entry : weights.entrySet()) {
        if (factions[i] != entry.getKey() || !ids[i].equals(factions[i].getId()) || this.weights[i] != entry.getValue())
          return false;
        i++;
      }
      return true;
    }

    void copyTo(Map<FactionAPI, Integer> result) {
      for (int i = 0; i < factions.length; i++) result.put(factions[i], penalties[i]);
    }

    void read(Map<FactionAPI, Integer> result, boolean compare) {
      for (int i = 0; i < factions.length; i++) {
        Integer value = result.get(factions[i]);
        if (value == null || compare && !value.equals(penalties[i])) {
          failure = new IllegalStateException(
              "Hostility sum mismatch for " + ids[i] + " predicted=" + penalties[i] + " original=" + value);
          throw failure;
        }
        penalties[i] = value;
      }
    }
  }

  // Only the original branch with stock factions uses the cache. Unfamiliar inputs still
  // see all callbacks. The incoming maps are private to this constructor and never reused.
  private static Map<FactionAPI, Integer> pending;
  private static Snapshot candidate;
  private static boolean compare;

  @SuppressWarnings("deprecation") // Match the exact manager queried by RC10 Faction.getRelation().
  public static boolean reuse(Map<FactionAPI, Integer> weights, Map<FactionAPI, Integer> result) {
    if (Thread.currentThread() != owner || !changeInstalled) return false;
    if (probe != null) probe.visit();
    pending = null;
    candidate = null;
    if (weights.getClass() != LinkedHashMap.class || result.getClass() != HashMap.class || weights.size() < 2
        || result.size() != weights.size())
      return false;
    for (var faction : weights.keySet()) {
      if (faction == null || faction.getClass() != Faction.class || faction.getId() == null
          || !Integer.valueOf(0).equals(result.get(faction)))
        return false;
    }
    var manager = FactionManager.getInstance();
    if (manager == null || manager.getClass() != FactionManager.class) return false;
    var relations = Table.get(manager);
    if (relations == null || relations.getClass() != HashMap.class) return false;
    long before = revision.get();
    compare = last != null && last.matches(manager, relations, weights, before);
    boolean verify = probe != null && probe.verify(weights.size(), compare);
    if (compare && !verify) {
      last.copyTo(result);
      return true;
    }
    candidate = compare ? last : new Snapshot(manager, relations, weights, before);
    pending = weights;
    return false;
  }

  public static void completed(Map<FactionAPI, Integer> weights, Map<FactionAPI, Integer> result) {
    if (Thread.currentThread() != owner || pending != weights) return;
    var snapshot = candidate;
    pending = null;
    candidate = null;
    if (snapshot.version != revision.get()) return;
    snapshot.read(result, compare);
    if (compare) probe.checked();
    last = snapshot;
  }

  static void release() {
    owner = null;
    last = candidate = null;
    pending = null;
    probe = null;
  }

  public static void finish() {
    release();
    if (failure != null) throw failure;
    if (!installed()) throw new IllegalStateException("Incomplete hostility sum hooks");
  }

  private static boolean write(CodeElement e) {
    return e instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD
        && f.owner().asInternalName().equals(RELATION) && f.name().equalsString("value") && f.type().equalsString("F");
  }

  public static byte[] relations(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    int constructors = 0, setters = 0;
    for (var method : model.methods()) {
      long writes = method.code().orElseThrow().elementStream().filter(HostilitySums::write).count();
      if (writes == 0) continue;
      if (writes != 1) throw new IllegalStateException("Ambiguous relation write");
      if (method.methodName().equalsString("<init>") && method.methodType().equalsString("()V")) constructors++;
      else if (method.methodName().equalsString("setValue") && method.methodType().equalsString("(F)V")) setters++;
      else throw new IllegalStateException("Unknown relation value write");
    }
    if (constructors != 1 || setters != 1) throw new IllegalStateException("Missing relation writes");
    var bytes = cf.transformClass(model, ClassTransform.transformingMethodBodies((b, e) -> {
      b.with(e);
      if (write(e)) b.invokestatic(HERE, "changed", MethodTypeDesc.ofDescriptor("()V"));
    }));
    changeInstalled = true;
    return bytes;
  }

  private static void loadMaps(CodeBuilder b, ClassDesc type) {
    var map = ClassDesc.of("java.util.Map");
    b.aload(0).getfield(type, "o00000", map).aload(0).getfield(type, "Ó00000", map);
  }

  private static boolean call(Instruction op, Opcode opcode, String owner, String name, String descriptor) {
    return op instanceof InvokeInstruction i && i.opcode() == opcode && i.owner().asInternalName().equals(owner)
        && i.name().equalsString(name) && i.type().equalsString(descriptor);
  }

  // A hit in fast mode bypasses the comparison loop. Prove its entire region including all
  // side effects, local slots and edges. In particular no callback may trail the sum.
  private static void checkLoop(CodeModel body, List<Instruction> code, int start) {
    if (code.size() - start != 61 || !body.exceptionHandlers().isEmpty())
      throw new IllegalStateException("Unexpected hostility loop length or handlers");
    var index = new HashMap<Label, Integer>();
    int next = -start;
    for (var element : body) {
      if (element instanceof LabelTarget target) index.put(target.label(), next);
      if (element instanceof Instruction) next++;
    }
    String faction = "com/fs/starfarer/api/campaign/FactionAPI";
    for (int pc = 0; pc < code.size(); pc++) {
      var op = code.get(pc);
      int i = pc - start;
      if (i < 0) {
        if (op instanceof BranchInstruction jump && index.get(jump.target()) > 0 || op instanceof TableSwitchInstruction
            || op instanceof LookupSwitchInstruction || op instanceof ReturnInstruction)
          throw new IllegalStateException("Unexpected hostility entry");
        continue;
      }
      boolean valid = switch (i) {
        case 0, 10, 28, 39, 44 -> op.opcode() == Opcode.ALOAD_0;
        case 1, 11, 29, 40,
            45 ->
          op instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
              && f.owner().asInternalName().equals(AGGREGATE) && f.type().equalsString(MAP)
              && f.name().equalsString(i == 29 || i == 40 ? "Ó00000" : "o00000");
        case 2, 12 -> call(op, Opcode.INVOKEINTERFACE, "java/util/Map", "keySet", "()Ljava/util/Set;");
        case 3, 13 -> call(op, Opcode.INVOKEINTERFACE, "java/util/Set", "iterator", "()Ljava/util/Iterator;");
        case 4, 9, 14, 19, 33, 38 ->
          op instanceof StoreInstruction s && s.typeKind() == TypeKind.REFERENCE && s.slot() == switch (i) {
            case 4 -> 3;
            case 9 -> 2;
            case 14 -> 5;
            case 19 -> 4;
            default -> 6;
          };
        case 5, 15, 22, 23, 27, 35, 56, 59 -> op instanceof BranchInstruction jump && op.opcode() == switch (i) {
          case 22 -> Opcode.IF_ACMPNE;
          case 27 -> Opcode.IFEQ;
          case 35 -> Opcode.IFNONNULL;
          case 56, 59 -> Opcode.IFNE;
          default -> Opcode.GOTO;
        } && index.get(jump.target()) == switch (i) {
          case 5 -> 57;
          case 22 -> 24;
          case 35 -> 39;
          case 56 -> 16;
          case 59 -> 6;
          default -> 54;
        };
        case 6, 16, 20, 21, 24, 25, 30, 34, 41, 42, 46, 54, 57 ->
          op instanceof LoadInstruction l && l.typeKind() == TypeKind.REFERENCE && l.slot() == switch (i) {
            case 6, 57 -> 3;
            case 16, 54 -> 5;
            case 21, 25, 46 -> 4;
            case 34, 42 -> 6;
            default -> 2;
          };
        case 7, 17 -> call(op, Opcode.INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;");
        case 8, 18, 32, 48 -> op instanceof TypeCheckInstruction t && t.opcode() == Opcode.CHECKCAST
            && t.type().asInternalName().equals(i < 20 ? faction : "java/lang/Integer");
        case 26 -> call(op, Opcode.INVOKEINTERFACE, faction, "isHostileTo", "(L" + faction + ";)Z");
        case 31, 47 ->
          call(op, Opcode.INVOKEINTERFACE, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
        case 36 -> op.opcode() == Opcode.ICONST_0;
        case 37, 51 -> call(op, Opcode.INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
        case 43, 49 -> call(op, Opcode.INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I");
        case 50 -> op.opcode() == Opcode.IADD;
        case 52 -> call(op, Opcode.INVOKEINTERFACE, "java/util/Map", "put",
            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
        case 53 -> op.opcode() == Opcode.POP;
        case 55, 58 -> call(op, Opcode.INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z");
        case 60 -> op.opcode() == Opcode.RETURN;
        default -> false;
      };
      if (!valid) throw new IllegalStateException("Unexpected hostility operation " + i + " " + op);
    }
  }

  public static byte[] aggregate(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var init = model.methods().stream()
        .filter(m -> m.methodName().equalsString("<init>") && m.methodType().equalsString("(Ljava/util/List;)V"))
        .findFirst().orElseThrow();
    var code = init.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    int start = code.size() - 61;
    if (start <= 0 || !model.thisClass().asInternalName().equals(AGGREGATE))
      throw new IllegalStateException("Unexpected commodity aggregate");
    checkLoop(init.code().orElseThrow(), code, start);
    var type = model.thisClass().asSymbol();
    var bytes = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == init, new CodeTransform() {
      int pc;
      @Override
      public void accept(CodeBuilder b, CodeElement e) {
        if (e instanceof Instruction && pc++ == start) {
          loadMaps(b, type);
          b.invokestatic(HERE, "reuse", MethodTypeDesc.ofDescriptor(ARGS + "Z")).ifThen(CodeBuilder::return_);
        }
        if (e instanceof ReturnInstruction) {
          loadMaps(b, type);
          b.invokestatic(HERE, "completed", MethodTypeDesc.ofDescriptor(ARGS + "V"));
        }
        b.with(e);
      }
    }));
    sumsInstalled = true;
    return bytes;
  }
}
