import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

/** Observe published AoTD rows before a batch refresh and after internal shipments.
 * No lookup through Global, market access, extra refresh or reference retained between rows. */
public final class CampaignTradeInputs {
  static final String MANAGER = CampaignTrade.TRADE + "manager/AoTDTradeManager";
  private static final String MODEL = CampaignTrade.TRADE + "models/";
  private static final ClassDesc HERE = ClassDesc.of("CampaignTradeInputs");
  private static final MethodTypeDesc OBSERVE = MethodTypeDesc.ofDescriptor("(Ljava/util/Map;Ljava/lang/String;)V");

  static byte[] apply(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(MANAGER) || model.fields().stream()
        .noneMatch(f -> f.fieldName().equalsString("factionsTradeData")
            && f.fieldType().equalsString("Ljava/util/LinkedHashMap;")
            && !f.flags().has(java.lang.reflect.AccessFlag.STATIC)))
      throw new IllegalStateException("Changed AoTD faction map");
    var plan = new MethodTransform() {
      int before, after, present;
      @Override
      public void accept(MethodBuilder b, MethodElement e) {
        if (!(e instanceof CodeModel body)) {
          b.with(e);
          return;
        }
        var m = body.parent().orElseThrow();
        boolean batch = m.methodName().equalsString("commitPreparedSnapshots")
            && m.methodType().equalsString("(Ljava/util/List;)Z");
        if (!batch && !(m.methodName().equalsString("settleInternalTrade")
            && m.methodType().equalsString("(JLjava/util/List;)Z"))) {
          b.with(e);
          return;
        }
        var code = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
        int end = code.size() - 2;
        if (m.flags().has(java.lang.reflect.AccessFlag.STATIC) || end < 1 || code.get(end).opcode() != Opcode.ICONST_1
            || code.getLast().opcode() != Opcode.IRETURN
            || code.stream()
                .filter(i -> i instanceof InvokeInstruction call && (batch
                    ? call.owner().asInternalName().equals(MANAGER) && call.name().equalsString("publishSnapshotLocked")
                        && call.type().equalsString("(Ljava/lang/String;L" + MODEL + "AoTDMarketData;)V")
                    : call.owner().asInternalName().equals(MODEL + "AoTDFactionTradeData$Shipment")
                        && call.name().equalsString("apply") && call.type().equalsString("()V")))
                .count() != 1)
          throw new IllegalStateException("Changed AoTD " + m.methodName());
        String stage = batch ? "before" : "settled";
        if (code.stream().anyMatch(i -> i instanceof InvokeInstruction call && call.owner().asSymbol().equals(HERE))) {
          int at = batch ? 0 : end - 4;
          if (at < 0 || code.get(at).opcode() != Opcode.ALOAD_0
              || !(code.get(at + 1) instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
                  && f.owner().asInternalName().equals(MANAGER) && f.name().equalsString("factionsTradeData"))
              || !(code.get(at + 2) instanceof ConstantInstruction k && stage.equals(k.constantValue()))
              || !(code.get(at + 3) instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                  && i.owner().asSymbol().equals(HERE) && i.name().equalsString("observe")
                  && i.typeSymbol().equals(OBSERVE)))
            throw new IllegalStateException("Changed AoTD observation " + stage);
          present++;
          b.with(e);
          return;
        }
        b.transformCode(body, new CodeTransform() {
          int position;
          public void accept(CodeBuilder out, CodeElement element) {
            if (element instanceof Instruction && position++ == (batch ? 0 : end)) {
              out.aload(0)
                  .getfield(model.thisClass().asSymbol(), "factionsTradeData", ClassDesc.of("java.util.LinkedHashMap"))
                  .ldc(stage).invokestatic(HERE, "observe", OBSERVE);
              if (batch) before++;
              else after++;
            }
            out.with(element);
          }
        });
      }
    };
    var out = cf.transformClass(model, ClassTransform.transformingMethods(plan));
    if (plan.present == 2 && plan.before == 0 && plan.after == 0) return null;
    if (plan.before != 1 || plan.after != 1) throw new IllegalStateException("Incomplete AoTD book observation");
    return out;
  }

  private record Row(Field weight, Field outside, Field eligible, Field revision, Field net, Field remaining) {
    Row(Class<?> type) throws ReflectiveOperationException {
      this(type.getField("weight"), type.getField("outsideWeight"), type.getField("internalTradeEligible"),
          type.getField("publicationRevision"), type.getField("netProductionValues"), type.getField("remainingNet"));
    }
  }

  public static void observe(Map<?, ?> factions, String stage) {
    if (!CampaignRandom.active() || CampaignRandom.generating()) return;
    String phase = CampaignRandom.phase();
    boolean before = stage.equals("before");
    try {
      Field markets = null;
      Row row = null;
      var log = new StringBuilder("[TradeBook] phase=").append(phase).append(" stage=").append(stage).append('\n');
      for (var faction : factions.entrySet()) {
        var group = faction.getValue();
        if (markets == null) {
          markets = group.getClass().getDeclaredField("tradeData");
          markets.setAccessible(true);
        }
        for (var entry : ((LinkedHashMap<?, ?>) markets.get(group)).entrySet()) {
          var data = entry.getValue();
          if (row == null) row = new Row(data.getClass());
          log.append("[TradeMarket] id=").append((String) entry.getKey()).append(" faction=")
              .append((String) faction.getKey()).append(" revision=").append(row.revision.getLong(data))
              .append(" eligible=").append(row.eligible.getBoolean(data)).append(" weight=")
              .append(Float.toHexString(row.weight.getFloat(data))).append(" outside=")
              .append(Float.toHexString(row.outside.getFloat(data)));
          append(log, " net=", row.net.get(data));
          if (!before) append(log, " left=", row.remaining.get(data));
          log.append('\n');
        }
      }
      System.out.print(log);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Cannot inspect AoTD shipment data", e);
    }
  }

  private static void append(StringBuilder log, String name, Object data) {
    log.append(name);
    for (var entry : ((LinkedHashMap<?, ?>) data).entrySet())
      log.append((String) entry.getKey()).append(':').append((int) entry.getValue()).append(',');
  }
}
