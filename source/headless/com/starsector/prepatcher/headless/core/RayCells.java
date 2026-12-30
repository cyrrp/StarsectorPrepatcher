package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.combat.CollisionGridAPI;
import com.fs.starfarer.combat.entities.MovingRay;
import com.fs.starfarer.combat.entities.Ship;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Headless only. Reuse an ordered candidate array for equal cell rectangles of one RC10 grid. */
public final class RayCells {
  static final String GRID = "com/fs/starfarer/combat/E/G", RAYS = ContourFilter.TARGET;
  private static final String CACHE = "headless$rayCells";
  private static final String QUERY = "(Lorg/lwjgl/util/vector/Vector2f;FF)Ljava/util/Iterator;";
  private static final String HELPER = "(Lcom/fs/starfarer/api/combat/CollisionGridAPI;" + QUERY.substring(1);
  private static final ClassDesc HERE = RayCells.class.describeConstable().orElseThrow();
  static final boolean COUNT = CollisionQueries.diagnostics() != null;
  static final boolean VERIFY = COUNT && CollisionQueries.diagnostics().verifyRays();
  static volatile boolean gridInstalled, raysInstalled;
  static final String DEFENSE = "com/fs/starfarer/combat/ai/Object", FIRE = "com/fs/starfarer/combat/ai/O00O";
  static final String PILOT = "com/fs/starfarer/combat/ai/BasicShipAI",
      FIGHTER = "com/fs/starfarer/combat/ai/FighterAI";
  static final class Stats {
    final String name;
    long calls, hits, misses, fallback, checked, entries;
    Stats(String name) {
      this.name = name;
    }
  }
  static final Stats rays = COUNT ? new Stats("RayCells") : null;
  static final Stats pairs = COUNT ? new Stats("PairCells") : null;
  static final Stats defense = COUNT ? new Stats("DefenseCells") : null;
  static final Stats fire = COUNT ? new Stats("FireCells") : null;
  static final Stats avoidance = COUNT ? new Stats("AvoidanceCells") : null;

  private RayCells(boolean cache) {
    keys = cache ? new long[SIZE] : null;
    values = cache ? new Object[SIZE][] : null;
  }

  // Only for the private lists created by G.super. RC10 uses append and remove(Object).
  // After the first match at i (or a full miss), appends preserve the prefix without this ship.
  public static final class Cell extends ArrayList<Object> {
    private static final long serialVersionUID = 1L;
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

    private transient Object last;
    private transient int from;

    @Override
    public boolean remove(Object value) {
      if (value == null || value != last) {
        if (value == null || value.getClass() != Ship.class || !IDENTITY.get(value.getClass())) {
          try {
            return super.remove(value);
          } finally {
            last = null; // Custom equals can reenter before ArrayList removes the match.
          }
        }
        last = value;
        from = 0;
      }
      int i = from, n = size();
      while (i < n && get(i) != value) i++;
      from = i;
      if (i == n) return false;
      super.remove(i);
      return true;
    }
  }

  // Array component type marks the shared empty row without an extra field on G.
  // G.super's sole AASTORE obtains a private row before publishing a cell.
  public static List<?>[][] rows(int width, int height) {
    if (width < 2 || height <= 0) return new List<?>[width][height];
    var rows = new List<?>[width][];
    Arrays.fill(rows, new Cell[height]);
    return rows;
  }

  public static void putCell(List<?>[] row, int y, List<?> list, List<?>[][] rows, int x) {
    if (row instanceof Cell[]) {
      row = new List<?>[row.length];
      rows[x] = row;
    }
    row[y] = list;
  }

  private static byte[] initializer(ClassModel model) {
    return model.methods().stream().filter(m -> m.methodName().equalsString("<clinit>")).findFirst().orElseThrow()
        .findAttribute(Attributes.code()).orElseThrow().codeArray();
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input, boolean afterContours) {
    boolean steering = PILOT.equals(name) || FIGHTER.equals(name);
    boolean ai = steering || DEFENSE.equals(name) || FIRE.equals(name);
    var cf =
        ai ? ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)))
            : ClassFile.of();
    var model = cf.parse(input);
    if (GRID.equals(name)) {
      var grid = model.thisClass().asSymbol();
      var cell = Cell.class.describeConstable().orElseThrow();
      int[] edits = {0, 0, 0, 0, 0, 0};
      var rows = ClassDesc.ofDescriptor("[[Ljava/util/List;");
      var allocate = ClassTransform.transformingMethodBodies(
          m -> m.methodName().equalsString("<init>") && m.methodType().equalsString("(FFFFF)V"), (b, e) -> {
            if (e instanceof NewMultiArrayInstruction n && n.dimensions() == 2
                && n.arrayType().asSymbol().equals(rows)) {
              edits[4]++;
              b.invokestatic(HERE, "rows", MethodTypeDesc.ofDescriptor("(II)[[Ljava/util/List;"));
              return;
            }
            b.with(e);
          });
      var insert = ClassTransform.transformingMethodBodies(
          m -> m.methodName().equalsString("super") && m.methodType().equalsString("(IILjava/lang/Object;)V"),
          (b, e) -> {
            // G.super has row, y and cell on the stack. Pass the owning array and x only on first insert.
            if (e instanceof ArrayStoreInstruction i && i.opcode() == Opcode.AASTORE) {
              edits[5]++;
              b.aload(0).getfield(grid, "class", rows).iload(1).invokestatic(HERE, "putCell",
                  MethodTypeDesc.ofDescriptor("([Ljava/util/List;ILjava/util/List;[[Ljava/util/List;I)V"));
              return;
            }
            if (e instanceof NewObjectInstruction n && n.className().asInternalName().equals("java/util/ArrayList")) {
              edits[2]++;
              b.new_(cell);
              return;
            }
            if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESPECIAL
                && i.owner().asInternalName().equals("java/util/ArrayList") && i.name().equalsString("<init>")
                && i.type().equalsString("()V")) {
              edits[3]++;
              b.invokespecial(cell, "<init>", i.typeSymbol());
              return;
            }
            b.with(e);
          });
      var invalidate =
          ClassTransform.transformingMethodBodies(m -> m.methodType().equalsString("(IILjava/lang/Object;)V")
              && (m.methodName().equalsString("super") || m.methodName().equalsString("Ò00000")), (b, e) -> {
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
      var plan = allocate.andThen(insert).andThen(invalidate);
      var out = cf.transformClass(model, plan.andThen(ClassTransform.endHandler(
          b -> b.withField(CACHE, HERE, ClassFile.ACC_PRIVATE | ClassFile.ACC_TRANSIENT | ClassFile.ACC_SYNTHETIC))));
      for (int count : edits) if (count != 1) throw new IllegalStateException("RC10 grid mutations");
      // A campaign or direct timer adapter may already have removed the Sys call.
      // Both passes share the constant pool. Preserve the entire current initializer.
      if (!java.util.Arrays.equals(initializer(model), initializer(cf.parse(out))))
        throw new IllegalStateException("Ray cache changed grid timer initialization");
      gridInstalled = true;
      return out;
    }
    if (steering) {
      // Only these private RC10 scans consume snapshots via Iterator.hasNext and next.
      boolean pilot = PILOT.equals(name);
      int[] edits = new int[4];
      var plan = gridQuery("avoidMissiles", "()V", "avoid", false, edits, 0);
      if (pilot) plan = plan.andThen(gridQuery("avoidShipCollisions", "()V", "avoid", false, edits, 1))
          .andThen(gridQuery("avoidAsteroidCollisions", "()V", "avoid", false, edits, 2))
          .andThen(gridQuery("checkForPotentialMineTriggers", "()V", "avoid", false, edits, 3));
      var out = cf.transformClass(model, plan);
      if (edits[0] != 1 || pilot && (edits[1] != 1 || edits[2] != 1 || edits[3] != 2))
        throw new IllegalStateException("RC10 avoidance grid queries in " + name);
      return out;
    }
    if (!ai && afterContours) ContourFilter.requirePreserved(model);
    // Both remaining AI loops use only next and hasNext.
    // Leave the separate missile selection loop and the public grid interface alone.
    String descriptor = DEFENSE.equals(name) ? "(FLcom/fs/starfarer/combat/ai/Object$o;FFFZ)F"
        : FIRE.equals(name) ? "()V" : "(Ljava/util/List;Ljava/util/List;F)V";
    String helper = DEFENSE.equals(name) ? "assess" : FIRE.equals(name) ? "target" : "query";
    // Only the contour plan checks the exact RC10 collision loop and projection routine.
    boolean filter = !ai && afterContours;
    int[] edits = {0, 0, 0};
    var plan = gridQuery("o00000", descriptor, helper, filter, edits, 0);
    // The pair loop removes each body before querying. Each snapshot is used once.
    if (!ai) plan = plan.andThen(gridQuery("o00000", "(Ljava/util/List;F)V", "pairs", false, edits, 2));
    var out = cf.transformClass(model, plan);
    if (edits[0] != 1 || edits[1] != (filter ? 1 : 0) || edits[2] != (ai ? 0 : 1))
      throw new IllegalStateException("RC10 grid site in " + name);
    if (ai) return out;
    if (afterContours) ContourFilter.requirePreserved(cf.parse(out));
    raysInstalled = true;
    return out;
  }

  private static ClassTransform gridQuery(String method, String descriptor, String helper, boolean filter, int[] edits,
      int index) {
    return ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString(method) && m.methodType().equalsString(descriptor), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.owner().asInternalName().equals(GRID) && i.name().equalsString("getCheckIterator")
              && i.type().equalsString(QUERY)) {
            edits[index]++;
            b.invokestatic(HERE, helper, MethodTypeDesc.ofDescriptor(HELPER));
          } else {
            b.with(e);
            if (filter && e instanceof BranchInstruction jump && jump.opcode() == Opcode.IF_ACMPEQ) {
              // After isGhost and the source test, take their existing continue edge on a proven miss.
              edits[1]++;
              b.aload(6).aload(17)
                  .invokestatic(HERE, "miss", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;)Z"))
                  .ifne(jump.target());
            }
          }
        });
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

  private static final int SIZE = 256;
  private static final Object[] EMPTY = {};
  private final long[] keys;
  private final Object[][] values;
  private List<?>[][] cells;
  private int x, y;
  private float step;
  private Class<?> last;

  // Only the owner thread enters select. Lend the buffer to one miss at a time.
  private static Scratch scratch;

  // A prior hit can shorten the ray. Never reuse positions or bounds across candidates.
  public static boolean miss(Object source, Object target) {
    if (!ContourFilter.mathReady || source.getClass() != MovingRay.class || target.getClass() != Ship.class)
      return false;
    var ray = (MovingRay) source;
    var ship = (Ship) target;
    if (!missesLine(ray.getFrom(), ray.getTo(), ship.getLocation(), ship.getCollisionRadius())) return false;
    var shield = ship.getShield();
    if (shield != null && (shield.getClass() != com.fs.starfarer.combat.systems.G.class || shield.isOn())) return false;
    // E.C.hashCode calls ordinal on both classes. Leave invalid keys to RC10, including expired ships.
    return ray.getCollisionClass() != null && ship.getCollisionClass() != null;
  }

  // com.fs.util.oOOO.super's first null return. Use RC10 float order and the unclamped projection.
  static boolean missesLine(Vector2f a, Vector2f b, Vector2f p, float radius) {
    if (a == null || b == null || p == null) return false;
    float dx = b.x - a.x, dy = b.y - a.y;
    float length = dx * dx + dy * dy;
    if (length == 0f) return false;
    float t = ((p.x - a.x) * dx + (p.y - a.y) * dy) / length;
    float x = a.x + t * dx - p.x, y = a.y + t * dy - p.y;
    return x * x + y * y > radius * radius;
  }

  static void release() {
    scratch = null;
  }

  private static final class Scratch {
    final Object[] ordered = new Object[8192];
    final int[] slots = new int[ordered.length * 2];
    int base = 1, count;

    // [base, base + count) indexes this query. Older entries never refer to live objects.
    boolean add(Object value) {
      int i = System.identityHashCode(value) & (slots.length - 1);
      while (slots[i] >= base) {
        if (ordered[slots[i] - base] == value) return true;
        i = (i + 1) & (slots.length - 1);
      }
      if (count == ordered.length) return false; // Restart oversized rectangles with the RC10 iterator.
      slots[i] = base + count;
      ordered[count++] = value;
      return true;
    }

    void clear() {
      Arrays.fill(ordered, 0, count, null);
      base += count;
      count = 0;
      if (base > Integer.MAX_VALUE - ordered.length) {
        Arrays.fill(slots, 0);
        base = 1;
      }
    }
  }

  // Copy RC10's integer truncation exactly, including its rounding around a negative map origin.
  private Object[] select(Vector2f p, float w, float h, Stats stats) {
    int a = Math.max(0, (int) (x + (p.x - w / 2) / step));
    int b = Math.min(cells.length - 1, (int) (x + (p.x + w / 2) / step));
    int c = Math.max(0, (int) (y + (p.y - h / 2) / step));
    int d = Math.min(cells[0].length - 1, (int) (y + (p.y + h / 2) / step));
    if (b < a || d < c) {
      if (COUNT) stats.misses++;
      return EMPTY;
    }
    long key = ((long) a << 48) | ((long) b << 32) | ((long) c << 16) | d;
    int slot = (int) ((key * 0x9E3779B97F4A7C15L) >>> 56);
    if (keys != null && keys[slot] == key && values[slot] != null) {
      if (COUNT) stats.hits++;
      return values[slot];
    }
    Scratch work = scratch;
    if (work == null) work = new Scratch();
    scratch = null;
    try {
      Object[] result = collect(work, a, b, c, d);
      if (result == null) return null;
      if (COUNT) stats.misses++;
      if (keys == null) return result;
      keys[slot] = key;
      return values[slot] = result;
    } finally {
      work.clear();
      scratch = work;
    }
  }

  private Object[] collect(Scratch work, int a, int b, int c, int d) {
    for (int i = a; i <= b; i++) for (int j = c; j <= d; j++) {
      var list = cells[i][j];
      if (list == null) continue;
      if (list.getClass() != Cell.class && list.getClass() != ArrayList.class) return null;
      for (int k = 0, n = list.size(); k < n; k++) {
        Object v = list.get(k);
        if (v == null) return null;
        if (last != v.getClass()) {
          if (!Cell.IDENTITY.get(v.getClass())) return null;
          last = v.getClass();
        }
        // Also assigns the first identity hash in the same visit order as LinkedHashSet.
        if (!work.add(v)) return null;
      }
    }
    return work.count == 0 ? EMPTY : Arrays.copyOf(work.ordered, work.count);
  }

  public static Iterator<Object> query(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    return query(grid, p, w, h, rays, true);
  }

  public static Iterator<Object> pairs(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    return query(grid, p, w, h, pairs, false);
  }

  public static Iterator<Object> assess(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    return query(grid, p, w, h, defense, true);
  }

  public static Iterator<Object> avoid(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    return query(grid, p, w, h, avoidance, true);
  }

  public static Iterator<Object> target(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    return query(grid, p, w, h, fire, true);
  }

  private static Iterator<Object> query(CollisionGridAPI grid, Vector2f p, float w, float h, Stats stats,
      boolean cacheable) throws Throwable {
    if (Thread.currentThread() != CollisionQueries.owner() || !gridInstalled || grid.getClass() != Access.G)
      return grid.getCheckIterator(p, w, h);
    if (COUNT) stats.calls++;
    RayCells cache = cacheable ? (RayCells) Access.GET.invokeExact(grid) : null;
    if (cache == null) {
      cache = new RayCells(cacheable);
      cache.cells = (List<?>[][]) Access.CELLS.invoke(grid);
      if (cache.cells.length == 0 || cache.cells.length > 65536 || cache.cells[0].length > 65536) {
        if (COUNT) stats.fallback++;
        return grid.getCheckIterator(p, w, h);
      }
      cache.x = (int) Access.X.invoke(grid);
      cache.y = (int) Access.Y.invoke(grid);
      cache.step = (float) Access.STEP.invoke(grid);
      if (cacheable) Access.PUT.invokeExact(grid, cache);
    }
    var data = cache.select(p, w, h, stats);
    if (data == null) {
      if (COUNT) stats.fallback++;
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
    CollisionQueries.failed(error);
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
