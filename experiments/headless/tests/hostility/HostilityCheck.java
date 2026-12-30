import com.starsector.prepatcher.headless.core.HostilitySums;
import com.starsector.prepatcher.headless.core.RelationKeys;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.campaign.Faction;
import com.fs.starfarer.campaign.FactionManager;
import com.starsector.prepatcher.agent.RepairFixture;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.lang.reflect.Proxy;
import java.security.ProtectionDomain;
import java.util.*;

/** Compare the real commodity constructor, Faction, Relation and FactionManager without a sector. */
public final class HostilityCheck {
  private static FactionManager active;
  private static int reads;

  public static FactionManager manager() {
    reads++;
    return active;
  }

  public static final class Agent implements ClassFileTransformer {
    private static final String MODE = System.getProperty("hostility");
    private static final boolean OPT = !"off".equals(MODE);
    private static final boolean KEYS = Boolean.getBoolean("relationKeys");
    private static final String FACTION = "com/fs/starfarer/campaign/Faction";
    private static volatile Throwable failure;
    private static boolean shortened, redirected;

    public static void premain(String args, Instrumentation inst) {
      inst.addTransformer(new Agent());
    }

    private static byte[] fixture(String name, byte[] raw) {
      var cf = ClassFile.of();
      var model = cf.parse(raw);
      if (FACTION.equals(name)) {
        return cf.transformClass(model,
            ClassTransform.transformingMethods(
                m -> m.methodName().equalsString("<init>") && m.methodType().equalsString("(Ljava/lang/String;)V"),
                (b, e) -> {
                  if (!(e instanceof CodeModel body)) {
                    b.with(e);
                    return;
                  }
                  b.withCode(c -> {
                    int pc = 0;
                    for (var element : body) if (element instanceof Instruction i) {
                      c.with(i);
                      if (pc == 331 && i instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD
                          && f.owner().asInternalName().equals(FACTION) && f.name().equalsString("id")
                          && f.type().equalsString("Ljava/lang/String;")) {
                        c.return_();
                        shortened = true;
                        return;
                      }
                      pc += i.sizeInBytes();
                    }
                    throw new AssertionError("Unexpected Faction constructor");
                  });
                }));
      }
      var desc = "()L" + RelationKeys.TARGET + ";";
      return cf.transformClass(model,
          ClassTransform.transformingMethods(
              m -> m.methodName().equalsString("readResolve") && m.methodType().equalsString("()Ljava/lang/Object;"),
              (b, e) -> {
                if (e instanceof CodeModel) b.withCode(c -> c.aload(0).areturn());
                else b.with(e);
              }).andThen(ClassTransform.transformingMethods(
                  m -> m.methodName().equalsString("getInstance") && m.methodType().equalsString(desc), (b, e) -> {
                    if (e instanceof CodeModel) {
                      b.withCode(c -> c
                          .invokestatic(ClassDesc.of("HostilityCheck"), "manager", MethodTypeDesc.ofDescriptor(desc))
                          .areturn());
                      redirected = true;
                    } else b.with(e);
                  })));
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] raw) {
      if (name == null || !name.startsWith("com/fs/")) return null;
      try {
        var out = raw;
        if (FACTION.equals(name) || RelationKeys.TARGET.equals(name)) out = fixture(name, out);
        if (KEYS && RelationKeys.TARGET.equals(name)) out = RelationKeys.apply(out);
        if (OPT && HostilitySums.RELATION.equals(name)) out = HostilitySums.relations(out);
        if (OPT && HostilitySums.AGGREGATE.equals(name)) out = HostilitySums.aggregate(out);
        var fixed = RepairFixture.apply(name, out);
        return fixed != null ? fixed : out == raw ? null : out;
      } catch (RuntimeException | LinkageError | AssertionError error) {
        failure = error;
        error.printStackTrace();
        return null;
      }
    }
  }

  private static MarketAPI market(Faction f, int size) {
    return (MarketAPI) Proxy.newProxyInstance(HostilityCheck.class.getClassLoader(), new Class<?>[]{MarketAPI.class},
        (p, m, a) -> switch (m.getName()) {
          case "getSize" -> size;
          case "getFaction" -> f;
          default -> throw new AssertionError(m);
        });
  }

  private static void check(String label, boolean hit, Faction a, Faction b, Faction c, int bSize, int x, int y, int z)
      throws Exception {
    var type = Class.forName(HostilitySums.AGGREGATE.replace('/', '.'));
    var markets = List.of(market(a, 2), market(a, 5), market(b, bSize), market(c, 9));
    int before = reads;
    var data = type.getConstructor(List.class).newInstance(markets);
    int delta = reads - before;
    // A stock three-faction pass reads the manager six times. A hit can only
    // read it for identity validation. Verification mode must run the full loop.
    if (("fast".equals(Agent.MODE) && hit) != (delta < 6)) throw new AssertionError(label + " manager reads=" + delta);
    var weights = (Map<?, ?>) type.getField("o00000").get(data);
    var sums = (Map<?, ?>) type.getField("Ó00000").get(data);
    float total = type.getField("new").getFloat(data);
    var ids = List.of(a, b, c);
    if (!weights.equals(Map.of(a, 4, b, bSize - 2, c, 7)) || total != 9 + bSize
        || !sums.equals(Map.of(a, x, b, y, c, z)))
      throw new AssertionError(label + " " + sums);
    var keys = weights.keySet().iterator();
    for (var id : ids) if (keys.next() != id || sums.keySet().stream().noneMatch(k -> k == id))
      throw new AssertionError(label + " faction identity");
    System.out.printf("Case %s total=%.0f weights=%s enemies=%s%n", label, total, weights.values(),
        ids.stream().map(sums::get).toList());
  }

  private static void edges() throws Exception {
    var type = Class.forName(HostilitySums.AGGREGATE.replace('/', '.'));
    var ctor = type.getConstructor(List.class);
    var field = type.getField("Ó00000");
    var a = new Faction("a_b");
    var b = new Faction("c");
    var c = new Faction("a");
    var d = new Faction("b_c");
    int before = reads;
    var empty = field.get(ctor.newInstance(List.of()));
    var one = field.get(ctor.newInstance(List.of(market(a, 2), market(a, 6))));
    if (!empty.equals(Map.of()) || !one.equals(Map.of(a, 0)) || reads != before)
      throw new AssertionError("Queried relations without a pair");
    active = new FactionManager();
    a.setRelationship("c", -1f);
    // "a_b" + "c" and "a" + "b_c" share the RC10 string key. The first
    // reverse lookup of b_c -> a overwrites only one direction of a_b -> c.
    var markets = new ArrayList<MarketAPI>();
    for (int i = 0; i < 24; i++) markets.add(market(a, 9));
    markets.addAll(List.of(market(b, 7), market(c, 9), market(d, 6)));
    for (int i = 0; i < 3; i++) {
      before = reads;
      var sums = (Map<?, ?>) field.get(ctor.newInstance(markets));
      var expected = i == 0 ? Map.of(a, 5, b, 168, c, 4, d, 0) : Map.of(a, 0, b, 168, c, 0, d, 0);
      if (!expected.equals(sums) || (i == 2 && "fast".equals(Agent.MODE)) != (reads - before < 12))
        throw new AssertionError("Directional key collision " + sums);
      System.out.printf("Case collision-%d enemies=%s%n", i, List.of(a, b, c, d).stream().map(sums::get).toList());
    }
  }

  private static void test() throws Exception {
    var table = FactionManager.class.getDeclaredField("relations");
    table.setAccessible(true);
    var a = new Faction("a");
    var b = new Faction("b");
    var c = new Faction("c");
    var other = new FactionManager();
    active = other;
    for (var id : List.of("a", "d")) {
      active.getRelation(id, "b");
      active.getRelation(id, "c");
    }
    active.getRelation("b", "c");
    var neutral = table.get(other);
    active = new FactionManager();
    active.getRelation("d", "b").setValue(-1f);
    active.getRelation("d", "c");
    a.setRelationship("b", -.50f);
    if (!a.isHostileTo(b) || !b.isHostileTo(a) || a.getRelation("b") != b.getRelation("a"))
      throw new AssertionError("RC10 symmetric relation");
    var original = (Map<?, ?>) table.get(active);
    if (original.size() != 6) throw new AssertionError();
    check("populate", false, a, b, c, 7, 5, 4, 0);
    if (original.size() != 10 || original.get("b_c") != original.get("c_b"))
      throw new AssertionError("Missing relation side effects");
    check("stable", false, a, b, c, 7, 5, 4, 0);
    check("repeat", true, a, b, c, 7, 5, 4, 0);
    var worker = new java.util.concurrent.FutureTask<Void>(() -> {
      check("worker", false, a, b, c, 7, 5, 4, 0);
      return null;
    });
    Thread.ofPlatform().start(worker);
    worker.get();
    check("owner", true, a, b, c, 7, 5, 4, 0);
    b.getRelation("a").setValue(-.49f);
    if (a.isHostileTo(b)) throw new AssertionError("RC10 threshold");
    check("setter", false, a, b, c, 7, 0, 0, 0);
    check("repeat-setter", true, a, b, c, 7, 0, 0, 0);
    b.adjustRelationship("c", -2f);
    if (c.getRelationship("b") != -1) throw new AssertionError("Clamp");
    check("adjust", false, a, b, c, 7, 0, 7, 5);
    check("weight", false, a, b, c, 8, 0, 7, 6);
    check("repeat-weight", true, a, b, c, 8, 0, 7, 6);
    var replacement = new Faction("a");
    check("equal-id", false, replacement, b, c, 8, 0, 7, 6);
    replacement.setId("d");
    check("mutable-id", false, replacement, b, c, 8, 6, 11, 6);
    table.set(other, original);
    active = other;
    check("manager", false, replacement, b, c, 8, 6, 11, 6);
    check("repeat-manager", true, replacement, b, c, 8, 6, 11, 6);
    table.set(active, neutral); // Same size, same manager, different relations.
    check("table", false, replacement, b, c, 8, 0, 0, 0);
    check("repeat-table", true, replacement, b, c, 8, 0, 0, 0);

    var custom = new Faction("a") {
      int calls;
      @Override
      public boolean isHostileTo(FactionAPI faction) {
        if (++calls % 2 == 1) {
          try {
            check("nested", true, replacement, b, c, 8, 0, 0, 0);
          } catch (Exception e) {
            throw new AssertionError(e);
          }
        }
        super.isHostileTo(faction);
        return true; // Asymmetric, even for the same ID as a native faction.
      }
    };
    check("subclass", false, custom, b, c, 8, 13, 0, 0);
    check("repeat-subclass", false, custom, b, c, 8, 13, 0, 0);
    if (custom.calls != 4) throw new AssertionError("Skipped faction callback");
    active = new FactionManager() {};
    table.set(active, neutral);
    check("sub-manager", false, replacement, b, c, 8, 0, 0, 0);
    check("repeat-sub-manager", false, replacement, b, c, 8, 0, 0, 0);
  }

  private static void rejectSubtraction() throws Exception {
    byte[] raw;
    try (var in = HostilityCheck.class.getResourceAsStream("/" + HostilitySums.AGGREGATE + ".class")) {
      raw = Objects.requireNonNull(in).readAllBytes();
    }
    var cf = ClassFile.of();
    int[] pc = {0}, changed = {0};
    var corrupt = cf.transformClass(cf.parse(raw), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("<init>") && m.methodType().equalsString("(Ljava/util/List;)V"), (b, e) -> {
          // Change only the penalty calculation, leaving the earlier weight addition intact.
          if (pc[0] == 328 && e instanceof Instruction i && i.opcode() == Opcode.IADD) {
            b.isub();
            changed[0]++;
          } else b.with(e);
          if (e instanceof Instruction i) pc[0] += i.sizeInBytes();
        }));
    if (changed[0] != 1) throw new AssertionError("RC10 penalty site");
    try {
      HostilitySums.aggregate(corrupt);
      throw new AssertionError("Accepted subtractive hostility loop");
    } catch (IllegalStateException expected) {
      if (!expected.getMessage().contains("hostility operation 50 ")) throw expected;
    }
  }

  public static void main(String[] args) throws Exception {
    boolean standalone = args.length != 0;
    if (standalone) HostilitySums.start();
    else if (Agent.OPT) HostilityProbe.start();
    test();
    edges();
    if (Agent.failure != null || !Agent.shortened || !Agent.redirected || Agent.KEYS && !RelationKeys.installed())
      throw new AssertionError("RC10 instrumentation", Agent.failure);
    if (Agent.OPT) {
      if (standalone) HostilitySums.finish();
      else HostilityProbe.finish();
      rejectSubtraction();
    }
  }
}
