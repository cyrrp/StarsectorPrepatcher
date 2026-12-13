package bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.objectweb.asm.*;
import static org.objectweb.asm.Opcodes.*;

/** Optional timings of whole passes. Never read a clock for individual entities. */
public final class Stages {
  private static final String CAM = "com/fs/starfarer/campaign/";
  private static final String[] NAMES = {"hyper_other", "hyper_entities", "hyper_tokens",
      "hyper_even_if_paused", "relay", "tooltip", "render", "campaign_step"};
  public static void beforeRender() { mark(null, 6, 0); }
  public static void afterRender() { mark(null, 6, 2); }
  static void beforeStep() { mark(null, 7, 0); }
  static void afterStep() { mark(null, 7, 2); }
  private static final long[] starts = new long[NAMES.length], times = new long[NAMES.length];
  private static final long[] startBytes = new long[NAMES.length], bytes = new long[NAMES.length];
  private static final int[] calls = new int[NAMES.length];
  private static long[][] rows;
  private static Object hyper;
  private static Thread main;
  private static int phase;
  private static boolean invalid;
  private static volatile boolean boundariesVerified;

  static void begin(Object hyperspace, int capacity) {
    if (!boundariesVerified || invalid) throw new IllegalStateException("Invalid hyperspace pass boundaries");
    if (Scenario.THREADS.getCurrentThreadAllocatedBytes() < 0)
      throw new IllegalStateException("Thread allocation counters unavailable");
    rows = new long[3 * NAMES.length][capacity];
    hyper = hyperspace;
    main = Thread.currentThread();
  }

  public static void mark(Object owner, int stage, int action) {
    if (Thread.currentThread() != main || (stage < 4 && owner != hyper)) return;
    long now = System.nanoTime();
    long allocated = Scenario.THREADS.getCurrentThreadAllocatedBytes();
    if (action != 0) {
      int end = stage < 3 ? phase : stage;
      if ((action == 1 && stage != (phase + 1) % 3) || (action == 2 && stage == 0 && phase != 0))
        invalid = true;
      if (starts[end] == 0) invalid = true;
      times[end] += now - starts[end];
      bytes[end] += allocated - startBytes[end];
      starts[end] = 0;
    }
    if (action != 2) {
      if (starts[stage] != 0) invalid = true;
      starts[stage] = now;
      startBytes[stage] = allocated;
      if (stage < 3) phase = stage;
      if (stage != 0 || action == 0) calls[stage]++;
    }
  }

  static void next(int frame) {
    for (int i = 0; i < NAMES.length; i++) {
      if (starts[i] != 0) invalid = true;
      rows[3*i][frame] = times[i];
      rows[3*i+1][frame] = calls[i];
      rows[3*i+2][frame] = bytes[i];
    }
    Arrays.fill(times, 0);
    Arrays.fill(bytes, 0);
    Arrays.fill(calls, 0);
  }

  static void finish(Path out, int frames) throws Exception {
    main = null;
    hyper = null;
    if (invalid) throw new IllegalStateException("Unbalanced stage timers");
    try (var w = Files.newBufferedWriter(out.resolve("stages.csv"))) {
      w.write("frame");
      for (int i = 0; i < NAMES.length; i++) {
        if (Arrays.stream(rows[3*i+1], 0, frames).sum() == 0)
          throw new IllegalStateException("Missing stage " + NAMES[i]);
        w.write("," + NAMES[i] + "_ns," + NAMES[i] + "_calls," + NAMES[i] + "_bytes");
      }
      w.newLine();
      for (int f = 0; f < frames; f++) {
        w.write(Integer.toString(f));
        for (long[] values : rows) w.write("," + values[f]);
        w.newLine();
      }
    }
  }

  static byte[] instrument(String name, byte[] bytes) {
    if (!name.equals(CAM + "BaseLocation") && !name.equals(CAM + "comms/v2/IntelManager")
        && !name.equals(CAM + "F")) return null;
    var reader = new ClassReader(bytes);
    var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
    reader.accept(new ClassVisitor(ASM9, writer) {
      public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] errors) {
        var mv = super.visitMethod(access, method, desc, sig, errors);
        int stage;
        if (name.equals(CAM + "BaseLocation") && desc.startsWith("(FL") && desc.endsWith(";)V")
            && (method.equals("advance") || method.equals("advanceEvenIfPaused"))) {
          stage = method.equals("advance") ? 0 : 3;
        } else if (method.equals("findNearestCommRelayToReceive") && desc.endsWith("SectorEntityToken;")) {
          stage = 4;
        } else if (name.equals(CAM + "F") && method.equals("o00000") && desc.matches("\\(FL[^;]+;\\)V")) {
          stage = 5;
        } else return mv;
        return new MethodVisitor(ASM9, mv) {
          private int boundaries;
          private void emit(int id, int action) {
            if (action == 1) {
              boundaries++;
              if (id != boundaries % 3) invalid = true;
            }
            mv.visitVarInsn(ALOAD, 0);
            mv.visitInsn(ICONST_0 + id);
            mv.visitInsn(ICONST_0 + action);
            mv.visitMethodInsn(INVOKESTATIC, "bench/Stages", "mark", "(Ljava/lang/Object;II)V", false);
          }
          public void visitCode() {
            super.visitCode();
            emit(stage, 0);
          }
          public void visitLdcInsn(Object value) {
            if (stage == 0) {
              if ("Entity advance".equals(value)) emit(1, 1);
              if ("LocationTokens advance".equals(value)) emit(2, 1);
              if ("Adds and removes".equals(value)) emit(0, 1);
            }
            super.visitLdcInsn(value);
          }
          public void visitInsn(int op) {
            if (op == RETURN || op == ARETURN) emit(stage, 2);
            super.visitInsn(op);
          }
          public void visitEnd() {
            if (stage == 0) {
              if (boundaries != 3 || boundariesVerified) invalid = true;
              boundariesVerified = true;
            }
            super.visitEnd();
          }
        };
      }
    }, 0);
    return writer.toByteArray();
  }
}
