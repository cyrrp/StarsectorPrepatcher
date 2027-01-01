import com.starsector.prepatcher.headless.SimulationRandomStream;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.Random;

/** Exercise the RC10 local source selection and draw without creating a campaign. */
public final class PromotionCheck extends ClassLoader {
  private static final String TYPE = "com/fs/starfarer/api/impl/campaign/FleetEncounterContext";
  private static final String METHOD = "addPotentialOfficer";
  private static final ClassFile CF = ClassFile.of();
  private static final ClassDesc HERE = ClassDesc.of("PromotionCheck");
  public static Random misc;
  public Random salvageRandom;

  private java.lang.reflect.Method extract(byte[] bytes) throws Exception {
    var body = CF.parse(bytes).methods().stream().filter(m -> m.methodName().equalsString(METHOD)).findFirst()
        .orElseThrow().code().orElseThrow();
    // Keep the actual stores, branches, stream binding and nextFloat. Substitute only
    // the two field owners and the tutorial status, then return the draw to the test.
    byte[] part = CF.build(ClassDesc.of("PromotionDraw"), c -> c.withFlags(ClassFile.ACC_PUBLIC).withMethodBody("draw",
        MethodTypeDesc.ofDescriptor("(LPromotionCheck;)F"), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, b -> {
          boolean started = false;
          for (var e : body) {
            if (e instanceof FieldInstruction f && f.name().equalsString("random")) {
              started = true;
              b.getstatic(HERE, "misc", f.typeSymbol());
            } else if (started) {
              if (e instanceof FieldInstruction f && f.name().equalsString("salvageRandom"))
                b.getfield(HERE, "salvageRandom", f.typeSymbol());
              else if (e instanceof InvokeInstruction i && i.name().equalsString("isTutorialInProgress")) b.iconst_0();
              else if (e instanceof InvokeInstruction i && i.name().equalsString("nextFloat")) {
                b.with(e).freturn();
                return;
              } else if (e instanceof Instruction || e instanceof LabelTarget) b.with(e);
            }
          }
          throw new AssertionError("Missing promotion draw");
        }));
    return defineClass("PromotionDraw", part, 0, part.length).getMethod("draw", PromotionCheck.class);
  }

  private void run() throws Exception {
    byte[] raw;
    try (var in = getResourceAsStream(TYPE + ".class")) {
      raw = in.readAllBytes();
    }
    var original = new PromotionCheck().extract(raw);
    var routed = CampaignRandomCalls.apply(this, TYPE, raw);
    if (CampaignRandomCalls.apply(this, TYPE, routed) != null) throw new AssertionError("Repeated encounter routes");
    var runtime = ClassDesc.of("com.starsector.prepatcher.headless.core.CampaignRandom");
    var core = new com.starsector.prepatcher.headless.core.CampaignRandomCalls(runtime);
    var hosted = core.transform(this, TYPE, null, null, raw);
    core.check();
    if (hosted == null || core.transform(this, TYPE, null, null, hosted) != null)
      throw new AssertionError("Missing or repeated standalone campaign routes");
    core.check();
    var code = CF.parse(hosted).methods().stream().filter(m -> m.methodName().equalsString(METHOD)).findFirst()
        .orElseThrow().code().orElseThrow();
    if (code.elementStream().filter(e -> e instanceof InvokeInstruction i && i.name().equalsString("direct")
        && i.owner().asSymbol().equals(runtime)).count() != 1) throw new AssertionError("Wrong promotion runtime");
    var draw = extract(routed);
    misc = new Random(11);
    var control = new Random(11);
    if ((float) original.invoke(null, this) != control.nextFloat()
        || (float) draw.invoke(null, this) != control.nextFloat())
      throw new AssertionError("Inactive source");
    CampaignRandom.start(431);
    CampaignRandom.enterSimulation();
    try {
      var stream = SimulationRandomStream.named(SimulationRandomStream.mix(~431L), TYPE + "." + METHOD + "()V/direct");
      var explicit = new Random(14);
      var expected = new Random(14);
      for (int i = 0; i < 80; i++) {
        salvageRandom = i % 2 == 0 ? null : explicit;
        float wanted = (salvageRandom == null ? stream : expected).nextFloat();
        if ((float) draw.invoke(null, this) != wanted) throw new AssertionError("Changed draw " + i);
      }
      if (misc.nextLong() != control.nextLong() || explicit.nextLong() != expected.nextLong())
        throw new AssertionError("Source consumption");
    } finally {
      CampaignRandom.finish(null);
    }
    reject(raw, Opcode.IFNULL, Opcode.IFNONNULL, "Unknown salvage RNG source");
    reject(raw, Opcode.IFEQ, Opcode.IFNE, "Unknown officer promotion RNG");
  }

  private void reject(byte[] raw, Opcode branch, Opcode inverted, String reason) {
    var runtime = ClassDesc.of("com.starsector.prepatcher.headless.core.CampaignRandom");
    var core = new com.starsector.prepatcher.headless.core.CampaignRandomCalls(runtime);
    byte[] altered = CF.transformClass(CF.parse(raw),
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString(METHOD), (b, e) -> {
          if (e instanceof BranchInstruction i && i.opcode() == branch) b.branch(inverted, i.target());
          else b.with(e);
        }));
    if (core.transform(this, TYPE, null, null, altered) != null) throw new AssertionError("Partial transformation");
    try {
      core.check();
      throw new AssertionError("Standalone transformer failure was lost");
    } catch (IllegalStateException expectedFailure) {
      if (!TYPE.equals(expectedFailure.getCause().getMessage())) throw expectedFailure;
    }
    try {
      CampaignRandomCalls.apply(this, TYPE, altered);
      throw new AssertionError("Changed override test was accepted");
    } catch (IllegalStateException expectedFailure) {
      if (!reason.equals(expectedFailure.getMessage())) throw expectedFailure;
    }
  }

  public static void main(String[] args) throws Exception {
    new PromotionCheck().run();
    System.out.println("PASS officer promotion fallback, explicit salvageRandom, inactive owner and changed branch");
  }
}
