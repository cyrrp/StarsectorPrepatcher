package com.starsector.prepatcher.agent.economy;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import org.objectweb.asm.Type;
import org.objectweb.asm.ClassReader;
import com.fs.starfarer.api.StarsectorPrepatcherTradeReputation;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.hasPatchMarker;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Restrict only the aggregation pass to markets whose owner or submarket can count for this faction. */
public final class TradeReputation implements StructuredPatch<TradeReputation.Plan> {
  public static final String KEY = "tradeReputationMarkets";
  public static final String STOCK = "com/fs/starfarer/api/impl/campaign/events/RepTrackerEvent";
  public static final String NEX = "exerelin/campaign/events/NexRepTrackerEvent";
  private static final String RUNTIME = "com/fs/starfarer/api/StarsectorPrepatcherTradeReputation";
  private static final String API = "com/fs/starfarer/api/campaign/";
  private static final String FACTION = API + "FactionAPI", ECONOMY = API + "econ/EconomyAPI";
  private static final String MARKET = API + "econ/MarketAPI", SUB = API + "econ/SubmarketAPI";
  private static final String TRADE = "checkForTradeReputationChanges", CHECK = "(L" + FACTION + ";)V";
  private static final String LIST = "Ljava/util/List;", COPY = "()" + LIST;
  private static final String MARKETS = "(L" + ECONOMY + ";Ljava/lang/Object;L" + FACTION + ";)" + LIST;
  private static final String SUBS = "(L" + MARKET + ";)" + LIST;
  private static final String BEGIN = "(Ljava/lang/Object;Ljava/lang/Class;)V";

  // Avoid allocating an ASM tree for unrelated classes. The two constant-pool
  // UTF8 prefixes are only a prefilter. Inspect the complete method below.
  public static void observe(ClassLoader loader, byte[] bytes) {
    for (int i = 13; i + 3 < bytes.length; i++) {
      if (bytes[i] != 'i' || bytes[i + 1] != 's' || bytes[i - 3] != 1 || bytes[i - 2] != 0) continue;
      if (!(bytes[i - 1] == "isParticipatesInEconomy".length() && bytes[i + 2] == 'P')
          && !(bytes[i - 1] == "isBlackMarket".length() && bytes[i + 2] == 'B')) continue;
      var node = new ClassNode();
      try {
        new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
      } catch (RuntimeException unsupported) {
        return; // A definition outside the agent's targets must still reach the VM unchanged.
      }
      for (var m : node.methods) {
        if (!m.desc.equals("()Z") || !(m.name.equals("isParticipatesInEconomy") || m.name.equals("isBlackMarket"))
            || (m.access & (ACC_SYNCHRONIZED | ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE)) != 0 || !m.tryCatchBlocks.isEmpty()) continue;
        var body = m.instructions;
        if (body.size() != 2 || body.getLast().getOpcode() != IRETURN) continue;
        int value = body.getFirst().getOpcode();
        if (value == ICONST_0 || value == ICONST_1)
          StarsectorPrepatcherTradeReputation.observed(loader, node.name, m.name, value == ICONST_1);
      }
      break;
    }
  }

  public static boolean visible(ClassLoader loader, ClassLoader runtime) {
    if (!ReadOnlyUiEconomyStepTransformer.isSameOrChildLoader(loader, runtime)) return false;
    try {
      for (String name : new String[]{RUNTIME, FACTION, ECONOMY, MARKET})
        if (Class.forName(name.replace('/', '.'), false, loader).getClassLoader() != runtime) return false;
      return true;
    } catch (ClassNotFoundException | SecurityException | LinkageError failure) {
      return false;
    }
  }

  record Plan(String owner, MethodNode advance, MethodInsnNode factions, MethodInsnNode check,
      MethodInsnNode xp, MethodNode trade, MethodInsnNode markets, MethodInsnNode subs, MethodInsnNode payout) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    boolean patched = hasPatchMarker(node, KEY);
    var plan = inspect(node, patched);
    return patched ? Match.alreadyApplied(KEY) : Match.plan(plan);
  }

  private static MethodInsnNode hook(String name, String desc) {
    return new MethodInsnNode(INVOKESTATIC, RUNTIME, name, desc, false);
  }

  @Override
  public PatchReport mutate(Plan p) {
    var start = new LabelNode();
    var stop = new LabelNode();
    var failure = new LabelNode();
    var code = p.advance.instructions;
    var enter = new InsnList();
    enter.add(new VarInsnNode(ALOAD, 0));
    enter.add(new LdcInsnNode(Type.getObjectType(p.owner)));
    enter.add(hook("begin", BEGIN));
    enter.add(start);
    code.insert(p.factions, enter);
    code.insertBefore(p.check, new InsnNode(DUP));
    code.insertBefore(p.check, hook("checking", CHECK));
    code.insertBefore(p.xp, stop);
    code.insertBefore(p.xp, hook("end", "()V"));
    code.add(failure);
    code.add(new FrameNode(F_FULL, 2, new Object[]{p.owner, FLOAT}, 1, new Object[]{"java/lang/Throwable"}));
    code.add(hook("end", "()V"));
    code.add(new InsnNode(ATHROW));
    p.advance.tryCatchBlocks.add(new TryCatchBlockNode(start, stop, failure, null));

    code = p.trade.instructions;
    code.insertBefore(p.markets, new VarInsnNode(ALOAD, 0));
    code.insertBefore(p.markets, new VarInsnNode(ALOAD, 1));
    code.set(p.markets, hook("markets", MARKETS));
    code.set(p.subs, hook("submarkets", SUBS));
    code.insertBefore(p.payout, hook("payout", "()V"));
    var report = new PatchReport();
    report.add("scoped faction sweep", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    inspect(node, true);
  }

  private static Plan inspect(ClassNode node, boolean patched) {
    boolean nex = NEX.equals(node.name);
    check(nex || STOCK.equals(node.name), "owner");
    var advance = requireMethod(node, "advance", "(F)V");
    var entry = requireMethod(node, TRADE, CHECK);
    var trade = nex ? requireMethod(node, TRADE, "(L" + FACTION + ";Z)V") : entry;
    if (nex) {
      var bridge = only(entry, INVOKEVIRTUAL, NEX, TRADE, trade.desc);
      check(countMethodInstructions(entry) == 1 && previousMeaningful(bridge).getOpcode() == ICONST_0
          && nextMeaningful(bridge).getOpcode() == RETURN, "Nex force flag");
    }
    check((trade.access & ACC_STATIC) == 0 && (advance.access & ACC_STATIC) == 0, "tracker methods");
    var factions = only(advance, INVOKEINTERFACE, API + "SectorAPI", "getAllFactions", COPY);
    var check = only(advance, INVOKEVIRTUAL, node.name, TRADE, CHECK);
    var xp = only(advance, INVOKEVIRTUAL, node.name, "checkForXPGain", "()V");
    var order = advance.instructions;
    check(order.indexOf(factions) < order.indexOf(check) && order.indexOf(check) < order.indexOf(xp)
        && nextMeaningful(xp).getOpcode() == RETURN, "faction loop");
    var first = calls(trade, INVOKEINTERFACE, ECONOMY, "getMarketsCopy", COPY);
    var inner = calls(trade, INVOKEINTERFACE, MARKET, "getSubmarketsCopy", COPY);
    requireCount("trade market loops", first.size(), patched ? 1 : 2);
    requireCount("trade submarket loops", inner.size(), patched ? 1 : 2);
    var markets = patched ? only(trade, INVOKESTATIC, RUNTIME, "markets", MARKETS) : first.get(0);
    var subs = patched ? only(trade, INVOKESTATIC, RUNTIME, "submarkets", SUBS) : inner.get(0);
    var payout = first.get(first.size() - 1);
    var tally = calls(trade, INVOKEVIRTUAL, node.name, "getRepPointsAndVolumeUsedFor", "(FL" + FACTION + ";)[F");
    requireCount("reputation totals", tally.size(), 2);
    check(order(trade, markets, subs, tally.get(0), tally.get(1), payout, inner.get(inner.size() - 1)),
        "amounts must precede the payout scan");
    validateAggregation(subs, tally.get(0));
    var p = new Plan(node.name, advance, factions, check, xp, trade, markets, subs, payout);
    requireCount("trade runtime references", countCalls(node, -1, RUNTIME, null, null), patched ? 7 : 0);
    requireCount("trade sweep handlers", advance.tryCatchBlocks.size(), patched ? 1 : 0);
    if (patched) verifyScope(p);
    else validateSweep(advance, factions, xp);
    return p;
  }

  // Only exceptions may leave the sweep without falling through end(). The two
  // compilers use different loop back-edges, but neither crosses a scope boundary.
  private static void validateSweep(MethodNode method, AbstractInsnNode begin, AbstractInsnNode end) {
    check(!hasExternalControlFlowEntry(method, begin, end), "external faction sweep entry");
    var code = method.instructions;
    int from = code.indexOf(begin), to = code.indexOf(end);
    for (var n = begin.getNext(); n != end; n = n.getNext()) {
      int op = n.getOpcode();
      check(!isReturnOpcode(op) && op != JSR && op != RET && op != TABLESWITCH && op != LOOKUPSWITCH,
          "unexpected faction sweep exit");
      if (n instanceof JumpInsnNode jump) {
        int target = code.indexOf(jump.label);
        check(from < target && target < to, "branch leaves faction sweep");
      }
    }
  }

  private static void validateAggregation(MethodInsnNode subs, MethodInsnNode tally) {
    // When both identities differ, the two IF_ACMPNE edges must bypass both volume reads.
    String shared = "com/fs/starfarer/api/impl/campaign/shared/";
    String plugin = API + "SubmarketPlugin";
    int uses = 0, tests = 0, participation = 0, accounts = 0, hostile = 0, black = 0;
    for (var n = nextMeaningful(subs); n != tally && n != null; n = nextMeaningful(n)) {
      check(!(n instanceof InvokeDynamicInsnNode), "unexpected dynamic aggregation callback");
      if (!(n instanceof MethodInsnNode m)) continue;
      if (callMatches(m, INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;")
          || callMatches(m, INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z")
          || callMatches(m, INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;")
          || callMatches(m, INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z")) continue;
      if (callMatches(m, INVOKEINTERFACE, MARKET, "getFaction", "()L" + FACTION + ";")
          || callMatches(m, INVOKEINTERFACE, SUB, "getFaction", "()L" + FACTION + ";")) {
        var local = nextMeaningful(m);
        check(requireVar(local, ALOAD, KEY).var == 1, "faction identity");
        if (nextMeaningful(local).getOpcode() == IF_ACMPNE) {
          var branch = (JumpInsnNode) nextMeaningful(local);
          check((tests == 0 ? MARKET : SUB).equals(m.owner) && uses == tests, "faction guards");
          var skip = nextMeaningful(branch.label);
          if (tests == 0) {
            requireVar(skip, ALOAD, KEY);
            requireCall(asMethod(nextMeaningful(skip), KEY), INVOKEINTERFACE, SUB, "getFaction",
                "()L" + FACTION + ";", KEY);
          } else {
            if (skip instanceof JumpInsnNode loop && loop.getOpcode() == GOTO) skip = nextMeaningful(loop.label);
            var next = nextMeaningful(skip);
            requireCall(asMethod(next, KEY), INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z", KEY);
          }
          tests++;
        }
      } else if (m.owner.equals(shared + "PlayerTradeDataForSubmarket")) {
        String volume = uses == 0 ? "Negative" : "Positive";
        requireCall(m, INVOKEVIRTUAL, m.owner, "getAccumulatedPlayerTradeValueFor" + volume, "()F", KEY);
        check(tests == ++uses, "guarded " + volume + " volume");
      } else if (callMatches(m, INVOKEINTERFACE, plugin, "isParticipatesInEconomy", "()Z")) {
        check(tests == 0 && accounts == 0 && ++participation == 1, "participation before account read");
        var branch = requireJump(nextMeaningful(m), IFNE, KEY);
        var sharedData = asMethod(nextMeaningful(branch.label), KEY);
        requireCall(sharedData, INVOKESTATIC, shared + "SharedData", "getData", "()L" + shared + "SharedData;", KEY);
        requireCall(asMethod(nextMeaningful(sharedData), KEY), INVOKEVIRTUAL, shared + "SharedData",
            "getPlayerActivityTracker", "()L" + shared + "PlayerActivityTracker;", KEY);
      } else if (callMatches(m, INVOKEVIRTUAL, shared + "PlayerActivityTracker", "getPlayerTradeData",
          "(L" + SUB + ";)L" + shared + "PlayerTradeDataForSubmarket;")) {
        check(tests == 0 && participation == 1 && ++accounts == 1, "initial trade data order");
      } else if (callMatches(m, INVOKEINTERFACE, FACTION, "isHostileTo", "(L" + FACTION + ";)Z")) {
        check(tests == 1 && uses == 0 && ++hostile == 1, "owner hostility");
      } else if (callMatches(m, INVOKEINTERFACE, plugin, "isBlackMarket", "()Z")) {
        check(tests == 1 && uses == 0 && hostile == 1 && ++black == 1, "owner black market");
      } else if (!callMatches(m, INVOKEINTERFACE, SUB, "getPlugin", "()L" + plugin + ";")
          && !callMatches(m, INVOKESTATIC, shared + "SharedData", "getData", "()L" + shared + "SharedData;")
          && !callMatches(m, INVOKEVIRTUAL, shared + "SharedData", "getPlayerActivityTracker",
              "()L" + shared + "PlayerActivityTracker;")) {
        throw mismatch(KEY + " unexpected aggregation callback " + m.owner + "." + m.name);
      }
    }
    check(uses == 2 && tests == 2 && accounts == 1 && black == 1, "both trade volume tests");
  }

  private static void verifyScope(Plan p) {
    var receiver = nextMeaningful(p.factions);
    var type = nextMeaningful(receiver);
    check(requireVar(receiver, ALOAD, KEY).var == 0 && type instanceof LdcInsnNode k
        && Type.getObjectType(p.owner).equals(k.cst), "tracker binding");
    var start = nextMeaningful(type);
    requireCall(asMethod(start, KEY), INVOKESTATIC, RUNTIME, "begin", BEGIN, KEY);
    var checking = previousMeaningful(p.check);
    requireCall(asMethod(checking, KEY), INVOKESTATIC, RUNTIME, "checking", CHECK, KEY);
    check(previousMeaningful(checking).getOpcode() == DUP, "faction input");
    var normal = previousMeaningful(p.xp);
    requireCall(asMethod(normal, KEY), INVOKESTATIC, RUNTIME, "end", "()V", KEY);
    validateSweep(p.advance, start, normal);
    var block = p.advance.tryCatchBlocks.get(0);
    var handler = nextMeaningful(block.handler);
    check(block.type == null && nextMeaningful(block.start) == nextMeaningful(start)
        && nextMeaningful(block.end) == normal && nextMeaningful(handler).getOpcode() == ATHROW, "scope cleanup");
    requireCall(asMethod(handler, KEY), INVOKESTATIC, RUNTIME, "end", "()V", KEY);
    var faction = previousMeaningful(p.markets);
    check(requireVar(faction, ALOAD, KEY).var == 1 && requireVar(previousMeaningful(faction), ALOAD, KEY).var == 0,
        "aggregation owner");
    requireCall(asMethod(previousMeaningful(p.payout), KEY), INVOKESTATIC, RUNTIME, "payout", "()V", KEY);
  }

  private static MethodInsnNode only(MethodNode m, int op, String type, String name, String desc) {
    var found = calls(m, op, type, name, desc);
    requireCount(KEY + " " + name, found.size(), 1);
    return found.get(0);
  }

  private static boolean order(MethodNode m, AbstractInsnNode... sites) {
    for (int i = 1; i < sites.length; i++)
      if (m.instructions.indexOf(sites[i - 1]) >= m.instructions.indexOf(sites[i])) return false;
    return true;
  }

  private static void check(boolean ok, String site) {
    if (!ok) throw mismatch(KEY + " " + site);
  }
}
