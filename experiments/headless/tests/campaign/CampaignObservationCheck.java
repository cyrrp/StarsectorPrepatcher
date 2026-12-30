import com.starsector.prepatcher.headless.core.CampaignRoster;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.campaign.econ.reach.ReachEconomy;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.FleetMember;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.lang.reflect.Proxy;
import java.security.ProtectionDomain;
import java.util.List;

/** RC10 pending fleet changes and duplicate market registration, with and without tracing. */
public final class CampaignObservationCheck {
  public static class Agent implements ClassFileTransformer {
    public static void premain(String args, Instrumentation inst) {
      CampaignBootCheck.premain(args, inst);
      inst.addTransformer(new Agent());
      CampaignChanges.register(inst);
      inst.addTransformer(new Settlement(), true);
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] bytes) {
      // Avoid constructing the global default commander or loading ship assets in this fixture.
      // Keep the entire fleet sync path, member filtering, credit operations and market registry.
      var cf = ClassFile.of();
      if ("com/fs/starfarer/campaign/fleet/FleetData".equals(name)) return cf.transformClass(cf.parse(bytes),
          ClassTransform.dropping(e -> e instanceof MethodModel m && m.methodName().equalsString("<clinit>")));
      if (!"com/fs/starfarer/campaign/fleet/FleetMember".equals(name)) return null;
      var model = cf.parse(bytes);
      return cf.transformClass(model,
          ClassTransform.transformingMethods(
              m -> m.methodName().equalsString("<init>")
                  && m.methodType().equalsString("(ILjava/lang/String;Lcom/fs/starfarer/api/fleet/FleetMemberType;)V"),
              MethodTransform.endHandler(b -> b.withCode(c -> c.aload(0)
                  .invokespecial(java.lang.constant.ConstantDescs.CD_Object, "<init>",
                      java.lang.constant.ConstantDescs.MTD_void)
                  .aload(0).aload(3).putfield(model.thisClass().asSymbol(), "type",
                      ClassDesc.of("com.fs.starfarer.api.fleet.FleetMemberType"))
                  .return_()))));
    }
  }

  // Run RC10's balance calculation on the actual class after the last campaign transformer.
  // The test entry point omits sector rollover and UI, retaining both root reads and the hook.
  private static final class Settlement implements ClassFileTransformer {
    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] bytes) {
      if (!"com/fs/starfarer/api/impl/campaign/CoreScript".equals(name)) return null;
      var cf = ClassFile.of();
      var model = cf.parse(bytes);
      var body = model.methods().stream()
          .filter(m -> m.methodName().equalsString("reportEconomyMonthEnd") && m.methodType().equalsString("()V"))
          .findFirst().orElseThrow().code().orElseThrow();
      var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
      var reads = java.util.stream.IntStream.range(0, ops.size())
          .filter(i -> ops.get(i) instanceof InvokeInstruction call && call.name().equalsString("getRoot")).toArray();
      if (reads.length != 2) throw new AssertionError("Unexpected root reads");
      int first = reads[0], second = reads[1];
      boolean trace = Boolean.getBoolean("traceCallers");
      if (!(ops.get(first - 2) instanceof InvokeInstruction totals && totals.name().equalsString("computeTotals"))
          || second - first != (trace ? 5 : 3)
          || trace
              && (ops.get(first + 1).opcode() != Opcode.DUP || !(ops.get(first + 2) instanceof InvokeInstruction hook
                  && hook.owner().asInternalName().equals("CampaignChanges") && hook.name().equalsString("report")))
          || !(ops.get(second - 2) instanceof FieldInstruction income && income.name().equalsString("totalIncome"))
          || !(ops.get(second + 1) instanceof FieldInstruction upkeep && upkeep.name().equalsString("totalUpkeep"))
          || ops.get(second + 2).opcode() != Opcode.FSUB || ops.get(second + 3).opcode() != Opcode.F2I)
        throw new AssertionError("Unexpected settlement path");
      var sig = MethodTypeDesc.ofDescriptor("(Lcom/fs/starfarer/api/campaign/econ/MonthlyReport;)I");
      return cf.transformClass(model, ClassTransform.endHandler(
          b -> b.withMethodBody("testSettlement", sig, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
            code.aload(0).astore(1);
            ops.subList(first - 1, second + 4).forEach(code::with);
            code.ireturn();
          })));
    }
  }

  private static final class Report extends MonthlyReport {
    int reads;
    @Override
    public FDNode getRoot() {
      reads++;
      return super.getRoot();
    }
  }

  private static <T> T fixture(Class<T> type, String getter, Object value) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, m, args) -> {
      if (m.getName().equals(getter)) return value;
      if (m.getName().equals("equals")) return proxy == args[0];
      throw new AssertionError(m);
    }));
  }

  public static void main(String[] args) throws Exception {
    CampaignReadGate.check();
    var settle = Class.forName("com.fs.starfarer.api.impl.campaign.CoreScript", false,
        CampaignObservationCheck.class.getClassLoader()).getMethod("testSettlement", MonthlyReport.class);
    var economy = new ReachEconomy();
    var data = new FleetData(null, null);
    data.setOnlySyncMemberLists(true);
    var player = fixture(CampaignFleetAPI.class, "getFleetData", data);
    var sector = fixture(SectorAPI.class, "getPlayerFleet", player);
    var first = new FleetMember(1, "first", FleetMemberType.SHIP);
    var last = new FleetMember(2, "last", FleetMemberType.SHIP);
    var empty = new FleetMember(0, "blank", FleetMemberType.NULL);
    data.getMembersNoSync().addAll(List.of(empty, first, empty, last));
    if (!CampaignRoster.members(data).toList().equals(List.of(first, last)) || CampaignRoster.memberCount(player) != 2
        || !data.isNeedsSync())
      throw new AssertionError("incorrect slots or premature sync");
    var candidates = List.of(empty, first, last);
    var captain = FleetMember.class.getDeclaredField("captain");
    captain.setAccessible(true);
    if (CampaignRoster.flagship(candidates) != first) throw new AssertionError("unassigned flagship");
    last.setFlagship(true);
    if (CampaignRoster.flagship(candidates) != last || CampaignRoster.flagship(List.of(empty)) != null
        || captain.get(first) != null || !data.isNeedsSync())
      throw new AssertionError("flagship scan changed the fleet");
    last.setFlagship(false);
    // Sorting a second list requires live hull assets when there are two or more ships.
    data.getMembersNoSync().removeLast();
    data.syncMemberLists();
    data.setForceNoSync(true);
    if (!data.getMembersListCopy().equals(CampaignRoster.members(data).toList()))
      throw new AssertionError("slot order differs from engine");
    data.setForceNoSync(false);
    data.getMembersNoSync().clear();
    data.setSyncNeeded();
    var credits = CampaignRoster.credits(data);
    var market = fixture(MarketAPI.class, "getId", "sample");
    var original = System.out;
    var log = new ByteArrayOutputStream();
    try (var stream = new PrintStream(log)) {
      System.setOut(stream);
      CampaignChanges.watch(sector);
      var report = new Report();
      var sale = report.getNode("markets", "Diamond", "exports", "ore");
      sale.income = 130;
      report.getNode("cost").upkeep = 10;
      report.computeTotals();
      sale.income = 140; // Make a second computeTotals observable.
      var children = MonthlyReport.FDNode.class.getDeclaredField("children");
      children.setAccessible(true);
      if (children.get(sale) != null || sale.getChildren() == sale.getChildren())
        throw new AssertionError("expected an unallocated leaf");
      report.reads = 0;
      if ((int) settle.invoke(null, report) != 120 || report.reads != 2 || children.get(sale) != null)
        throw new AssertionError("observing the settlement changed its reads, balance or leaf");
      if (report.getRoot().totalIncome != 130 || sale.income != 140 || report.getRoot().totalUpkeep != 10)
        throw new AssertionError("monthly totals changed");
      credits.set(110);
      credits.add(20);
      credits.subtract(10);
      economy.addMarket(market);
      economy.addMarket(market);
      if (economy.getMarkets().size() != 1) throw new AssertionError("duplicate market");
      economy.removeMarket(market);
      economy.addMarket(market);
    } finally {
      CampaignChanges.stop();
      System.setOut(original);
    }
    if (credits.get() != 120 || economy.getMarkets().size() != 1 || !data.isNeedsSync())
      throw new AssertionError("mutation tracing changed state");
    if (data.getCargo().getCredits() != credits || data.isNeedsSync())
      throw new AssertionError("baseline getCargo did not sync");
    data.setSyncNeeded();
    if (!data.getMembersListCopy().isEmpty() || data.isNeedsSync())
      throw new AssertionError("baseline getMembersListCopy did not sync");
    int traced = Boolean.getBoolean("traceCallers") ? 1 : 0;
    if (log.toString().lines().filter(s -> s.startsWith("[Monthly] ")).count() != 6 * traced
        || traced == 1 && !log.toString().contains("path=root/markets/Diamond/exports/ore income=140.0"))
      throw new AssertionError(log);
    if (log.toString().lines().filter(s -> s.startsWith("[Change] market sample ")).count() != 2 * traced
        || log.toString().lines().filter(s -> s.startsWith("[Change] credits ")).count() != 3 * traced)
      throw new AssertionError(log);
    System.out.println("PASS pending fleet sync, slot order and market attribution trace=" + traced);
  }
}
