package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.econ.contract.iter.MultiFrameTask;
import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Run the installed fork's actual task loop with controlled task costs and no sector. */
public final class BudgetCheck extends ClassLoader {
  public static long now;
  private final List<String> batches = new ArrayList<>();
  private final List<MultiFrameTask> stages = new ArrayList<>();
  private final Object stepper;
  private final Method advance;

  private final class Work extends MultiFrameTask {
    private final String name;
    private final long cost;
    private int remaining;
    Work(String name, int count, long cost) {
      this.name = name;
      this.remaining = count;
      this.cost = cost;
    }
    @Override
    public String getLoggingIdentifier() { return name; }
    @Override
    public boolean isDone() { return remaining == 0; }
    @Override
    public void doNextBatch() {
      if (isDone()) throw new AssertionError("Extra batch");
      batches.add(name + remaining--);
      now += cost;
    }
  }

  BudgetCheck(boolean instrumented) throws Exception {
    String target = CampaignBudget.TARGET;
    byte[] source;
    try (var in = getResourceAsStream(target + ".class")) {
      source = in.readAllBytes();
    }
    var cf = ClassFile.of();
    // The fork supplies an overridable clock. Give both arms the same virtual nanoseconds.
    byte[] code = cf.transformClass(cf.parse(source), ClassTransform.transformingMethods(
        m -> m.methodName().equalsString("taskTimeNanos") && m.methodType().equalsString("()J"), (b, e) -> {
          if (e instanceof CodeModel) b.withCode(
              c -> c.getstatic(ClassDesc.of(BudgetCheck.class.getName()), "now", ConstantDescs.CD_long).lreturn());
          else b.with(e);
        }));
    if (instrumented) {
      code = new CampaignBudget().transform(this, target, null, null, code);
      if (code == null) throw new AssertionError("Missing budget transform");
      try {
        CampaignBudget.apply(code);
        throw new AssertionError("Repeated budget transform");
      } catch (IllegalStateException expected) {}
    }
    var type = defineClass(null, code, 0, code.length);
    stepper = type.getConstructors()[0].newInstance(new Object[]{null});
    var tasks = type.getSuperclass().getDeclaredField("tasks");
    tasks.setAccessible(true);
    tasks.set(stepper, stages);
    advance = type.getDeclaredMethod("advanceScheduledTasks", boolean.class);
    advance.setAccessible(true);
  }

  private void run(boolean force, int expected, int pending) throws Exception {
    int before = batches.size();
    boolean done = (boolean) advance.invoke(stepper, force);
    if (batches.size() != before + expected || stages.size() != pending || done != (pending == 0))
      throw new AssertionError("Unexpected task progress at " + CampaignState.frame + " " + batches);
  }

  private List<String> test(boolean activate, int quota, long cost) throws Exception {
    stages.add(new Work("market", 8, cost));
    stages.add(new Work("immigration", 5, cost));
    stages.add(new Work("settlement", 3, cost));
    // Before simulation ownership even the instrumented copy must keep the original limit.
    CampaignState.frame = 100;
    int original = (int) ((1_000_000 + cost - 1) / cost);
    run(false, original, 3);
    run(false, 0, 3);
    if (activate) CampaignBudget.activate(stepper);
    int limit = quota == 0 ? original : quota;
    CampaignState.frame++;
    run(false, limit, 3);
    run(false, 0, 3);
    CampaignState.frame++;
    // Completing a stage normally yields, even when there is budget for the next one.
    int remaining = 8 - original - limit;
    while (remaining > limit) {
      run(false, limit, 3);
      remaining -= limit;
      CampaignState.frame++;
    }
    run(false, remaining, 2);
    int extra = limit - remaining;
    run(false, extra, 2);
    // The fork decides when to force completion. It must drain all work on that same frame.
    run(true, 8 - extra, 0);
    if (activate) CampaignBudget.report();
    CampaignState.frame++;
    stages.add(new Work("after", 10, cost));
    run(false, original, 1);
    return List.copyOf(batches.subList(0, 16));
  }

  public static void main(String[] args) throws Exception {
    int quota = Integer.getInteger("marketTasks", 0);
    if (quota == 0 && !Boolean.getBoolean("traceMarketTasks")) {
      CampaignBudget.register(null);
      CampaignBudget.start(null);
      CampaignBudget.report();
      return;
    }
    for (long cost : new long[]{400_000, 500_000}) {
      var reference = new BudgetCheck(false).test(false, 0, cost);
      var actual = new BudgetCheck(true).test(true, quota, cost);
      if (!actual.equals(reference)) throw new AssertionError("Work order changed");
    }
    System.out.println("PASS AoTD stepper quota=" + quota + " real budget, repeated frame and forced deadline");
  }
}
