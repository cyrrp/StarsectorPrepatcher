package com.starsector.prepatcher.agent.aotd;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import java.security.ProtectionDomain;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.hasPatchMarker;
import static com.starsector.prepatcher.agent.bytecode.OwnedTemplates.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Separate target availability from the full draw. Keep the event's choice and RNG in AoTD. */
public final class TradeDemand implements StructuredPatch<TradeDemand.Plan> {
  public static final String KEY = "aotdTradeDemand";
  private static final String ROOT = "data/kaysaar/aotd/tot/";
  private static final String EVENTS = ROOT + "events/", ITEMS = ROOT + "scripts/commoditydata/";
  public static final String TARGET = EVENTS + "AoTDTradeDemandEvent";
  static final String OTHER = EVENTS + "AoTDContrabandDemandEvent";
  private static final String CHOICE = TARGET + "$Target", DATA = ITEMS + "AoTDSupplyDemandData";
  private static final String TEMPLATE = "com/starsector/prepatcher/agent/templates/TradeDemandTemplate";
  private static final String HELPER = "spp$possible", QUERY = "(L" + TARGET + ";IL" + CHOICE + ";)I";
  private static final String CANDIDATES = "(I)Ljava/util/List;";
  private static final String STRING = "Ljava/lang/String;";
  private static final String RUNTIME = "com.fs.starfarer.api.StarsectorPrepatcherTradeDemand";

  public static boolean visible(ClassLoader loader, ClassLoader runtime, ProtectionDomain domain) {
    if (!ReadOnlyUiEconomyStepTransformer.isSameOrChildLoader(loader, runtime)) return false;
    try {
      return Class.forName(RUNTIME, false, loader).getClassLoader() == runtime
          && AoTDForkClassOwnership.matchesContract(loader, domain)
          && bindings(loader, domain);
    } catch (Exception | LinkageError unknown) {
      return false;
    }
  }

  // Resolve the actual remapped bytecode, including package-private members of Candidate
  // and class literals. Never load a mod class from the middle of its own transformation.
  private static boolean bindings(ClassLoader loader, ProtectionDomain domain) throws Exception {
    var types = new java.util.HashMap<String, ClassNode>();
    for (var helper : helpers(template())) {
      for (var op : helper.instructions) {
        String name;
        if (op instanceof MethodInsnNode call) name = call.owner;
        else if (op instanceof FieldInsnNode field) name = field.owner;
        else if (op instanceof TypeInsnNode type) name = type.desc;
        else if (op instanceof LdcInsnNode load && load.cst instanceof Type type)
          name = type.getInternalName();
        else continue;
        if (!name.startsWith(ROOT)) continue;
        var owner = types.get(name);
        if (owner == null) {
          owner = AoTDForkClassOwnership.ownedClass(loader, domain, name);
          types.put(name, owner);
        }
        if (!binding(owner, op)) return false;
      }
    }
    var economy = types.get(ROOT + "scripts/economy/AoTDEconomy");
    if (!"com/fs/starfarer/campaign/econ/Economy".equals(economy.superName)
        || !methods(economy, "getAllCommodityIds", "()Ljava/util/List;").isEmpty()) return false;
    var other = types.get(OTHER);
    if (!TARGET.equals(other.superName) || !methods(other, "getCandidates", CANDIDATES).isEmpty()) return false;
    var eligible = requireMethod(other, "isEligibleCommodity", "(" + STRING + ")Z");
    String manager = "ashlib/data/plugins/events/AshlibBaseEventManager";
    only(calls(eligible, INVOKESTATIC, manager, "getInstance", "()L" + manager + ";"), KEY);
    only(calls(eligible, INVOKEVIRTUAL, manager, "getEvents", "()Ljava/util/LinkedHashMap;"), KEY);
    var data = types.get(DATA);
    var supply = requireMethod(data, "getTotalRawUnitsFromSupply", "()I");
    var demand = requireMethod(data, "getTotalRawUnitsFromDemand", "()I");
    String raw = "(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;)I";
    only(calls(supply, INVOKEVIRTUAL, DATA, "getTotalRawAdditionalProduction", raw), KEY);
    only(calls(demand, INVOKEVIRTUAL, DATA, "getTotalRawAdditionalDemand", raw), KEY);
    return true;
  }

  private static boolean binding(ClassNode owner, AbstractInsnNode op) {
    boolean local = TARGET.equals(owner.name);
    boolean samePackage = owner.name.startsWith(EVENTS) && owner.name.lastIndexOf('/') == EVENTS.length() - 1;
    if (!samePackage && (owner.access & ACC_PUBLIC) == 0) return false;
    int access;
    boolean isStatic;
    if (op instanceof FieldInsnNode field) {
      access = requireField(owner, field.name, field.desc).access;
      if (op.getOpcode() == PUTFIELD && (access & ACC_FINAL) != 0) return false;
      isStatic = op.getOpcode() == GETSTATIC;
    } else if (op instanceof MethodInsnNode call) {
      // The helper calls each other and uses the same inherited AshLib getter as the stock draw.
      if (local && (call.name.startsWith("spp$") || call.name.equals("getUniqueEventTypeID"))) return true;
      if (call.itf != ((owner.access & ACC_INTERFACE) != 0)) return false;
      access = requireMethod(owner, call.name, call.desc).access;
      isStatic = op.getOpcode() == INVOKESTATIC;
    } else return op.getOpcode() != NEW || (owner.access & (ACC_ABSTRACT | ACC_INTERFACE)) == 0;
    return ((access & ACC_STATIC) != 0) == isStatic
        && (local || (access & ACC_PUBLIC) != 0 || (samePackage && (access & ACC_PRIVATE) == 0));
  }

  static ClassNode template() {
    var original = loadOwnedTemplate(TEMPLATE, "/" + TEMPLATE + ".class", KEY);
    var rebound = new ClassNode();
    original.accept(new ClassRemapper(rebound, new Remapper(ASM9) {
      @Override public String map(String name) {
        return switch (name) {
          case TEMPLATE -> TARGET;
          case TEMPLATE + "$Target" -> CHOICE;
          case TEMPLATE + "$Candidate" -> TARGET + "$Candidate";
          case TEMPLATE + "$Manager" -> TradeCollector.TARGET;
          case TEMPLATE + "$Event" -> TradeCollector.EVENT;
          case TEMPLATE + "$ForkEconomy" -> ROOT + "scripts/economy/AoTDEconomy";
          case TEMPLATE + "$Contraband" -> OTHER;
          case TEMPLATE + "$Settings" -> EVENTS + "TradeVolatilitySettings";
          case TEMPLATE + "$Commodity" -> ITEMS + "AoTDCommodityOnMarket";
          case TEMPLATE + "$Available" -> ITEMS + "AoTDAvailableStat";
          case TEMPLATE + "$Extra" -> ITEMS + "AoTDAdditionalProdData";
          case TEMPLATE + "$Data" -> DATA;
          case TEMPLATE + "$Spec" -> ROOT + "plugins/AoTDCommodityEconSpec";
          case TEMPLATE + "$Specs" -> ROOT + "plugins/AoTDCommodityEconSpecManager";
          case TEMPLATE + "$Base" -> ROOT + "plugins/AoTDBaseDemSupCalc";
          case TEMPLATE + "$Exponential" -> ROOT + "plugins/AoTDExponentialSupDemCalc";
          default -> name;
        };
      }
    }));
    return rebound;
  }

  private static java.util.List<MethodNode> helpers(ClassNode rebound) {
    var helpers = rebound.methods.stream().filter(m -> m.name.startsWith("spp$")).toList();
    for (var m : helpers) m.access = ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC;
    return helpers;
  }

  record Site(MethodNode method, MethodInsnNode draw, boolean configured) {}
  record Plan(ClassNode owner, Site initial, Site configured, MethodInsnNode draw, java.util.List<MethodNode> helpers) {}

  @Override public Match<Plan> match(ClassNode node) {
    boolean patched = hasPatchMarker(node, KEY);
    var plan = inspect(node, patched);
    return patched ? Match.alreadyApplied(KEY) : Match.plan(plan);
  }

  @Override public PatchReport mutate(Plan p) {
    guard(p.initial);
    guard(p.configured);
    p.draw.setOpcode(INVOKESTATIC);
    p.draw.name = "spp$weighted";
    p.draw.desc = "(L" + TARGET + ";I)Ljava/util/List;";
    p.owner.methods.addAll(p.helpers);
    var report = new PatchReport();
    report.add("availability checks", 2);
    report.add("weighted draws", 1);
    return report;
  }

  private static void guard(Site site) {
    InsnList code = new InsnList();
    LabelNode original = new LabelNode();
    code.add(new InsnNode(DUP2));
    code.add(site.configured ? new VarInsnNode(ALOAD, 1) : new InsnNode(ACONST_NULL));
    code.add(new MethodInsnNode(INVOKESTATIC, TARGET, HELPER, QUERY, false));
    code.add(new InsnNode(DUP));
    code.add(new JumpInsnNode(IFLT, original));
    code.add(new InsnNode(IRETURN));
    code.add(original);
    code.add(new FrameNode(F_FULL, 2, new Object[]{TARGET, site.configured ? CHOICE : INTEGER},
        3, new Object[]{TARGET, INTEGER, INTEGER}));
    code.add(new InsnNode(POP));
    site.method.instructions.insertBefore(site.draw, code);
  }

  @Override public void verify(Plan p, ClassNode node) {
    inspect(node, true);
  }

  private static void accumulation(MethodNode full, String name, String total) {
    var call = only(calls(full, INVOKEVIRTUAL, DATA, total, "()I"), KEY);
    var zero = previousMeaningful(previousMeaningful(call));
    requireField(previousMeaningful(zero), GETFIELD, TARGET + "$Candidate", name, "D", KEY);
    var max = asMethod(nextMeaningful(call), KEY);
    requireCall(max, INVOKESTATIC, "java/lang/Math", "max", "(II)I", KEY);
    var widen = nextMeaningful(max);
    var add = nextMeaningful(widen);
    if (zero.getOpcode() != ICONST_0 || widen.getOpcode() != I2D || add.getOpcode() != DADD)
      throw mismatch(KEY + " " + name + " contribution");
    requireField(nextMeaningful(add), PUTFIELD, TARGET + "$Candidate", name, "D", KEY);
  }

  private static void eligibility(MethodNode full, MethodInsnNode data, int vetoes) {
    int item = requireVar(previousMeaningful(data), ALOAD, KEY).var;
    var hidden = only(calls(full, INVOKEINTERFACE, "com/fs/starfarer/api/campaign/econ/MarketAPI", "isHidden", "()Z"), KEY);
    var visible = requireJump(nextMeaningful(hidden), IFEQ, KEY);
    var skip = requireJump(nextMeaningful(visible), GOTO, KEY);
    var settings = asMethod(nextMeaningful(skip), KEY);
    requireCall(settings, INVOKESTATIC, "com/fs/starfarer/api/Global", "getSettings",
        "()Lcom/fs/starfarer/api/SettingsAPI;", KEY);
    String spec = "com/fs/starfarer/api/campaign/econ/CommoditySpecAPI";
    var unit = only(calls(full, INVOKEINTERFACE, spec, "getEconUnit", "()F"), KEY);
    int specLocal = requireVar(previousMeaningful(unit), ALOAD, KEY).var;
    var zero = nextMeaningful(unit);
    var compare = nextMeaningful(zero);
    var nonpositive = requireJump(nextMeaningful(compare), IFLE, KEY);
    var commodity = only(calls(full, INVOKEVIRTUAL, TARGET, "isEligibleCommodity", "(" + STRING + ")Z"), KEY);
    var reject = requireJump(nextMeaningful(commodity), IFEQ, KEY);
    var excluded = onlyField(full, GETSTATIC, EVENTS + "TradeVolatilitySettings", "excludedCommodities", "Ljava/util/Set;", KEY);
    var load = nextMeaningful(excluded);
    requireVar(load, ALOAD, item, KEY);
    var id = asMethod(nextMeaningful(load), KEY);
    requireCall(id, INVOKEINTERFACE, "com/fs/starfarer/api/campaign/econ/CommodityOnMarketAPI", "getId", "()" + STRING, KEY);
    var contains = asMethod(nextMeaningful(id), KEY);
    requireCall(contains, INVOKEINTERFACE, "java/util/Set", "contains", "(Ljava/lang/Object;)Z", KEY);
    var blocked = requireJump(nextMeaningful(contains), IFNE, KEY);
    var receiver = nextMeaningful(blocked);
    requireVar(receiver, ALOAD, specLocal, KEY);
    var excludedTag = onlyField(full, GETSTATIC, EVENTS + "TradeVolatilitySettings", "excludedCommodityTag", STRING, KEY);
    var tag = asMethod(nextMeaningful(excludedTag), KEY);
    requireCall(tag, INVOKEINTERFACE, spec, "hasTag", "(" + STRING + ")Z", KEY);
    var pass = requireJump(nextMeaningful(tag), IFEQ, KEY);
    var tagged = requireJump(nextMeaningful(pass), GOTO, KEY);
    // FCMPG preserves !(unit <= 0f) for NaN. All rejections must continue the commodity loop.
    if (zero.getOpcode() != FCONST_0 || compare.getOpcode() != FCMPG || nonpositive.label != skip.label
        || reject.label != skip.label || nextMeaningful(reject) != excluded || blocked.label != skip.label
        || nextMeaningful(receiver) != excludedTag || tagged.label != skip.label || nextMeaningful(tagged) != nextMeaningful(pass.label))
      throw mismatch(KEY + " commodity eligibility");

    var source = only(calls(full, INVOKEVIRTUAL, ITEMS + "AoTDAdditionalProdData", "getSources", "()Ljava/util/List;"), KEY);
    var demand = previousMeaningful(source);
    requireField(demand, GETFIELD, DATA, "additionalDemand", "L" + ITEMS + "AoTDAdditionalProdData;", KEY);
    var dataLoad = requireVar(previousMeaningful(demand), ALOAD, KEY);
    var add = asMethod(nextMeaningful(source), KEY);
    requireCall(add, INVOKEINTERFACE, "java/util/Set", "addAll", "(Ljava/util/Collection;)Z", KEY);
    if (dataLoad.var != requireVar(nextMeaningful(data), ASTORE, KEY).var
        || requireVar(previousMeaningful(dataLoad), ALOAD, KEY).var != vetoes || nextMeaningful(add).getOpcode() != POP)
      throw mismatch(KEY + " demand veto set");
    var market = only(calls(full, INVOKESTATIC, TARGET, "isEligibleMarket",
        "(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;" + STRING + ")Z"), KEY);
    var fail = requireJump(nextMeaningful(market), IFEQ, KEY);
    var amount = only(calls(full, INVOKEVIRTUAL, TARGET, "getCandidateDemandAmount",
        "(L" + DATA + ";Lcom/fs/starfarer/api/campaign/econ/MarketAPI;I)I"), KEY);
    var empty = requireJump(nextMeaningful(amount), IFLE, KEY);
    if (!full.tryCatchBlocks.isEmpty() || nextMeaningful(visible.label) != settings
        || fail.label != empty.label || requireJump(nextMeaningful(empty.label), GOTO, KEY).label != skip.label
        || full.instructions.indexOf(source) >= full.instructions.indexOf(hidden))
      throw mismatch(KEY + " market filters or source vetoes");
  }

  // Compare just the result filters, without compiler line numbers, frames
  // or synthetic lambda names. Include the predicates and all branch targets.
  // Keep the receiver and incoming operands distinct, then name temporaries by
  // their first store. A local allocated before this region can move every slot.
  private static java.util.List<Object> filter(ClassNode owner, AbstractInsnNode first, int... inputs) {
    var locals = new java.util.HashMap<Integer, Integer>();
    locals.put(0, 0);
    for (int slot : inputs)
      if (locals.put(slot, locals.size()) != null) throw mismatch(KEY + " aliased filter operands");
    var copy = new MethodNode(0, "filter", "()V", null, null);
    var labels = new java.util.IdentityHashMap<LabelNode, LabelNode>();
    for (var n = first; n != null; n = n.getNext())
      if (n instanceof LabelNode l) labels.put(l, new LabelNode());
    var result = new java.util.ArrayList<Object>();
    for (var n = first; n != null; n = n.getNext()) {
      if (n instanceof FrameNode || n instanceof LineNumberNode) continue;
      if (n instanceof JumpInsnNode jump && !labels.containsKey(jump.label))
        throw mismatch(KEY + " branch leaves order filter");
      if (n instanceof InvokeDynamicInsnNode call) {
        if (call.bsmArgs.length != 3 || !(call.bsmArgs[1] instanceof Handle h) || !TARGET.equals(h.getOwner()))
          throw mismatch(KEY + " order predicate");
        var predicate = requireMethod(owner, h.getName(), h.getDesc());
        result.add(java.util.List.of(call.name, call.desc, call.bsm, call.bsmArgs[0], h.getTag(), h.getDesc(),
            templateBody(predicate), call.bsmArgs[2]));
        copy.instructions.add(new InsnNode(NOP));
      } else if (n instanceof VarInsnNode var) {
        if (var.getOpcode() == ASTORE) locals.putIfAbsent(var.var, locals.size());
        var slot = locals.get(var.var);
        if (slot == null) throw mismatch(KEY + " unexpected filter input");
        copy.instructions.add(new VarInsnNode(var.getOpcode(), slot));
      } else copy.instructions.add(n.clone(labels));
    }
    result.addAll(templateBody(copy));
    return result;
  }

  private static void filters(ClassNode node, ClassNode reference, MethodNode full, Site configured, VarInsnNode vetoes) {
    var target = requireMethod(reference, "matchesTarget", "(L" + CHOICE + ";)Z");
    var match = only(calls(target, INVOKEVIRTUAL, TARGET, "getCandidates", CANDIDATES), KEY);
    var items = only(calls(full, INVOKESPECIAL, "java/util/LinkedHashMap", "<init>", "()V"), KEY);
    int candidates = requireVar(nextMeaningful(items), ASTORE, KEY).var;
    var orders = requireMethod(reference, "filterOrders", "(Ljava/util/LinkedHashMap;Ljava/util/Set;)Ljava/util/List;");
    var start = only(meaningfulInstructions(full).stream().filter(n -> n instanceof TypeInsnNode op
        && op.getOpcode() == NEW && op.desc.equals("java/util/ArrayList")).toList(), KEY);
    // Before filtering, the only use of this fresh set is the demand addAll checked in eligibility.
    int reads = 0;
    for (var n = vetoes.getNext(); n != start; n = n.getNext()) {
      if (n == null) throw mismatch(KEY + " veto set lifetime");
      if (n instanceof VarInsnNode v && v.var == vetoes.var && (v.getOpcode() != ALOAD || ++reads != 1))
        throw mismatch(KEY + " extra veto set use");
    }
    var end = only(opcodeReturns(full, ARETURN, KEY), KEY);
    if (reads != 1 || hasExternalControlFlowEntry(full, start, end) || countOpcode(full, ATHROW) != 0
        || !filter(node, start, candidates, vetoes.var).equals(filter(reference, firstExecutable(orders), 1, 2))
        || !filter(node, configured.draw, 1).equals(filter(reference, match, 1)))
      throw mismatch(KEY + " order filter or target selection");
  }

  private static Plan inspect(ClassNode node, boolean patched) {
    if (!TARGET.equals(node.name)) throw mismatch(KEY + " owner");
    TradeCollector.checkChoice(node, patched);
    var full = requireMethod(node, "getCandidates", CANDIDATES);
    var orders = only(calls(full, INVOKEVIRTUAL, TARGET, "getOrders", "()Ljava/util/LinkedHashMap;"), KEY);
    var keys = asMethod(nextMeaningful(orders), KEY);
    requireCall(keys, INVOKEVIRTUAL, "java/util/LinkedHashMap", "keySet", "()Ljava/util/Set;", KEY);
    var set = asMethod(nextMeaningful(keys), KEY);
    requireCall(set, INVOKESPECIAL, "java/util/LinkedHashSet", "<init>", "(Ljava/util/Collection;)V", KEY);
    var data = only(calls(full, INVOKESTATIC, TARGET, "getData",
        "(Lcom/fs/starfarer/api/campaign/econ/CommodityOnMarketAPI;)L" + DATA + ";"), KEY);
    var vetoes = requireVar(nextMeaningful(set), ASTORE, KEY);
    eligibility(full, data, vetoes.var);
    var reference = template();
    var configured = site(node, true, patched);
    filters(node, reference, full, configured, vetoes);
    accumulation(full, "demand", "getTotalRawUnitsFromDemand");
    accumulation(full, "supply", "getTotalRawUnitsFromSupply");
    var get = requireMethod(node, "getData", "(Lcom/fs/starfarer/api/campaign/econ/CommodityOnMarketAPI;)L" + DATA + ";");
    String commodity = ITEMS + "AoTDCommodityOnMarket", stat = ITEMS + "AoTDAvailableStat";
    only(calls(get, INVOKEVIRTUAL, commodity, "getAoTDAvailableStat", "()L" + stat + ";"), KEY);
    only(calls(get, INVOKEVIRTUAL, stat, "getSupplyDemandDataIfInitialized", "()L" + DATA + ";"), KEY);
    if (countMethodInstructions(get) != 2 || !get.tryCatchBlocks.isEmpty()) throw mismatch(KEY + " commodity source");
    only(calls(full, INVOKEVIRTUAL, TARGET, "getUniqueEventTypeID", "()" + STRING), KEY);
    only(calls(full, INVOKEINTERFACE, "com/fs/starfarer/api/campaign/econ/MarketAPI",
        "getAllCommodities", "()Ljava/util/List;"), KEY);
    only(calls(full, INVOKEINTERFACE, "com/fs/starfarer/api/campaign/econ/EconomyAPI",
        "getMarketsCopy", "()Ljava/util/List;"), KEY);
    requireMethod(node, "getSourceIdForEvent", "(" + STRING + STRING + STRING + ")" + STRING);
    var roll = requireMethod(node, "configureEventBeforeFiringUp", "()V");
    var draw = patched ? only(calls(roll, INVOKESTATIC, TARGET, "spp$weighted", "(L" + TARGET + ";I)Ljava/util/List;"), KEY)
        : only(calls(roll, INVOKEVIRTUAL, TARGET, "getCandidates", CANDIDATES), "weighted draw");
    var helpers = helpers(reference);
    for (var helper : helpers) for (var op : helper.instructions) {
      if (op instanceof MethodInsnNode call && TARGET.equals(call.owner) && !binding(node, op))
        throw mismatch(KEY + " " + call.name + " binding");
      if (op instanceof FieldInsnNode field && TARGET.equals(field.owner) && !binding(node, op))
        throw mismatch(KEY + " " + field.name + " binding");
    }
    for (var helper : helpers) {
      var methods = node.methods.stream().filter(m -> helper.name.equals(m.name)).toList();
      requireCount("query definitions", methods.size(), patched ? 1 : 0);
      if (patched) {
        var m = methods.get(0);
        if (m.access != helper.access || !helper.desc.equals(m.desc) || !templateBody(m).equals(templateBody(helper)))
          throw mismatch(KEY + " altered " + helper.name);
      }
    }
    requireCount("query consumers", countCalls(node, -1, TARGET, HELPER, null), patched ? 2 : 0);
    return new Plan(node, site(node, false, patched), configured, draw, helpers);
  }

  private static Site site(ClassNode node, boolean configured, boolean patched) {
    String name = configured ? "canFireAfterConfiguration" : "canEvenFireEvent";
    var m = requireMethod(node, name, "()Z");
    var draw = only(calls(m, INVOKEVIRTUAL, TARGET, "getCandidates", CANDIDATES), name);
    if (!m.tryCatchBlocks.isEmpty() || (m.access & ACC_STATIC) != 0) throw mismatch(KEY + " " + name);
    AbstractInsnNode input = previousMeaningful(draw);
    if (patched) {
      var hook = only(calls(m, INVOKESTATIC, TARGET, HELPER, QUERY), name);
      var choice = previousMeaningful(hook);
      if (configured) requireVar(choice, ALOAD, KEY);
      if (configured ? ((VarInsnNode) choice).var != 1 : choice.getOpcode() != ACONST_NULL)
        throw mismatch(KEY + " target");
      var copy = previousMeaningful(choice);
      var next = nextMeaningful(hook);
      var jump = requireJump(nextMeaningful(next), IFLT, KEY);
      var success = nextMeaningful(jump);
      if (copy.getOpcode() != DUP2 || next.getOpcode() != DUP || success.getOpcode() != IRETURN
          || nextMeaningful(jump.label) != input || nextMeaningful(success) != input || input.getOpcode() != POP)
        throw mismatch(KEY + " query dispatch");
      input = previousMeaningful(copy);
    }
    if (configured) {
      if (input != onlyField(m, GETFIELD, CHOICE, "percent", "I", KEY)) throw mismatch(KEY + " configured percent");
      input = previousMeaningful(input);
    }
    if (requireVar(input, configured ? ALOAD : ILOAD, name).var != 1
        || requireVar(previousMeaningful(input), ALOAD, name).var != 0)
      throw mismatch(KEY + " original arguments");
    requireCall(asMethod(nextMeaningful(draw), name), INVOKEINTERFACE, "java/util/List",
        configured ? "iterator" : "isEmpty", configured ? "()Ljava/util/Iterator;" : "()Z", KEY);
    if (!configured) {
      // The unconfigured test must return !candidates.isEmpty() without any other consumer.
      var empty = requireJump(nextMeaningful(nextMeaningful(draw)), IFNE, name);
      var yes = nextMeaningful(empty);
      var end = requireJump(nextMeaningful(yes), GOTO, name);
      var no = nextMeaningful(end);
      var result = nextMeaningful(no);
      if (yes.getOpcode() != ICONST_1 || nextMeaningful(empty.label) != no || no.getOpcode() != ICONST_0
          || nextMeaningful(end.label) != result || result.getOpcode() != IRETURN || nextMeaningful(result) != null)
        throw mismatch(KEY + " availability result");
    }
    return new Site(m, draw, configured);
  }
}
