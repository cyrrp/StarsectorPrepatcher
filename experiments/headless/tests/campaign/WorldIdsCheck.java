import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import static java.lang.constant.ConstantDescs.*;

/** Execute RC10's counter method without constructing the rest of the sector. */
public final class WorldIdsCheck extends ClassLoader {
  public interface Source {
    String genUID();
  }
  private static final String ENGINE = "com/fs/starfarer/campaign/CampaignEngine";

  private Source source() throws Exception {
    byte[] raw;
    try (var in = getResourceAsStream(ENGINE + ".class")) {
      raw = in.readAllBytes();
    }
    var routed = CampaignRandomCalls.apply(this, ENGINE, raw);
    var traced = CampaignRandomCalls.audit(this, ENGINE, routed == null ? raw : routed);
    if (CampaignRandomCalls.audit(this, ENGINE, traced) != null) throw new AssertionError("duplicate observer");
    var cf = ClassFile.of();
    var model = cf.parse(traced);
    var uid = model.methods().stream().filter(m -> m.methodName().equalsString("genUID")).findFirst().orElseThrow();
    byte[] out =
        cf.build(model.thisClass().asSymbol(),
            b -> b.withFlags(ClassFile.ACC_PUBLIC).withInterfaceSymbols(ClassDesc.of(Source.class.getName()))
                .withField("nextId", CD_long, ClassFile.ACC_PRIVATE)
                .withMethodBody("<init>", MethodTypeDesc.of(CD_void), ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).invokespecial(CD_Object, "<init>", MethodTypeDesc.of(CD_void)).return_())
                .with(uid));
    if (!cf.verify(out).isEmpty()) throw new AssertionError(cf.verify(out));
    return (Source) defineClass(null, out, 0, out.length).getConstructor().newInstance();
  }

  private static void run(Source source, int first, int count) {
    for (int i = first; i < first + count; i++)
      if (!Long.toHexString(i).equals(source.genUID())) throw new AssertionError(i);
  }

  private static void deep(Source source, int first, int depth) {
    if (depth != 0) deep(source, first, depth - 1);
    else if ((first & 1) == 0) run(source, first, 1);
    else run(source, first, 1);
  }

  private static void require(String log, String entry) {
    if (!log.contains(entry)) throw new AssertionError(entry + " missing in " + log);
  }

  public static void main(String[] args) throws Exception {
    var source = new WorldIdsCheck().source();
    var output = System.out;
    var data = new ByteArrayOutputStream();
    CampaignRandom.start(42L);
    try {
      System.setOut(new PrintStream(data));
      CampaignWorldIds.setup("prepare");
      run(source, 0, 3);
      run(source, 3, 1);
      CampaignRandom.enterSimulation();
      for (int i = 1; i <= 4; i++) {
        CampaignWorldIds.step(i);
        run(source, i + 3, 1);
        CampaignWorldIds.stop();
      }
      CampaignRandom.enterCheckpointReload();
      CampaignWorldIds.setup("reload");
      run(source, 8, 1);
      CampaignWorldIds.setup("zero");
      run(source, 9, 3);
      CampaignWorldIds.setup("prepare");
      CampaignRandom.enterSimulation();
      CampaignWorldIds.step(5);
      run(source, 12, 4);
      CampaignWorldIds.stop();
      if (CampaignRandom.draws() != 0) throw new AssertionError("sector stream changed");
      String log = data.toString();
      if (Boolean.getBoolean("traceCallers") && Boolean.getBoolean("worldStreams")) {
        require(log, "stack=[WorldIdsCheck.run@");
        require(log, "[IdSeries] phase=prepare tick=0 first=0 n=3 site=1");
        require(log, "[IdSeries] phase=prepare tick=0 first=3 n=1 site=2");
        require(log, "[IdTotal] phase=step tick=3 n=1");
        require(log, "[IdTotal] phase=reload tick=0 n=1");
        require(log, "[IdSeries] phase=zero tick=0 first=9 n=3");
        require(log, "[IdSeries] phase=step tick=5 first=c n=4");
        if (log.contains("tick=4 ")) throw new AssertionError(log);
      } else if (!log.isEmpty()) throw new AssertionError(log);
      if (args.length == 1 && args[0].equals("bench")) {
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        var clock = java.lang.management.ManagementFactory.getThreadMXBean();
        for (int n = 0; n < 12; n++) {
          if ((n & 1) != 0) CampaignWorldIds.setup("probe");
          long start = clock.getCurrentThreadCpuTime();
          int first = 16 + n * 10000;
          if (n < 6) run(source, first, 10000);
          else for (int i = 0; i < 10000; i++) deep(source, first + i, 12);
          CampaignWorldIds.stop();
          long perCall = (clock.getCurrentThreadCpuTime() - start) / 10000;
          output.println("probe " + n + " deep=" + (n >= 6) + " trace=" + ((n & 1) != 0) + " CPU ns/call=" + perCall);
        }
      }
    } finally {
      System.setOut(output);
      CampaignWorldIds.stop();
      CampaignRandom.finish(null);
    }
    System.out.println("PASS: real sector IDs, adjacent groups, three steps and checkpoint loader zero");
  }
}
