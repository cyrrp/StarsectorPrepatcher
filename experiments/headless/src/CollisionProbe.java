package com.starsector.prepatcher.headless.core;

import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.lwjgl.util.vector.Vector2f;

import static com.starsector.prepatcher.headless.core.ContourFilter.*;

/** Optional paired timing, reference checks and summaries for the CLI. */
public final class CollisionProbe {
  private static final boolean AI = Boolean.getBoolean("aiCells");

  private CollisionProbe() {}

  public static void install(Instrumentation inst, boolean contours, boolean rays) {
    boolean verify = Boolean.getBoolean("contourVerify");
    boolean compare = Boolean.getBoolean("contourCompare");
    if (verify && compare) throw new IllegalArgumentException("Verification and timing are separate runs");
    var tests = new CollisionQueries.Diagnostics(verify, Boolean.getBoolean("rayCellsVerify"),
        compare ? CollisionProbe.class.describeConstable().orElseThrow() : null);
    CollisionQueries.install(inst, contours, rays, AI, tests);
  }

  public static void rays() {
    report(RayCells.rays);
    report(RayCells.pairs);
    if (AI) {
      report(RayCells.defense);
      report(RayCells.fire);
      report(RayCells.avoidance);
    }
    CollisionQueries.check();
    if (!RayCells.gridInstalled || !RayCells.raysInstalled) throw new AssertionError("Ray cell query unavailable");
    if (RayCells.VERIFY && RayCells.rays.hits == 0)
      throw new AssertionError("Ray cell verification requires a repeated query and complete accounting");
    if (AI && RayCells.VERIFY
        && (RayCells.defense.checked == 0 || RayCells.fire.checked == 0 || RayCells.avoidance.checked == 0))
      throw new AssertionError("Defense, fire and avoidance queries must all be verified");
  }

  private static void report(RayCells.Stats s) {
    System.out.printf("[%s] calls=%d hits=%d misses=%d fallback=%d verified=%d entries=%d%n", s.name, s.calls, s.hits,
        s.misses, s.fallback, s.checked, s.entries);
    if (RayCells.VERIFY && (s.checked != s.hits + s.misses || s.calls != s.checked + s.fallback))
      throw new AssertionError("Incomplete grid verification for " + s.name);
  }

  public static void contours() {
    CollisionQueries.check();
    System.out.printf("[Probe] contours installed=%s math=%s verify=%s queries=%d filtered=%d hits=%d%s%n", installed(),
        mathReady, VERIFY, queries, filtered, hits, VERIFY ? " skipped=" + skipped + " pairs=" + pairs : "");
    if (!installed() || !mathReady) throw new AssertionError("RC10 contour filter unavailable");
    if (COMPARE) Comparison.report();
  }

  public static Object query(Object a, Object b) throws Throwable {
    if (!ready() || Comparison.inReference) return ORIGINAL;
    queries++;
    if (a == null || b == null) return ORIGINAL;
    return Comparison.run(a, b);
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
        CollisionQueries.failed(error);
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
}
