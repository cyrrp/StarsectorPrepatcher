import com.starsector.prepatcher.headless.core.CampaignRoster;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport.FDNode;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Set;

/** Optional attribution of first-step changes to the reloaded player and market registry. */
public final class CampaignChanges implements ClassFileTransformer {
  private static final String CREDITS = "com/fs/starfarer/api/util/MutableValue";
  private static final String ECONOMY = "com/fs/starfarer/campaign/econ/reach/ReachEconomy";
  private static final String MARKET = "Lcom/fs/starfarer/api/campaign/econ/MarketAPI;";
  private static final String CORE = "com/fs/starfarer/api/impl/campaign/CoreScript";
  private static final String REPORT = "com/fs/starfarer/api/campaign/econ/MonthlyReport";
  private static final String NODE = "L" + REPORT + "$FDNode;";
  private static final ClassDesc HERE = ClassDesc.of("CampaignChanges");
  private static final Set<String> WRITES = Set.of("set", "add", "subtract");
  private static volatile boolean creditsInstalled, marketsInstalled, reportInstalled;
  private static volatile Throwable failure;
  private static volatile MutableValue active;
  private static float previous;
  private static String lastFleet;

  // Only the generator's owner thread calls this, after the mod returns. A member can
  // have a generated variant ID that says nothing about the actual hull or its damage.
  static void generation(SectorAPI sector, int callback, Object generator) {
    var player = sector.getPlayerFleet();
    if (player == null) return;
    var data = (FleetData) player.getFleetData();
    var members = CampaignRoster.members(data).toList();
    var stock = SpecStore.o00000(HullVariantSpec.class, "lasher_Standard");
    var template = stock == null || stock.getHullSpec() == null ? "missing"
        : stock.getHullSpec().getHullId() + String.valueOf(stock.getPermaMods());
    var detail = "crew=" + CampaignRoster.crew(data) + " template=" + template + " same="
        + (!members.isEmpty() && CampaignRoster.references(members.getFirst(), stock)) + " ships="
        + members.stream().map(CampaignRoster::read).toList();
    if (!detail.equals(lastFleet)) {
      System.out.printf("[Roster] n=%d owner=%s %s%n", callback, generator.getClass().getName(), detail);
      lastFleet = detail;
    }
  }

  static void register(Instrumentation inst) {
    if (Boolean.getBoolean("traceCallers")) inst.addTransformer(new CampaignChanges(), true);
  }

  static void watch(SectorAPI sector) {
    if (!Boolean.getBoolean("traceCallers")) return;
    if (failure != null || !creditsInstalled || !marketsInstalled || !reportInstalled)
      throw new IllegalStateException("Mutation tracing did not install", failure);
    var credits = CampaignRoster.credits((FleetData) sector.getPlayerFleet().getFleetData());
    previous = credits.get();
    active = credits;
  }

  static void stop() {
    active = null;
  }

  private static String callers() {
    return StackWalker.getInstance().walk(s -> s.skip(3).limit(9)
        .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList()).toString();
  }

  public static void money(Object credits) {
    var current = active;
    if (current != credits || current == null) return;
    float value = current.get();
    if (value != previous) System.out.println("[Change] credits " + previous + " -> " + value + " " + callers());
    previous = value;
  }

  public static void added(MarketAPI market) {
    if (active != null) System.out.println("[Change] market " + market.getId() + " " + callers());
  }

  public static void report(FDNode root) {
    if (active != null) detail(root, "root", 0, 0);
  }

  private static int detail(FDNode node, String path, int depth, int lines) {
    if (depth == 0 || node.income != 0 || node.upkeep != 0 || node.totalIncome != 0 || node.totalUpkeep != 0) {
      System.out.println("[Monthly] path=" + path + " income=" + node.income + " upkeep=" + node.upkeep
          + " totalIncome=" + node.totalIncome + " totalUpkeep=" + node.totalUpkeep);
      if (++lines == 256) {
        System.out.println("[Monthly] limit=256");
        return lines;
      }
    }
    if (depth < 12) for (var entry : node.getChildren().entrySet()) {
      var key = String.valueOf(entry.getKey()).replaceAll("[\\p{Cntrl}]+", " ");
      lines = detail(entry.getValue(), path + "/" + key, depth + 1, lines);
      if (lines == 256) break;
    }
    return lines;
  }

  private static byte[] observeReport(ClassFile cf, ClassModel model) {
    int[] reads = {0};
    // After rollover and computeTotals, RC10 reads the root twice for totalIncome - totalUpkeep.
    // Observe the existing receiver of the first field read. No report lookup or recalculation.
    var changed = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("reportEconomyMonthEnd") && m.methodType().equalsString("()V"), (b, e) -> {
          b.with(e);
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.owner().asInternalName().equals(REPORT) && i.name().equalsString("getRoot")
              && i.type().equalsString("()" + NODE) && ++reads[0] == 1)
            b.dup().invokestatic(HERE, "report", MethodTypeDesc.ofDescriptor("(" + NODE + ")V"));
        }));
    if (reads[0] != 2) throw new IllegalStateException("Unexpected RC10 monthly report reads " + reads[0]);
    reportInstalled = true;
    return changed;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    boolean credits = CREDITS.equals(name);
    if (!credits && !ECONOMY.equals(name) && !CORE.equals(name)) return null;
    try {
      var cf =
          ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)));
      var model = cf.parse(input);
      if (CORE.equals(name)) return observeReport(cf, model);
      var methods = model.methods().stream()
          .filter(m -> credits ? WRITES.contains(m.methodName().stringValue()) && m.methodType().equalsString("(F)V")
              : m.methodName().equalsString("addMarket") && m.methodType().equalsString("(" + MARKET + ")V"))
          .toList();
      if (methods.size() != (credits ? 3 : 1)) throw new IllegalStateException("Unexpected change targets in " + name);
      int[] hooks = {0};
      var changed = cf.transformClass(model, ClassTransform.transformingMethodBodies(methods::contains, (b, e) -> {
        if (credits && e instanceof ReturnInstruction) {
          b.aload(0).invokestatic(HERE, "money", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V"));
          hooks[0]++;
        }
        b.with(e);
        // addMarket returns early for a duplicate. Only a new entry invalidates the cache.
        if (!credits && e instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD
            && f.owner().asInternalName().equals(ECONOMY) && f.name().equalsString("locationCacheNeedsUpdate")
            && f.type().equalsString("Z")) {
          b.aload(1).invokestatic(HERE, "added", MethodTypeDesc.ofDescriptor("(" + MARKET + ")V"));
          hooks[0]++;
        }
      }));
      if (hooks[0] != methods.size()) throw new IllegalStateException("Unexpected change hooks in " + name);
      if (credits) creditsInstalled = true;
      else marketsInstalled = true;
      return changed;
    } catch (RuntimeException | LinkageError error) {
      failure = error;
      return null;
    }
  }
}
