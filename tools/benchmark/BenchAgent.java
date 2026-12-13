package bench;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Test JVM only. Observe the outer loop once per rendered frame, including fast forward. */
public final class BenchAgent implements ClassFileTransformer, Opcodes {
  private static final String LOOP = "com/fs/starfarer/BaseGameState";
  private static final String SETTINGS = "com/fs/starfarer/launcher/C";
  private static final String ROUTE = "data/kaysaar/aotd/tot/scripts/trade/route/AoTDEconomyRouteManager";
  private static final String MARKET = "Lcom/fs/starfarer/api/campaign/econ/MarketAPI;";
  static final boolean STAGES = Boolean.getBoolean("bench.stages");
  static final boolean COUNTS = Boolean.getBoolean("bench.counts");
  static volatile boolean routeInstrumented;
  private static final ThreadLocal<Long> pickStart = new ThreadLocal<>();
  static final java.util.concurrent.atomic.AtomicLong picks = new java.util.concurrent.atomic.AtomicLong();
  static final java.util.concurrent.atomic.AtomicLong pickNs = new java.util.concurrent.atomic.AtomicLong();

  public static void startPick() {
    pickStart.set(System.nanoTime());
  }

  public static void endPick() {
    pickNs.addAndGet(System.nanoTime() - pickStart.get());
    picks.incrementAndGet();
  }

  public static void premain(String args, Instrumentation instrumentation) {
    instrumentation.addTransformer(new BenchAgent());
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
    if (STAGES && name != null && name.startsWith("com/fs/starfarer/campaign/")) {
      byte[] observed = Stages.instrument(name, bytes);
      if (observed != null) return observed;
    }
    if (COUNTS && Counts.target(name)) return Counts.instrument(bytes);
    boolean loop = LOOP.equals(name);
    if (!loop && !ROUTE.equals(name) && !SETTINGS.equals(name)) return null;
    ClassReader reader = new ClassReader(bytes);
    ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
    int[] sites = new int[2];
    reader.accept(new ClassVisitor(ASM9, writer) {
      @Override
      public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] errors) {
        MethodVisitor visitor = super.visitMethod(access, method, desc, sig, errors);
        if (SETTINGS.equals(name) && method.equals("<init>")) {
          return new MethodVisitor(ASM9, visitor) {
            @Override
            public void visitMethodInsn(int op, String owner, String call, String descriptor, boolean iface) {
              super.visitMethodInsn(op, owner, call, descriptor, iface);
              if (owner.equals("java/util/prefs/Preferences") && call.equals("node")) {
                sites[0]++;
                super.visitMethodInsn(INVOKESTATIC, "bench/BenchPreferences", "overlay",
                    "(Ljava/util/prefs/Preferences;)Ljava/util/prefs/Preferences;", false);
              }
            }
          };
        }
        if (ROUTE.equals(name) && method.equals("pickDestMarket") && desc.equals("(" + MARKET + ")" + MARKET)) {
          sites[0]++;
          return new MethodVisitor(ASM9, visitor) {
            @Override
            public void visitCode() {
              super.visitCode();
              visitMethodInsn(INVOKESTATIC, "bench/BenchAgent", "startPick", "()V", false);
            }

            @Override
            public void visitInsn(int op) {
              if (op == ARETURN) visitMethodInsn(INVOKESTATIC, "bench/BenchAgent", "endPick", "()V", false);
              super.visitInsn(op);
            }
          };
        }
        if (!loop || !method.equals("traverse") || !desc.equals("()Ljava/lang/String;")) return visitor;
        return new MethodVisitor(ASM9, visitor) {
          @Override
          public void visitMethodInsn(int op, String owner, String call, String descriptor, boolean iface) {
            boolean state = op == INVOKEVIRTUAL && owner.equals(LOOP);
            boolean render = state && call.equals("render") && descriptor.equals("(F)V");
            if (render) {
              sites[0]++;
              visitVarInsn(ALOAD, 0);
              super.visitMethodInsn(INVOKESTATIC, "bench/Scenario", "frame", "(Ljava/lang/Object;)V", false);
              if (STAGES) super.visitMethodInsn(INVOKESTATIC, "bench/Stages", "beforeRender", "()V", false);
            }
            boolean advance = state && call.equals("advance") && descriptor.startsWith("(FL");
            if (advance) {
              sites[1]++;
              super.visitMethodInsn(INVOKESTATIC, "bench/Scenario", "beforeAdvance", "()V", false);
            }
            super.visitMethodInsn(op, owner, call, descriptor, iface);
            if (render && STAGES) super.visitMethodInsn(INVOKESTATIC, "bench/Stages", "afterRender", "()V", false);
            if (advance) super.visitMethodInsn(INVOKESTATIC, "bench/Scenario", "afterAdvance", "()V", false);
          }
        };
      }
    }, 0);
    if (sites[0] != 1 || sites[1] != (loop ? 1 : 0)) {
      System.err.println("Unexpected benchmark sites in " + name);
      System.exit(2);
    }
    if (ROUTE.equals(name)) routeInstrumented = true;
    return writer.toByteArray();
  }
}
