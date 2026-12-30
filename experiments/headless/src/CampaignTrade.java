import com.starsector.prepatcher.headless.SimulationRandomStream;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.reflect.Field;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Random;

/** One implicit exchange stream per commodity. Preserve the AoTD 2.0.2-spp2 matching algorithm. */
public final class CampaignTrade implements ClassFileTransformer {
  static final String TRADE = "data/kaysaar/aotd/tot/scripts/trade/";
  static final String TARGET = TRADE + "tasks/AoTDExternalTradeSolver";
  private static final String METHOD = "(L" + TRADE + "AoTDSectorExternalIndex;Ljava/lang/String;)V";
  private static final String PICKER = "com/fs/starfarer/api/util/WeightedRandomPicker";
  private static final boolean DETAIL = Boolean.getBoolean("traceCallers");
  private static volatile Throwable failure;

  static void check() {
    if (failure != null) throw new IllegalStateException("AoTD commodity stream transformation", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name) && !(DETAIL && CampaignTradeInputs.MANAGER.equals(name))) return null;
    try {
      return TARGET.equals(name) ? apply(loader, input) : CampaignTradeInputs.apply(loader, input);
    } catch (RuntimeException | LinkageError error) {
      failure = error;
      return null;
    }
  }

  static byte[] apply(ClassLoader loader, byte[] input) {
    var cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)));
    var model = cf.parse(input);
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("runForCommodity") && m.methodType().equalsString(METHOD)).findFirst()
        .orElseThrow();
    var body = method.code().orElseThrow();
    var calls =
        body.elementStream().filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast).toList();
    if (calls.stream().anyMatch(i -> i.owner().asInternalName().equals("CampaignTrade"))) return null;
    var plan = new CodeTransform() {
      int bci, slot, constructors, picks;
      int lastReceiver = -1;
      @Override
      public void accept(CodeBuilder b, CodeElement element) {
        if (!(element instanceof Instruction i)) {
          b.with(element);
          return;
        }
        int pc = bci;
        bci += i.sizeInBytes();
        if (pc == 78) {
          if (i.opcode() != Opcode.NEW) throw new IllegalStateException("Missing seller picker");
          slot = b.allocateLocal(TypeKind.REFERENCE);
          b.aload(2).aload(3).aload(4)
              .invokestatic(ClassDesc.of("CampaignTrade"), "stream",
                  MethodTypeDesc.ofDescriptor("(Ljava/lang/String;Ljava/util/List;Ljava/util/List;)Ljava/util/Random;"))
              .astore(slot);
        }
        if (i instanceof InvokeInstruction call && call.owner().asInternalName().equals(PICKER)) {
          if (call.opcode() == Opcode.INVOKESPECIAL && call.name().equalsString("<init>")
              && call.type().equalsString("()V") && (pc == 82 || pc == 91))
            constructors++;
          if (call.name().equalsString("pick")) {
            if (constructors != 2 || call.opcode() != Opcode.INVOKEVIRTUAL
                || !call.type().equalsString("()Ljava/lang/Object;")
                || !(pc == 243 && lastReceiver == 6 || pc == 253 && lastReceiver == 5))
              throw new IllegalStateException("Unexpected AoTD trade picker at " + pc);
            b.aload(slot).invokestatic(ClassDesc.of("CampaignRandom"), "trade",
                MethodTypeDesc.ofDescriptor("(L" + PICKER + ";Ljava/util/Random;)Ljava/lang/Object;"));
            picks++;
            return;
          }
        }
        lastReceiver = i instanceof LoadInstruction load && i.opcode() == Opcode.ALOAD ? load.slot() : -1;
        b.with(i);
      }
    };
    var changed = cf.transformClass(model, ClassTransform.transformingMethodBodies(method::equals, plan));
    if (plan.picks != 2) throw new IllegalStateException("Expected importer and exporter draws");
    return changed;
  }

  public static Random stream(String commodity, List<?> exporters, List<?> importers) {
    if (!CampaignRandom.active()) return null;
    if (DETAIL) {
      var detail = new StringBuilder("[TradeOffers] id=").append(commodity).append(" supply=");
      String supply = offers(exporters, detail);
      String demand = offers(importers, detail.append(" demand="));
      System.out.printf("[Trade] id=%s phase=%s supply=%s demand=%s%n%s%n", commodity, CampaignRandom.phase(), supply,
          demand, detail);
    }
    return CampaignRandom.collectionSource("AoTD.trade/" + commodity);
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
