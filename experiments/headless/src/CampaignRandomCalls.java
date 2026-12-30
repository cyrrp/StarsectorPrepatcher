import com.starsector.prepatcher.headless.compat.ModCampaignRandomCalls;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** CLI diagnostics run on the current routed class. */
final class CampaignRandomCalls implements ClassFileTransformer {
  private static final CampaignAudit RULES = new CampaignAudit();
  private static volatile Throwable failure;

  static void check() {
    if (failure != null) throw new IllegalStateException("World RNG transform failed", failure);
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    return RULES.apply(loader, name, input);
  }

  static byte[] audit(ClassLoader loader, String name, byte[] input) {
    return CampaignAudit.audit(loader, name, input);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (loader == null || name == null) return null;
    try {
      var routed = apply(loader, name, input);
      if (CampaignAudit.TRACE) {
        var traced = audit(loader, name, routed == null ? input : routed);
        if (traced != null) return traced;
      }
      return routed;
    } catch (RuntimeException | LinkageError error) {
      failure = new IllegalStateException(name, error);
      failure.printStackTrace();
      return null;
    }
  }
}

final class CampaignAudit extends ModCampaignRandomCalls {
  CampaignAudit() {
    super(ClassDesc.of("CampaignRandom"));
  }

  private static final String INDUSTRY = "indevo/utils/ModPlugin";
  private static final String SALVAGE = "indevo/exploration/salvage/utils/IndEvo_SalvageSpecialAssigner";
  private static final String AVALI = "data/scripts/world/AvaliModMarketGen";
  static final boolean TRACE = Boolean.getBoolean("traceCallers");
  private static final ClassDesc GENERATION = ClassDesc.of("CampaignGenerators");

  byte[] apply(ClassLoader loader, String name, byte[] input) {
    return rewrite(loader, name, input);
  }

  @Override
  protected void afterNomadLocations(CodeBuilder b) {
    if (TRACE) b.aload(1).aload(5).invokestatic(GENERATION, "traceNomad", sig("(Ljava/util/Random;Ljava/lang/Object;)V"));
  }

  private static byte[] auditCaches(ClassLoader loader, String name, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    int[] seen = {0};
    var out = cf.transformClass(cf.parse(input), ClassTransform.transformingMethods((mb, e) -> {
      if (!(e instanceof CodeModel body) || body.elementStream().anyMatch(x -> x instanceof InvokeInstruction i
          && i.name().equalsString("traceCache") && i.owner().asSymbol().equals(GENERATION))) {
        mb.with(e);
        return;
      }
      var owner = body.parent().orElseThrow();
      var method = owner.methodName().stringValue();
      boolean special =
          name.equals(SPECIAL_CACHES) && method.equals("initialize") && owner.methodType().equalsString(SECTOR);
      boolean picker = name.equals(FORTIFIED_CACHES) && method.equals("getSystemPicker")
          && owner.methodType().equalsString("(Ljava/util/Random;)L" + PICKER + ";");
      boolean selection = name.equals(FORTIFIED_CACHES) && method.equals("addCache")
          && owner.methodType().equalsString("(" + SYSTEM + "L" + PICKER + ";)V");
      if (!(special || picker || selection)) {
        mb.with(e);
        return;
      }
      var descriptor = sig("(Ljava/lang/Object;Ljava/lang/Object;)V");
      mb.transformCode(body, (b, op) -> {
        // Peek only at results already on the stack. No re-query of a live entity list.
        if (special && op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
            && i.owner().asInternalName().equals(SPECIAL_CACHES) && i.type().equalsString("(" + SYSTEM + ")V")
            && i.name().stringValue().endsWith("Cache")) {
          b.dup().ldc(i.name().stringValue()).invokestatic(GENERATION, "traceCache", descriptor);
          seen[0]++;
        }
        if (picker && op instanceof ReturnInstruction r && r.opcode() == Opcode.ARETURN) {
          b.dup().aconst_null().invokestatic(GENERATION, "traceCache", descriptor);
          seen[0]++;
        }
        b.with(op);
        if (selection && op instanceof TypeCheckInstruction cast && cast.opcode() == Opcode.CHECKCAST
            && cast.type().asInternalName().equals(FORTIFIED_CACHES + "$LocationType")) {
          b.dup().aload(0).swap().invokestatic(GENERATION, "traceCache", descriptor);
          seen[0]++;
        }
      });
    }));
    if (seen[0] == 0) return null;
    if (seen[0] != (name.equals(SPECIAL_CACHES) ? 3 : 2))
      throw new IllegalStateException("Unknown cache placement sites in " + name);
    return out;
  }

  // This pass consumes the routed bytecode. Duplicate the receiver without changing
  // the argument stack or virtual dispatch. Only the original star RNG is logged.
  static byte[] audit(ClassLoader loader, String name, byte[] input) {
    if (name.equals(AVALI)) return auditAvali(loader, input);
    if (name.equals(SPECIAL_CACHES) || name.equals(FORTIFIED_CACHES)) return auditCaches(loader, name, input);
    if (!(name.startsWith("com/fs/starfarer/campaign/") || name.startsWith("com/fs/starfarer/api/impl/campaign/")
        || name.startsWith("com/fs/starfarer/api/util/") || name.startsWith("lostsector/") || name.equals(INDUSTRY)
        || name.equals(STATIONS) || name.equals(SALVAGE) || name.equals(ARTILLERY) || name.startsWith("org/magiclib/")
        || name.startsWith("org/selkie/")))
      return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    if (!name.equals(INDUSTRY) && !hasCalls(model)) return null;
    boolean[] changed = {false};
    var out = cf.transformClass(model, ClassTransform.transformingMethods((mb, e) -> {
      if (!(e instanceof CodeModel body) || body.elementStream()
          .anyMatch(x -> x instanceof InvokeInstruction i
              && (i.name().equalsString("traceStar") || i.name().equalsString("traceSalvage")
                  || i.name().equalsString("traceSalvageWrite") || i.name().equalsString("traceEngineId")
                  || i.name().equalsString("traceOrbit") || i.name().equalsString("traceLocations"))
              && i.owner().asSymbol().equals(GENERATION))) {
        mb.with(e);
        return;
      }
      String method = body.parent().orElseThrow().methodName().stringValue();
      if (name.equals(THEME) && method.equals("getLocations")
          && body.parent().get().methodType().equalsString("(Ljava/util/Random;" + SYSTEM
              + "FLjava/util/LinkedHashMap;)Lcom/fs/starfarer/api/util/WeightedRandomPicker;")) {
        int[] returns = {0};
        mb.transformCode(body, (b, op) -> {
          if (op instanceof ReturnInstruction r && r.opcode() == Opcode.ARETURN) {
            b.dup().aload(1).fload(2).invokestatic(GENERATION, "traceLocations",
                sig("(Ljava/lang/Object;Ljava/lang/Object;F)V"));
            returns[0]++;
          }
          b.with(op);
        });
        if (returns[0] != 1) throw new IllegalStateException("Unknown location picker");
        changed[0] = true;
        return;
      }
      if (name.equals(THEME) && method.equals("findGaps")
          && body.parent().get().methodType().equalsString("(" + TOKEN + "FFF)Ljava/util/List;")) {
        int[] returns = {0};
        mb.transformCode(body, (b, op) -> {
          // RC10's first return has no containing location. At the final one the
          // sorted obstacles (6), location (5) and returned gaps are all available.
          if (op instanceof ReturnInstruction r && r.opcode() == Opcode.ARETURN && ++returns[0] == 2)
            b.dup().aload(0).aload(5).aload(6).fload(1).fload(2).fload(3).invokestatic(GENERATION, "traceOrbit",
                sig("(Ljava/util/List;Ljava/lang/Object;Ljava/lang/Object;Ljava/util/List;FFF)V"));
          b.with(op);
        });
        if (returns[0] != 2) throw new IllegalStateException("Unknown orbit gap calculation");
        changed[0] = true;
        return;
      }
      if (name.equals("com/fs/starfarer/campaign/CampaignEngine") && method.equals("genUID")
          && body.parent().get().methodType().equalsString("()Ljava/lang/String;")) {
        int[] reads = {0};
        mb.transformCode(body, (b, op) -> {
          if (op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals("java/lang/Long") && i.name().equalsString("toHexString")
              && i.type().equalsString("(J)Ljava/lang/String;")) {
            b.dup2().invokestatic(GENERATION, "traceEngineId", sig("(J)V"));
            reads[0]++;
          }
          b.with(op);
        });
        if (reads[0] != 1) throw new IllegalStateException("Unknown campaign ID source");
        changed[0] = true;
        return;
      }
      if (name.equals(MISC) && method.equals("setSalvageSpecial")
          && body.parent().get().methodType().equalsString("(" + TOKEN + "Ljava/lang/Object;)V")) {
        mb.transformCode(body, (b, op) -> {
          if (op instanceof ReturnInstruction) b.aload(0).aload(1).invokestatic(GENERATION, "traceSalvageWrite",
              sig("(Ljava/lang/Object;Ljava/lang/Object;)V"));
          b.with(op);
        });
        changed[0] = true;
        return;
      }
      boolean industry = name.equals(INDUSTRY) && method.equals("onNewGameAfterEconomyLoad");
      boolean boundary = name.equals("lostsector/ModPlugin") && method.equals("onNewGameAfterProcGen");
      mb.transformCode(body, new CodeTransform() {
        int index;
        @Override
        public void accept(CodeBuilder b, CodeElement element) {
          if (element instanceof InvokeInstruction i) {
            String op = i.name().stringValue(), descriptor = i.type().stringValue();
            if (name.equals(SALVAGE) && method.equals("init") && i.owner().asInternalName().equals(SALVAGE)
                && op.equals("addOrReplaceSpecial") && descriptor.equals("(" + TOKEN + "Ljava/util/Random;)V")) {
              b.dup2().pop().invokestatic(GENERATION, "traceSalvage", sig("(Ljava/lang/Object;)V"));
              changed[0] = true;
            }
            if (name.equals(STATIONS) && method.equals("init") && op.equals("getMarkets")
                && i.owner().asInternalName().equals("com/fs/starfarer/api/campaign/econ/EconomyAPI")
                && descriptor.equals("(Lcom/fs/starfarer/api/campaign/LocationAPI;)Ljava/util/List;")) {
              b.dup().invokestatic(GENERATION, "traceSalvage", sig("(Ljava/lang/Object;)V"));
              changed[0] = true;
            }
            if (industry && i.owner().asInternalName().startsWith("indevo/") && descriptor.equals("()V")
                && !op.equals("<init>")
                || boundary && i.opcode() == Opcode.INVOKESTATIC
                    && i.owner().asInternalName().startsWith("lostsector/")) {
              b.with(i).aconst_null().ldc("after:" + i.owner().asInternalName() + "." + op).invokestatic(GENERATION,
                  "traceStar", sig("(Ljava/util/Random;Ljava/lang/String;)V"));
              changed[0] = true;
              return;
            }
            if (i.opcode() == Opcode.INVOKEVIRTUAL && i.owner().asInternalName().equals(RANDOM)
                && (op.startsWith("next") || op.equals("setSeed"))) {
              if (descriptor.startsWith("()")) b.dup();
              else if (descriptor.startsWith("(I)") || descriptor.equals("([B)V")) b.dup2().pop();
              else if (descriptor.startsWith("(J)")) b.dup2_x1().pop2().dup_x2();
              else {
                b.with(i);
                return;
              }
              b.ldc(name + "." + method + "#" + index++ + "/" + op + descriptor).invokestatic(GENERATION, "traceStar",
                  sig("(Ljava/util/Random;Ljava/lang/String;)V"));
              changed[0] = true;
            }
          }
          b.with(element);
        }
      });
    }));
    return changed[0] ? out : null;
  }

  // Both floats are on the stack. Preserve the mod's explicit seed and single nextFloat().
  private static byte[] auditAvali(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    int[] comparisons = {0};
    var result = cf.transformClass(model,
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("AddRandomTypeAvaliSubmarket")
            && m.methodType().equalsString("(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;F)V")
            && !m.flags().has(java.lang.reflect.AccessFlag.STATIC), (b, e) -> {
              if (e instanceof InvokeInstruction call && call.owner().asSymbol().equals(GENERATION)
                  && call.name().equalsString("traceAvali"))
                comparisons[0] = -1;
              if (comparisons[0] >= 0 && e instanceof Instruction i
                  && (i.opcode() == Opcode.FCMPG || i.opcode() == Opcode.FCMPL)) {
                b.dup2().aload(1).fload(2).invokestatic(GENERATION, "traceAvali", sig("(FFLjava/lang/Object;F)V"));
                comparisons[0]++;
              }
              b.with(e);
            }));
    if (comparisons[0] == -1) return null;
    if (comparisons[0] != 1) throw new IllegalStateException("Unexpected Avali chance comparisons");
    return result;
  }
}
