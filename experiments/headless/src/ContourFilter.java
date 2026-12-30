import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.security.*;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

import static java.lang.constant.ConstantDescs.CD_Object;

/** Isolated RC10 experiment. Requires single-writer geometry, stable throughout a query. */
public final class ContourFilter implements ClassFileTransformer {
  static final String TARGET = "com/fs/starfarer/combat/E/A";
  static final String MATH = "com/fs/util/oOOO";
  static final String BOUNDS = "com.fs.starfarer.combat.E.String";
  static final String DESC =
      "(Lcom/fs/starfarer/combat/E/String;Lcom/fs/starfarer/combat/E/String;)Lorg/lwjgl/util/vector/Vector2f;";
  static final boolean VERIFY = Boolean.getBoolean("contourVerify");
  static final boolean COMPARE = Boolean.getBoolean("contourCompare");
  public static final Object ORIGINAL = new Object();
  private static Thread owner;
  private static volatile byte[] installedBody;
  private static volatile boolean mathReady, installed;
  private static volatile Throwable failure;
  static long queries, filtered, hits, skipped, pairs;

  public static void register(Instrumentation inst) {
    if (VERIFY && COMPARE) throw new IllegalArgumentException("Verification and timing are separate runs");
    owner = Thread.currentThread();
    inst.addTransformer(new ContourFilter());
  }

  private static byte[] body(ClassModel model) {
    return model.methods().stream()
        .filter(m -> m.methodName().equalsString("o00000") && m.methodType().equalsString(DESC)).findFirst()
        .orElseThrow().findAttribute(Attributes.code()).orElseThrow().codeArray();
  }

  // Both edits use ClassFile's shared constant pool. The entire shape-query method
  // (the rejection branch and the retained exact calculation) must remain intact.
  static void requirePreserved(ClassModel current) {
    if (!installed || !java.util.Arrays.equals(installedBody, body(current)))
      throw new IllegalStateException("The collision query lost its contour filter");
  }

  public static void report() {
    System.out.printf("[Probe] contours installed=%s math=%s verify=%s queries=%d filtered=%d hits=%d%s%n", installed,
        mathReady, VERIFY, queries, filtered, hits, VERIFY ? " skipped=" + skipped + " pairs=" + pairs : "");
    if (!installed || !mathReady || failure != null)
      throw new AssertionError("RC10 contour filter unavailable", failure);
    if (COMPARE) Comparison.report();
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if ((!TARGET.equals(name) && !MATH.equals(name)) || loader != ContourFilter.class.getClassLoader()) return null;
    try {
      // Validate actual incoming bytes, including the arithmetic on which rejection depends.
      String expected = MATH.equals(name) ? "ed8eef27a4327c6f80acd9a2d2574ed3ffcff751454f036e29aec46890b57de3"
          : "aa7d4bd840ee4a1893d9ed9294ff825db99b2712e2a933db108d5f3e1382992e";
      String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (previous != null || !expected.equals(actual))
        throw new IllegalStateException("Unsupported " + name + " " + actual);
      if (MATH.equals(name)) {
        mathReady = true;
        return null;
      }
      ClassFile cf = ClassFile.of();
      var out = cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
          m -> m.methodName().equalsString("o00000") && m.methodType().equalsString(DESC), new CodeTransform() {
            @Override
            public void atStart(CodeBuilder b) {
              var original = b.newLabel();
              var self = ClassDesc.of("ContourFilter");
              b.aload(0).aload(1).invokestatic(self, "query", MethodTypeDesc.of(CD_Object, CD_Object, CD_Object)).dup()
                  .getstatic(self, "ORIGINAL", CD_Object).if_acmpeq(original)
                  .checkcast(ClassDesc.of("org.lwjgl.util.vector.Vector2f")).areturn().labelBinding(original).pop();
            }
            @Override
            public void accept(CodeBuilder b, CodeElement e) {
              b.with(e);
            }
          }));
      installedBody = body(cf.parse(out));
      installed = true;
      System.out.println("[Probe] RC10 contour filter installed, verify=" + VERIFY);
      return out;
    } catch (Exception e) {
      failure = e;
      e.printStackTrace();
      return null;
    }
  }

  public static Object query(Object a, Object b) throws Throwable {
    // The unmodified loop makes the first call if the math class has not been loaded yet.
    if (Thread.currentThread() != owner || !mathReady || failure != null) return ORIGINAL;
    if (COMPARE && Comparison.inReference) return ORIGINAL;
    queries++;
    if (a == null || b == null) return ORIGINAL;
    if (COMPARE) return Comparison.run(a, b);
    return Kernel.query(a, b);
  }

  /**
   * Optional paired measurement on the same live geometry. The reference re-enters the
   * instrumented method once, jumping directly to the unchanged engine body. Both paths
   * read the same segments and must return the same first contact, bit for bit.
   */
  private static final class Comparison {
    static final java.lang.management.ThreadMXBean CPU = java.lang.management.ManagementFactory.getThreadMXBean();
    static final MethodHandle REFERENCE;
    static boolean inReference;
    static long samples, warmup, referenceNs, filterNs;
    static {
      if (!CPU.isCurrentThreadCpuTimeSupported() || !CPU.isThreadCpuTimeEnabled())
        throw new IllegalStateException("Thread CPU time is unavailable");
      try {
        var type = Class.forName(TARGET.replace('/', '.'));
        REFERENCE = MethodHandles.publicLookup()
            .findStatic(type, "o00000", MethodType.methodType(Vector2f.class, Kernel.BOUND, Kernel.BOUND))
            .asType(MethodType.methodType(Vector2f.class, Object.class, Object.class));
      } catch (ReflectiveOperationException e) {
        throw new ExceptionInInitializerError(e);
      }
    }

    static Vector2f original(Object a, Object b) throws Throwable {
      inReference = true;
      try {
        return (Vector2f) REFERENCE.invokeExact(a, b);
      } finally {
        inReference = false;
      }
    }

    static Object run(Object a, Object b) throws Throwable {
      boolean normalFirst = (samples & 1) == 0;
      long t0 = CPU.getCurrentThreadCpuTime();
      Object first = normalFirst ? original(a, b) : Kernel.query(a, b);
      long t1 = CPU.getCurrentThreadCpuTime();
      if (first == ORIGINAL) return ORIGINAL;
      Object second = normalFirst ? Kernel.query(a, b) : original(a, b);
      long t2 = CPU.getCurrentThreadCpuTime();
      Object result = normalFirst ? second : first;
      Vector2f expected = (Vector2f) (normalFirst ? first : second);
      if (result == ORIGINAL) return expected;
      if (expected == null ? result != null
          : !(result instanceof Vector2f point)
              || Float.floatToRawIntBits(point.x) != Float.floatToRawIntBits(expected.x)
              || Float.floatToRawIntBits(point.y) != Float.floatToRawIntBits(expected.y)) {
        var error = new AssertionError("Different first contact on query " + queries);
        failure = error;
        throw error;
      }
      if (++samples <= 512) {
        warmup++;
      } else {
        referenceNs += normalFirst ? t1 - t0 : t2 - t1;
        filterNs += normalFirst ? t2 - t1 : t1 - t0;
      }
      return result;
    }

    static void report() {
      System.out.printf("[Probe] contours paired=%d warmup=%d referenceCpuNs=%d filterCpuNs=%d%n", samples, warmup,
          referenceNs, filterNs);
    }
  }

  // Load these bindings only after premain. The obfuscated package E collides with class E,
  // and Java source cannot spell the method named "super".
  static final class Kernel {
    static final Class<?> BOUND, EDGE;
    static final MethodHandle SEGMENTS, START, END, INTERSECT;
    static {
      try {
        BOUND = Class.forName(BOUNDS);
        EDGE = Class.forName(BOUNDS + "$o");
        Class<?> v = Vector2f.class;
        var lookup = MethodHandles.publicLookup();
        SEGMENTS =
            lookup.findGetter(BOUND, "segments", List.class).asType(MethodType.methodType(List.class, Object.class));
        START = lookup.findGetter(EDGE, "p1", v).asType(MethodType.methodType(v, Object.class));
        END = lookup.findGetter(EDGE, "p2", v).asType(MethodType.methodType(v, Object.class));
        INTERSECT =
            lookup.findStatic(Class.forName(MATH.replace('/', '.')), "super", MethodType.methodType(v, v, v, v, v));
      } catch (ReflectiveOperationException e) {
        throw new ExceptionInInitializerError(e);
      }
    }

    static final int WIDTH = 8, STRIDE = 6;
    // Only primitive scratch survives a call. No shared vertex, hull identity or connectivity assumptions.
    private static final float[] blocks = new float[STRIDE * 512];

    static boolean ordinary(Vector2f v) {
      return v != null && v.getClass() == Vector2f.class && Math.abs(v.x) <= 1e10f && Math.abs(v.y) <= 1e10f;
    }

    // Test the first row as the bounds are built. Even a very long right contour
    // then costs constant time if its first edge already produces a contact.
    static Object firstRow(ArrayList<?> right, Vector2f a, Vector2f b) throws Throwable {
      int n = right.size();
      for (int j = 0, k = 0; j < n; k += STRIDE) {
        int end = Math.min(j + WIDTH, n);
        float minX = Float.POSITIVE_INFINITY, minY = minX;
        float maxX = Float.NEGATIVE_INFINITY, maxY = maxX;
        float dx = 0, dy = 0;
        for (; j < end; j++) {
          Object edge = right.get(j);
          if (edge == null || edge.getClass() != EDGE) return ORIGINAL;
          Vector2f c = (Vector2f) START.invokeExact(edge), d = (Vector2f) END.invokeExact(edge);
          if (!ordinary(c) || !ordinary(d)) return ORIGINAL;
          Vector2f hit = (Vector2f) INTERSECT.invokeExact(a, b, c, d);
          if (VERIFY) pairs++;
          if (hit != null) return hit;
          minX = Math.min(minX, c.x);
          minY = Math.min(minY, c.y);
          maxX = Math.max(maxX, c.x);
          maxY = Math.max(maxY, c.y);
          dx = Math.max(dx, Math.abs(d.x - c.x));
          dy = Math.max(dy, Math.abs(d.y - c.y));
        }
        blocks[k] = minX;
        blocks[k + 1] = maxX;
        blocks[k + 2] = minY;
        blocks[k + 3] = maxY;
        blocks[k + 4] = dx;
        blocks[k + 5] = dy;
      }
      return null;
    }

    // RC10's second parameter is N/D. Bound N=x*(a.y-c.y)-y*(a.x-c.x)
    // by monotonic binary32 operations on both extrema of each start coordinate.
    // Bound |D|=|(d.y-c.y)*x-(d.x-c.x)*y| with the same float operations.
    // Inputs are bounded to avoid overflow. Strictly larger |N| rules out collinearity,
    // and for nonzero D the smallest possible ratio above 1 is 2^24/(2^24-1),
    // beyond the rounding midpoint. Equality always reaches the game.
    static boolean reject(Vector2f a, float x, float y, int k) {
      float u = y * (a.x - blocks[k]), v = y * (a.x - blocks[k + 1]);
      float l = x * (a.y - blocks[k + 2]), r = x * (a.y - blocks[k + 3]);
      float cap = blocks[k + 5] * Math.abs(x) + blocks[k + 4] * Math.abs(y);
      return Math.min(l, r) - Math.max(u, v) > cap || Math.max(l, r) - Math.min(u, v) < -cap;
    }

    static Object query(Object first, Object second) throws Throwable {
      if (first.getClass() != BOUND || second.getClass() != BOUND) return ORIGINAL;
      List<?> left = (List<?>) SEGMENTS.invokeExact(first), right = (List<?>) SEGMENTS.invokeExact(second);
      if (left == null || right == null || left.getClass() != ArrayList.class || right.getClass() != ArrayList.class)
        return ORIGINAL;
      var outer = (ArrayList<?>) left;
      var inner = (ArrayList<?>) right;
      int m = outer.size(), n = inner.size();
      if (m < 16 || n < 16 || n > WIDTH * (blocks.length / STRIDE)) return ORIGINAL;

      for (int i = 0; i < m; i++) {
        Object edge = outer.get(i);
        // Previous rows could only have produced null, without invoking user code.
        if (edge == null || edge.getClass() != EDGE) return ORIGINAL;
        Vector2f a = (Vector2f) START.invokeExact(edge), b = (Vector2f) END.invokeExact(edge);
        if (!ordinary(a) || !ordinary(b)) return ORIGINAL;
        if (i == 0) {
          Object early = firstRow(inner, a, b);
          if (early == ORIGINAL) return ORIGINAL;
          if (early == null) continue;
          filtered++;
          hits++;
          return early;
        }
        float x = b.x - a.x, y = b.y - a.y;
        for (int j = 0, k = 0; j < n; j += WIDTH, k += STRIDE) {
          int end = Math.min(j + WIDTH, n);
          boolean omit = reject(a, x, y, k);
          if (omit && !VERIFY) continue;
          if (VERIFY && omit) skipped += end - j;
          for (int t = j; t < end; t++) {
            Object other = inner.get(t);
            Vector2f c = (Vector2f) START.invokeExact(other), d = (Vector2f) END.invokeExact(other);
            Vector2f hit = (Vector2f) INTERSECT.invokeExact(a, b, c, d);
            if (VERIFY) pairs++;
            if (hit != null) {
              if (VERIFY && omit) {
                var error = new AssertionError("Rejected first contact at " + i + "," + t);
                failure = error;
                throw error;
              }
              filtered++;
              hits++;
              return hit;
            }
          }
        }
      }
      filtered++;
      return null;
    }
  }
}
