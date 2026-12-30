import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.starsector.prepatcher.headless.compat.CampaignTrade;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Observe published AoTD rows before a batch refresh and after internal shipments.
 * No lookup through Global, market access, extra refresh or reference retained between rows. */
public final class CampaignTradeInputs extends CampaignTrade {
  static final String MANAGER = TRADE + "manager/AoTDTradeManager";
  private static final String MODEL = TRADE + "models/";
  private static final ClassDesc HERE = ClassDesc.of("CampaignTradeInputs");
  private static final MethodTypeDesc OBSERVE = MethodTypeDesc.ofDescriptor("(Ljava/util/Map;Ljava/lang/String;)V");

  @Override
  protected byte[] rewrite(ClassLoader loader, String name, byte[] input) {
    return MANAGER.equals(name) ? apply(loader, input) : super.rewrite(loader, name, input);
  }

  @Override
  protected void beforePicker(CodeBuilder code) {
    code.aload(2).aload(3).aload(4).invokestatic(HERE, "trace",
        MethodTypeDesc.ofDescriptor("(Ljava/lang/String;Ljava/util/List;Ljava/util/List;)V"));
  }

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

  public static void trace(String commodity, List<?> exporters, List<?> importers) {
    if (!CampaignRandom.active()) return;
    var detail = new StringBuilder("[TradeOffers] id=").append(commodity).append(" supply=");
    String supply = offers(exporters, detail);
    String demand = offers(importers, detail.append(" demand="));
    System.out.printf("[Trade] id=%s phase=%s supply=%s demand=%s%n%s%n", commodity, CampaignRandom.phase(), supply,
        demand, detail);
  }

  // Hash only already assembled data. No re-entry into trade, settlement or the getters
  // for quantities and market shares, which can run work on demand.
  private static String offers(List<?> entries, StringBuilder detail) {
    try {
      Object first = null;
      for (var entry : entries) if (entry != null) {
        first = entry;
        break;
      }
      if (first == null) return entries.size() + "/none";
      Class<?> type = first.getClass();
      Field amount = type.getField("amount"), weight = type.getField("weight"), data = type.getField("data");
      Field marketId = data.getType().getField("marketId");
      long ordered = 1, total = 0, unordered = 0, quantities = 1;
      for (Object offer : entries) {
        if (offer == null) {
          ordered = 31 * ordered;
          quantities = 31 * quantities;
          continue;
        }
        var place = data.get(offer);
        int units = amount.getInt(offer);
        long bits = ((long) units << 32) ^ Float.floatToRawIntBits(weight.getFloat(offer));
        quantities = 31 * quantities + bits;
        String id = place == null ? null : (String) marketId.get(place);
        detail.append(id).append(':').append(units).append(':').append(Integer.toHexString((int) bits)).append(',');
        long item = SimulationRandomStream.mix(bits);
        if (id != null) {
          item = SimulationRandomStream.mix(item + id.length());
          for (int i = 0; i < id.length(); i++) item = SimulationRandomStream.mix(item + id.charAt(i));
        }
        ordered = 31 * ordered + item;
        unordered += item;
        total += units;
      }
      return "%d/%d/%x/%x/%x".formatted(entries.size(), total, quantities, ordered, unordered);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Cannot trace AoTD offer", e);
    }
  }
}
