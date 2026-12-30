package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.campaign.CampaignEngine;
import com.starsector.prepatcher.headless.core.CampaignSession;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;

/** Disposable campaign experiment for the AoTD Scheduler Fork reach stepper. */
public final class CampaignBudget implements ClassFileTransformer {
  static final String TARGET = "data/kaysaar/aotd/tot/scripts/economy/AoTDEconomyReachStepper";
  private static final String TASK = "com/fs/starfarer/campaign/econ/contract/iter/MultiFrameTask";
  private static final ClassDesc HERE = CampaignBudget.class.describeConstable().orElseThrow();
  private static final int LIMIT = Integer.parseInt(System.getProperty("marketTasks", "0"));
  private static final boolean TRACE = Boolean.getBoolean("traceMarketTasks");
  private static volatile ClassLoader installed;
  private static volatile Throwable failure;
  private static Run active;

  public static void register(Instrumentation instrumentation) {
    if (LIMIT < 0) throw new IllegalArgumentException("Expected a non-negative market task quota");
    if (LIMIT > 0 || TRACE) instrumentation.addTransformer(new CampaignBudget());
  }

  public static void start(CampaignSession session) {
    if (LIMIT == 0 && !TRACE) return;
    if (!session.fresh()) throw new IllegalStateException("Expected a newly claimed sector");
    activate(CampaignEngine.getInstance().getEconomy().getStepper());
  }

  static void activate(Object stepper) {
    if (failure != null || installed == null || stepper.getClass().getClassLoader() != installed
        || !stepper.getClass().getName().equals(TARGET.replace('/', '.')) || active != null)
      throw new IllegalStateException("Expected the instrumented AoTD scheduler fork", failure);
    active = new Run(stepper);
  }

  static final class Run {
    final Thread owner = Thread.currentThread();
    final Object stepper;
    long frame, calls, batches, forcedCalls, forcedBatches, completed, frames, idleFrames;
    int used, before, peak, stages;
    boolean force, inside;
    Run(Object stepper) {
      this.stepper = stepper;
    }
  }

  // Outside the claimed campaign the original comparisons and time source stay in force.
  public static void enter(Object stepper, boolean force, long frame) {
    var r = active;
    if (r == null) return;
    if (r.inside || stepper != r.stepper || Thread.currentThread() != r.owner)
      throw new IllegalStateException("Unexpected AoTD task execution");
    if (r.frames == 0 || r.frame != frame) {
      if (r.frames > 0 && r.used == 0) r.idleFrames++;
      r.frame = frame;
      r.frames++;
      r.used = 0;
    }
    r.inside = true;
    r.force = force;
    r.before = r.used;
    r.calls++;
    if (force) r.forcedCalls++;
  }

  // Both original LCMPs branch on >= 0 for an exhausted budget. The fork bypasses both
  // comparisons at a deadline and retains its own stage transitions and completion hooks.
  public static int compare(int original) {
    var r = active;
    return r == null || LIMIT == 0 || r.force ? original : Integer.compare(r.used, LIMIT);
  }

  public static void batch() {
    var r = active;
    if (r == null) return;
    r.used++;
    r.batches++;
    if (r.force) r.forcedBatches++;
    else r.peak = Math.max(r.peak, r.used);
  }

  public static void exit(boolean completed, List<?> stages, long spentNanos) {
    var r = active;
    if (r == null) return;
    r.inside = false;
    r.stages = stages == null ? 0 : stages.size();
    if (completed) r.completed++;
    if (TRACE) System.out.printf(
        "[MarketTasks] frame=%d batches=%d frameTotal=%d force=%s done=%s stages=%d next=%s spentNs=%d%n", r.frame,
        r.used - r.before, r.used, r.force, completed, r.stages,
        r.stages == 0 ? "-" : stages.getFirst().getClass().getSimpleName(), spentNanos);
  }

  public static void report() {
    var r = active;
    if (r == null) return;
    if (r.inside || failure != null || (LIMIT > 0 && r.peak > LIMIT))
      throw new IllegalStateException("Inconsistent AoTD task run", failure);
    if (r.frames > 0 && r.used == 0) r.idleFrames++;
    System.out.printf(
        "[Campaign] marketTasks quota=%d calls=%d frames=%d idleFrames=%d batches=%d peakRegular=%d forcedCalls=%d forcedBatches=%d completed=%d pendingStages=%d%n",
        LIMIT, r.calls, r.frames, r.idleFrames, r.batches, r.peak, r.forcedCalls, r.forcedBatches, r.completed,
        r.stages);
    active = null;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name) || previous != null) return null;
    try {
      byte[] result = apply(input);
      installed = loader;
      return result;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      return null;
    }
  }

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(TARGET)) throw new IllegalArgumentException("Wrong stepper");
    var owner = model.thisClass().asSymbol();
    var sites = new ArrayList<Integer>();
    byte[] result = cf.transformClass(model,
        ClassTransform.transformingMethodBodies(
            m -> m.methodName().equalsString("advanceScheduledTasks") && m.methodType().equalsString("(Z)Z"),
            new CodeTransform() {
              int offset;

              @Override
              public void atStart(CodeBuilder b) {
                b.aload(0).iload(1)
                    .getstatic(ClassDesc.of("com.fs.starfarer.campaign.CampaignState"), "frame",
                        ClassDesc.ofDescriptor("J"))
                    .invokestatic(HERE, "enter", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;ZJ)V"));
              }

              @Override
              public void accept(CodeBuilder b, CodeElement e) {
                if (!(e instanceof Instruction i)) {
                  b.with(e);
                  return;
                }
                int pc = offset;
                offset += i.sizeInBytes();
                if (i instanceof InvokeInstruction call && call.owner().asSymbol().equals(HERE))
                  throw new IllegalStateException("AoTD stepper already instrumented");
                if (i.opcode() == Opcode.LCMP) {
                  sites.add(pc);
                  b.with(i);
                  if (pc == 34 || pc == 160) b.invokestatic(HERE, "compare", MethodTypeDesc.ofDescriptor("(I)I"));
                } else if (i instanceof InvokeInstruction call && call.owner().asInternalName().equals(TASK)
                    && call.name().equalsString("doNextBatch") && call.type().equalsString("()V")) {
                      sites.add(pc);
                      b.with(i).invokestatic(HERE, "batch", MethodTypeDesc.ofDescriptor("()V"));
                    } else
                  if (i.opcode() == Opcode.IRETURN) {
                    sites.add(pc);
                    b.dup().aload(0).getfield(owner, "tasks", ClassDesc.of("java.util.List")).aload(0)
                        .getfield(owner, "spentNanos", ClassDesc.ofDescriptor("J"))
                        .invokestatic(HERE, "exit", MethodTypeDesc.ofDescriptor("(ZLjava/util/List;J)V")).with(i);
                  } else b.with(i);
              }
            }));
    if (!sites.equals(List.of(7, 34, 39, 93, 160, 166, 225, 306)))
      throw new IllegalStateException("Unexpected AoTD stepper budget sites " + sites);
    return result;
  }
}
