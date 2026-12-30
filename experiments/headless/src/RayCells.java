import com.fs.starfarer.api.combat.CollisionGridAPI;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.lang.invoke.*;
import java.security.ProtectionDomain;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Headless only. Reuse an ordered candidate array for equal cell rectangles of one RC10 grid. */
public final class RayCells {
  static final String GRID = "com/fs/starfarer/combat/E/G", RAYS = "com/fs/starfarer/combat/E/A";
  private static final String CACHE = "headless$rayCells";
  private static final String QUERY = "(Lorg/lwjgl/util/vector/Vector2f;FF)Ljava/util/Iterator;";
  private static final String HELPER = "(Lcom/fs/starfarer/api/combat/CollisionGridAPI;" + QUERY.substring(1);
  private static final ClassDesc HERE = ClassDesc.of("RayCells");
  private static final boolean VERIFY = Boolean.getBoolean("rayCellsVerify");
  private static volatile boolean gridInstalled, raysInstalled;
  private static volatile Throwable failure;
  private static Thread owner;
  private static final boolean AI = Boolean.getBoolean("aiCells");
  static final String DEFENSE = "com/fs/starfarer/combat/ai/Object", FIRE = "com/fs/starfarer/combat/ai/O00O";
  static final class Stats {
    final String name;
    long calls, hits, misses, fallback, checked, entries;
    Stats(String name) {
      this.name = name;
    }

    void report() {
      System.out.printf("[%s] calls=%d hits=%d misses=%d fallback=%d verified=%d entries=%d%n", name, calls, hits,
          misses, fallback, checked, entries);
      if (VERIFY && (checked != hits + misses || calls != checked + fallback))
        throw new AssertionError("Incomplete grid verification for " + name);
    }
  }
  static final Stats rays = new Stats("RayCells"), defense = new Stats("DefenseCells"), fire = new Stats("FireCells");

  private RayCells() {}

  public static void register(Instrumentation instrumentation, boolean afterContours) {
    owner = Thread.currentThread();
    instrumentation.addTransformer(new Hooks(afterContours));
  }

  public static void report() {
    rays.report();
    if (AI) {
      defense.report();
      fire.report();
    }
    if (!gridInstalled || !raysInstalled || failure != null)
      throw new AssertionError("Ray cell query unavailable", failure);
    if (VERIFY && rays.hits == 0)
      throw new AssertionError("Ray cell verification requires a repeated query and complete accounting");
    if (AI && VERIFY && (defense.checked == 0 || fire.checked == 0))
      throw new AssertionError("Both AI queries must be verified");
  }

  private static byte[] initializer(ClassModel model) {
    return model.methods().stream().filter(m -> m.methodName().equalsString("<clinit>")).findFirst().orElseThrow()
        .findAttribute(Attributes.code()).orElseThrow().codeArray();
  }

  private record Hooks(boolean afterContours) implements ClassFileTransformer {
    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
      boolean ai = AI && (DEFENSE.equals(name) || FIRE.equals(name));
      if ((!RAYS.equals(name) && !GRID.equals(name) && !ai) || loader != RayCells.class.getClassLoader()) return null;
      try {
        if (previous != null) throw new IllegalStateException("Late ray transformer");
        var cf = ai
            ? ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)))
            : ClassFile.of();
        var model = cf.parse(input);
        if (GRID.equals(name)) {
          var grid = model.thisClass().asSymbol();
          int[] edits = {0, 0};
          var invalidate =
              ClassTransform
                  .transformingMethodBodies(
                      m -> m.methodType().equalsString("(IILjava/lang/Object;)V")
                          && (m.methodName().equalsString("super") || m.methodName().equalsString("Ò00000")),
                      (b, e) -> {
                        b.with(e);
                        if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
                            && i.owner().asInternalName().equals("java/util/List")
                            && i.type().equalsString("(Ljava/lang/Object;)Z")
                            && (i.name().equalsString("add") || i.name().equalsString("remove"))) {
                          edits[i.name().equalsString("add") ? 0 : 1]++;
                          // Always discard after the actual operation, including reentrant remove via custom equals.
                          b.aload(0).aconst_null().putfield(grid, CACHE, HERE);
                        }
                      });
          var out = cf.transformClass(model, invalidate.andThen(ClassTransform.endHandler(b -> b.withField(CACHE, HERE,
              ClassFile.ACC_PRIVATE | ClassFile.ACC_TRANSIENT | ClassFile.ACC_SYNTHETIC))));
          if (edits[0] != 1 || edits[1] != 1) throw new IllegalStateException("RC10 grid mutations");
          // A campaign or direct timer adapter may already have removed the Sys call.
          // Both passes share the constant pool. Preserve the entire current initializer.
          if (!java.util.Arrays.equals(initializer(model), initializer(cf.parse(out))))
            throw new IllegalStateException("Ray cache changed grid timer initialization");
          gridInstalled = true;
          return out;
        }
        if (!ai && afterContours) ContourFilter.requirePreserved(model);
        // The two RC10 AI loops consume a private snapshot using only next and hasNext.
        // Leave the separate missile selection loop and the public grid interface alone.
        String descriptor = DEFENSE.equals(name) ? "(FLcom/fs/starfarer/combat/ai/Object$o;FFFZ)F"
            : FIRE.equals(name) ? "()V" : "(Ljava/util/List;Ljava/util/List;F)V";
        String helper = DEFENSE.equals(name) ? "assess" : FIRE.equals(name) ? "target" : "query";
        int[] edits = {0};
        var out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
            m -> m.methodName().equalsString("o00000") && m.methodType().equalsString(descriptor), (b, e) -> {
              if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
                  && i.owner().asInternalName().equals(GRID) && i.name().equalsString("getCheckIterator")
                  && i.type().equalsString(QUERY)) {
                edits[0]++;
                b.invokestatic(HERE, helper, MethodTypeDesc.ofDescriptor(HELPER));
              } else b.with(e);
            }));
        if (edits[0] != 1) throw new IllegalStateException("RC10 grid site in " + name);
        if (ai) return out;
        if (afterContours) ContourFilter.requirePreserved(cf.parse(out));
        raysInstalled = true;
        return out;
      } catch (Throwable problem) {
        failure = problem;
        problem.printStackTrace();
        return null;
      }
    }

  }

  // G's Java package conflicts with the obfuscated E class. Resolve once, after transformation.
  private static final class Access {
    static final Class<?> G;
    static final MethodHandle GET, PUT, CELLS, X, Y, STEP;
    static {
      try {
        G = Class.forName(GRID.replace('/', '.'));
        var lookup = MethodHandles.privateLookupIn(G, MethodHandles.lookup());
        GET = lookup.findGetter(G, CACHE, RayCells.class)
            .asType(MethodType.methodType(RayCells.class, CollisionGridAPI.class));
        PUT = lookup.findSetter(G, CACHE, RayCells.class)
            .asType(MethodType.methodType(void.class, CollisionGridAPI.class, RayCells.class));
        CELLS = lookup.findGetter(G, "class", List[][].class);
        X = lookup.findGetter(G, "o00000", int.class);
        Y = lookup.findGetter(G, "õ00000", int.class);
        STEP = lookup.findGetter(G, "new", float.class);
      } catch (ReflectiveOperationException ex) {
        throw new ExceptionInInitializerError(ex);
      }
    }
  }

  private static final ClassValue<Boolean> IDENTITY = new ClassValue<>() {
    @Override
    protected Boolean computeValue(Class<?> type) {
      try {
        // A treeified HashMap bucket may invoke a mod's compareTo even with identity equality.
        return !Comparable.class.isAssignableFrom(type)
            && type.getMethod("hashCode").getDeclaringClass() == Object.class
            && type.getMethod("equals", Object.class).getDeclaringClass() == Object.class;
      } catch (ReflectiveOperationException | LinkageError | SecurityException unknown) {
        return false;
      }
    }
  };

  private static final int SIZE = 256;
  private static final Object[] EMPTY = {};
  private final long[] keys = new long[SIZE];
  private final Object[][] values = new Object[SIZE][];
  private final IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
  private final ArrayList<Object> ordered = new ArrayList<>();
  private List<?>[][] cells;
  private int x, y;
  private float step;
  private Class<?> last;

  // Copy RC10's integer truncation exactly, including its rounding around a negative map origin.
  private Object[] select(Vector2f p, float w, float h, Stats stats) {
    int a = Math.max(0, (int) (x + (p.x - w / 2) / step));
    int b = Math.min(cells.length - 1, (int) (x + (p.x + w / 2) / step));
    int c = Math.max(0, (int) (y + (p.y - h / 2) / step));
    int d = Math.min(cells[0].length - 1, (int) (y + (p.y + h / 2) / step));
    if (b < a || d < c) {
      stats.misses++;
      return EMPTY;
    }
    long key = ((long) a << 48) | ((long) b << 32) | ((long) c << 16) | d;
    int slot = (int) ((key * 0x9E3779B97F4A7C15L) >>> 56);
    if (keys[slot] == key && values[slot] != null) {
      stats.hits++;
      return values[slot];
    }
    ordered.clear();
    seen.clear();
    for (int i = a; i <= b; i++) for (int j = c; j <= d; j++) {
      var list = cells[i][j];
      if (list == null) continue;
      if (list.getClass() != ArrayList.class) return null;
      for (int k = 0, n = list.size(); k < n; k++) {
        Object v = list.get(k);
        if (v == null) return null;
        if (last != v.getClass()) {
          if (!IDENTITY.get(v.getClass())) return null;
          last = v.getClass();
        }
        // Also assigns the first identity hash in the same visit order as LinkedHashSet.
        if (seen.put(v, Boolean.TRUE) == null) ordered.add(v);
      }
    }
    stats.misses++;
    keys[slot] = key;
    return values[slot] = ordered.isEmpty() ? EMPTY : ordered.toArray();
  }

  public static Iterator<Object> query(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    return query(grid, p, w, h, rays);
  }

  public static Iterator<Object> assess(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    return query(grid, p, w, h, defense);
  }

  public static Iterator<Object> target(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    return query(grid, p, w, h, fire);
  }

  private static Iterator<Object> query(CollisionGridAPI grid, Vector2f p, float w, float h, Stats stats)
      throws Throwable {
    if (Thread.currentThread() != owner || !gridInstalled || grid.getClass() != Access.G)
      return grid.getCheckIterator(p, w, h);
    stats.calls++;
    RayCells cache = (RayCells) Access.GET.invokeExact(grid);
    if (cache == null) {
      cache = new RayCells();
      cache.cells = (List<?>[][]) Access.CELLS.invoke(grid);
      if (cache.cells.length == 0 || cache.cells.length > 65536 || cache.cells[0].length > 65536) {
        stats.fallback++;
        return grid.getCheckIterator(p, w, h);
      }
      cache.x = (int) Access.X.invoke(grid);
      cache.y = (int) Access.Y.invoke(grid);
      cache.step = (float) Access.STEP.invoke(grid);
      Access.PUT.invokeExact(grid, cache);
    }
    var data = cache.select(p, w, h, stats);
    if (data == null) {
      stats.fallback++;
      return grid.getCheckIterator(p, w, h);
    }
    if (VERIFY) {
      var ref = grid.getCheckIterator(p, w, h);
      for (Object value : data) if (!ref.hasNext() || ref.next() != value) throw mismatch(stats);
      if (ref.hasNext()) throw mismatch(stats);
      stats.checked++;
      stats.entries += data.length;
    }
    return data.length == 0 ? Collections.emptyIterator() : new Cursor(data);
  }

  private static AssertionError mismatch(Stats stats) {
    var error = new AssertionError("Different RC10 grid candidates at " + stats.name + " query " + stats.calls);
    failure = error;
    return error;
  }

  private static final class Cursor implements Iterator<Object> {
    final Object[] values;
    int index;
    Cursor(Object[] values) {
      this.values = values;
    }
    @Override
    public boolean hasNext() {
      return index < values.length;
    }
    @Override
    public Object next() {
      if (index >= values.length) throw new NoSuchElementException();
      return values[index++];
    }
  }
}
