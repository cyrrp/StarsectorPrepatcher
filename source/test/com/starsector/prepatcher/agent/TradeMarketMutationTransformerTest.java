package com.starsector.prepatcher.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.BasicVerifier;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.jar.JarFile;
import com.starsector.prepatcher.agent.aotd.AoTDDetachedCargoContextTransformer;
import com.starsector.prepatcher.agent.uieconomy.TradeMarketMutationTransformer;

import static com.starsector.prepatcher.agent.bytecode.Queries.nextMeaningful;
import static com.starsector.prepatcher.agent.bytecode.Queries.previousMeaningful;

/** Exact trade guard/fallback and same-class Cargo composition contract. */
public final class TradeMarketMutationTransformerTest {
  private static final String TARGET = TradeMarketMutationTransformer.TARGET;
  private static final String RUNTIME = "com/fs/starfarer/api/StarsectorPrepatcherUiEconomyRuntime";
  private static final String ECONOMY_API = "com/fs/starfarer/api/campaign/econ/EconomyAPI";
  private static final String MARKET_DESC = "Lcom/fs/starfarer/campaign/econ/Market;";
  private static final String MARKER = "spp$patched$tradeMarketMutationRefresh";
  private static final String PREPARE = "prepareTradeMarketMutation";
  private static final String PREPARE_DESC = "(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;)V";
  private static final String GUARD = "shouldHandleTradeMarketMutationEconomyStep";
  private static final String GUARD_DESC = "(L" + ECONOMY_API + ";" + "Lcom/fs/starfarer/api/campaign/econ/MarketAPI;"
      + "Lcom/fs/starfarer/api/campaign/PlayerMarketTransaction;)Z";
  private static final String CARGO_GUARD_DESC =
      "(Ljava/lang/Object;Ljava/lang/Object;ZLjava/lang/Object;" + "Ljava/lang/Object;Ljava/lang/Object;)Z";

  private TradeMarketMutationTransformerTest() {}

  public static void main(String[] args) throws Exception {
    if (args.length > 1 && "--trade-only".equals(args[0])) {
      for (int i = 1; i < args.length; i++) exerciseNativeTrade(Path.of(args[i]));
      return;
    }
    require(args.length == 1 && !"--trade-only".equals(args[0]),
        "Usage: TradeMarketMutationTransformerTest <canonical jar> | --trade-only <native jar>...");
    inspectRuntimeFailOpenBoundaries();
    byte[] original = readClass(Path.of(args[0]), TARGET);
    String marketField = priceReceiver(read(original)).name;
    exerciseVariant(original, marketField);
    byte[] repaired = IllegalObfuscatedMemberNameRepair.repair(TARGET, original);
    require(repaired != original, "fixture did not exercise name repair");
    exerciseVariant(repaired, priceReceiver(read(repaired)).name);
    exerciseVariant(renameMarketField(original, marketField, "future_market_identity"), "future_market_identity");
    exerciseTrade(new TradeMarketMutationTransformer(true, null), TARGET, shiftLocals(original), marketField);
    assertFieldRejections(original, marketField);

    System.out.println("OK trade guard market fields preserve virtual doubleStep; "
        + "exact CFG, idempotence, rollback, BasicVerifier, and trade->Cargo composition");
  }

  // Probe the native trade surface independently of the canonical Cargo constructor contract.
  private static void exerciseNativeTrade(Path path) throws Exception {
    RoleBindings bindings = RoleBindings.discover(java.nio.file.Files.readAllBytes(path));
    require(!bindings.issues.containsKey("ui.trade"), "unresolved native trade UI in " + path);
    String owner = bindings.nativeName(TARGET);
    byte[] raw = readClass(path, owner);
    byte[] repaired = IllegalObfuscatedMemberNameRepair.repair(owner, raw);
    require(raw != repaired, "native trade UI fixture did not exercise name repair");
    var trade = new TradeMarketMutationTransformer(true, null, owner);
    require(trade.isTargetEnabled(owner) && !trade.isTargetEnabled(owner + "$Other"), "trade routing changed");
    for (byte[] bytes : new byte[][] {raw, repaired}) {
      String market = priceReceiver(read(bytes)).name;
      exerciseTrade(trade, owner, bytes, market);
      System.out.println("OK " + path + " trade " + owner + "." + market + " repaired=" + (bytes == repaired));
    }
    exerciseTrade(trade, owner, shiftLocals(raw), priceReceiver(read(raw)).name);
  }

  private static byte[] shiftLocals(byte[] original) {
    ClassNode node = new ClassNode();
    new ClassReader(original).accept(node, ClassReader.EXPAND_FRAMES);
    MethodNode method = method(node, "confirmTransaction", "()V");
    for (AbstractInsnNode instruction : method.instructions) {
      if (instruction instanceof VarInsnNode local && local.var > 0) local.var++;
      if (instruction instanceof FrameNode frame && frame.local.size() > 1) frame.local.add(1, Opcodes.TOP);
    }
    method.maxLocals++;
    return write(node);
  }

  private static byte[] exerciseTrade(TradeMarketMutationTransformer trade, String owner, byte[] original,
      String expectedMarketField) throws Exception {
    System.clearProperty(TradeMarketMutationTransformer.statusProperty());
    byte[] tradePatched = trade.transform(null, owner, null, null, original);
    require(tradePatched != null && "APPLIED".equals(System.getProperty(TradeMarketMutationTransformer.statusProperty())),
        "exact trade target was not patched: " + System.getProperty(TradeMarketMutationTransformer.statusProperty()));
    inspectTrade(tradePatched, expectedMarketField);
    verify(tradePatched);
    require(trade.transform(null, owner, null, null, tradePatched) == null,
        "trade idempotent reprocessing changed bytes");
    require("ALREADY_APPLIED".equals(System.getProperty(TradeMarketMutationTransformer.statusProperty())),
        "trade idempotence status changed");
    assertOrphanHooksRejected(tradePatched);
    assertRejected(skipPriceUpdate(tradePatched), "trade guard jumped past updatePriceMult");
    assertOverwrittenTransactionRejected(original, true);
    assertOverwrittenTransactionRejected(original, false);
    assertOverwrittenTransactionRejected(tradePatched, false);

    byte[] future = changeCallName(original, ECONOMY_API, "doubleStep", "()V", "futureDoubleStep");
    assertRejected(future, "changed trade step contract did not fail closed");
    for (byte[] bytes : new byte[][] {original, tradePatched}) {
      ClassNode split = read(bytes);
      split.fields.add(new FieldNode(0, "decoyMarket", MARKET_DESC, null, null));
      priceReceiver(split).name = "decoyMarket";
      assertRejected(write(split), "price update on a different market was accepted");
    }
    return tradePatched;
  }

  private static byte[] skipPriceUpdate(byte[] patched) throws Exception {
    ClassNode node = read(patched);
    MethodNode method = method(node, "confirmTransaction", "()V");
    MethodInsnNode price = uniqueCall(method, "com/fs/starfarer/campaign/econ/Market", "updatePriceMult", "()V");
    LabelNode afterPrice = new LabelNode();
    method.instructions.insert(price, afterPrice);
    method.instructions.insert(afterPrice, new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
    MethodInsnNode guard = uniqueCall(method, RUNTIME, GUARD, GUARD_DESC);
    ((JumpInsnNode) nextMeaningful(guard)).label = afterPrice;
    byte[] drift = write(node);
    verify(drift);
    return drift;
  }

  private static void assertOrphanHooksRejected(byte[] patched) throws Exception {
    ClassNode unmarked = read(patched);
    unmarked.fields.remove(field(unmarked, MARKER));
    byte[] both = write(unmarked);
    assertRejected(both, "both trade hooks without ownership marker were accepted");
    for (boolean prepareOnly : new boolean[] {true, false}) {
      ClassNode half = read(both);
      MethodNode method = method(half, "confirmTransaction", "()V");
      MethodInsnNode remove = prepareOnly ? uniqueCall(method, RUNTIME, GUARD, GUARD_DESC)
          : uniqueCall(method, RUNTIME, PREPARE, PREPARE_DESC);
      // Preserve the removed call's stack effect so either partial class remains verifiable.
      method.instructions.insertBefore(remove, new InsnNode(Opcodes.POP));
      if (prepareOnly) {
        method.instructions.insertBefore(remove, new InsnNode(Opcodes.POP2));
        method.instructions.insertBefore(remove, new InsnNode(Opcodes.ICONST_0));
      }
      method.instructions.remove(remove);
      byte[] orphan = write(half);
      verify(orphan);
      assertRejected(orphan, "orphan trade " + (prepareOnly ? "preparation" : "guard") + " was accepted");
    }
  }

  private static void assertOverwrittenTransactionRejected(byte[] bytes, boolean beforeReport) {
    ClassNode node = read(bytes);
    MethodNode method = method(node, "confirmTransaction", "()V");
    MethodInsnNode report = uniqueCall(method, "com/fs/starfarer/campaign/CampaignEngine",
        "reportPlayerMarketTransaction", "(Lcom/fs/starfarer/api/campaign/PlayerMarketTransaction;)V");
    VarInsnNode load = (VarInsnNode) previousMeaningful(report);
    AbstractInsnNode anchor = beforeReport ? load : report.getNext();
    method.instructions.insertBefore(anchor, new InsnNode(Opcodes.ACONST_NULL));
    method.instructions.insertBefore(anchor, new VarInsnNode(Opcodes.ASTORE, load.var));
    assertRejected(write(node), "transaction overwritten " + (beforeReport ? "before" : "after") + " report");
  }

  private static FieldInsnNode priceReceiver(ClassNode node) {
    MethodInsnNode price = uniqueCall(method(node, "confirmTransaction", "()V"),
        "com/fs/starfarer/campaign/econ/Market", "updatePriceMult", "()V");
    return (FieldInsnNode) previousMeaningful(price);
  }

  private static void exerciseVariant(byte[] original, String expectedMarketField) throws Exception {
    // Actual registration order for the shared class: trade first, then
    // detached Cargo. Their method surfaces are independent, but the later
    // transformer must consume and preserve the earlier post-state.
    TradeMarketMutationTransformer orderedTrade = new TradeMarketMutationTransformer(true, null);
    byte[] orderedTradeBytes = exerciseTrade(orderedTrade, TARGET, original, expectedMarketField);
    AoTDDetachedCargoContextTransformer cargo = new AoTDDetachedCargoContextTransformer(true, null);
    byte[] fullyPatched = cargo.transform(null, TARGET, null, null, orderedTradeBytes);
    require(fullyPatched != null, "Cargo transformer silently skipped the trade post-state");
    inspectTrade(fullyPatched, expectedMarketField);
    inspectCargo(fullyPatched);
    verify(fullyPatched);
    require(orderedTrade.transform(null, TARGET, null, null, fullyPatched) == null,
        "trade reprocessing changed the fully composed class");
    require(cargo.transform(null, TARGET, null, null, fullyPatched) == null,
        "Cargo reprocessing changed the fully composed class");
    for (byte[] state : new byte[][] {orderedTradeBytes, fullyPatched}) {
      String status = "starsector.prepatcher.campaignCargoNoGlobalEconomyStepPatch";
      for (byte[] corruptTrade : new byte[][] {
          changeCallName(state, RUNTIME, GUARD, GUARD_DESC, "foreignTradeGuard"), skipPriceUpdate(state)}) {
        System.clearProperty(status);
        require(cargo.transform(null, TARGET, null, null, corruptTrade) == null
            && "SKIPPED_STRUCTURAL".equals(System.getProperty(status)),
            "Cargo trusted a trade marker after guard or continuation drift");
      }
    }

    byte[] cargoFuture = changeFakeMarketLiteral(orderedTradeBytes);
    byte[] cargoFutureBefore = cargoFuture.clone();
    require(cargo.transform(null, TARGET, null, null, cargoFuture) == null,
        "changed Cargo surface patched after the trade post-state");
    require(Arrays.equals(cargoFuture, cargoFutureBefore),
        "failed later transformer mutated the earlier trade post-state");
    inspectTrade(cargoFuture, expectedMarketField);
  }

  private static void inspectTrade(byte[] bytes, String expectedMarketField) {
    ClassNode node = read(bytes);
    FieldNode marker = field(node, MARKER);
    require(marker != null && "StarsectorPrepatcher:trade-market-mutation-refresh-v2".equals(marker.value),
        "trade marker missing or stale");
    MethodNode method = method(node, "confirmTransaction", "()V");
    require(method.tryCatchBlocks.isEmpty(), "trade guard added an exception region");
    require(calls(method, RUNTIME, GUARD, GUARD_DESC) == 1,
        "trade boolean guard count mismatch");
    require(
        calls(method, RUNTIME, "applyTradeMarketMutationEconomyStep",
            "(L" + ECONOMY_API + ";" + "Lcom/fs/starfarer/api/campaign/econ/MarketAPI;"
                + "Lcom/fs/starfarer/api/campaign/PlayerMarketTransaction;)V") == 0,
        "obsolete void trade wrapper remains");
    require(calls(method, ECONOMY_API, "doubleStep", "()V") == 1,
        "original doubleStep fallback was removed or duplicated");
    require(calls(method, RUNTIME, PREPARE, PREPARE_DESC) == 1,
        "trade preparation barrier count mismatch");

    MethodInsnNode guard = uniqueCall(method, RUNTIME, GUARD, GUARD_DESC);
    AbstractInsnNode branchInsn = nextMeaningful(guard);
    require(branchInsn instanceof JumpInsnNode branch && branch.getOpcode() == Opcodes.IFNE,
        "trade guard does not branch around fallback");
    MethodInsnNode fallback = uniqueCall(method, ECONOMY_API, "doubleStep", "()V");
    AbstractInsnNode fallbackReceiver = previousMeaningful(fallback);
    AbstractInsnNode transaction = previousMeaningful(guard);
    AbstractInsnNode market = previousMeaningful(transaction);
    AbstractInsnNode owner = previousMeaningful(market);
    AbstractInsnNode guardEconomy = previousMeaningful(owner);
    require(
        market instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD && node.name.equals(field.owner)
            && expectedMarketField.equals(field.name) && MARKET_DESC.equals(field.desc),
        "trade guard does not use the selected market-field alias");
    require(fallbackReceiver instanceof VarInsnNode fallbackLoad && fallbackLoad.getOpcode() == Opcodes.ALOAD
        && guardEconomy instanceof VarInsnNode guardLoad && guardLoad.getOpcode() == Opcodes.ALOAD
        && fallbackLoad.var == guardLoad.var, "guard and fallback do not share the exact economy receiver");
    require(nextMeaningful(branchInsn) == fallbackReceiver
        && nextMeaningful(fallback) == nextMeaningful(((JumpInsnNode) branchInsn).label),
        "trade guard did not skip exactly the virtual fallback");

    MethodInsnNode twConfirm = uniqueCall(method, node.name, "twConfirm", "()V");
    MethodInsnNode report = uniqueCall(method, "com/fs/starfarer/campaign/CampaignEngine",
        "reportPlayerMarketTransaction", "(Lcom/fs/starfarer/api/campaign/PlayerMarketTransaction;)V");
    require(transaction instanceof VarInsnNode guardLoad && guardLoad.getOpcode() == Opcodes.ALOAD
        && previousMeaningful(report) instanceof VarInsnNode reportLoad && guardLoad.var == reportLoad.var,
        "trade guard does not receive the reported transaction local");
    MethodInsnNode price = uniqueCall(method, "com/fs/starfarer/campaign/econ/Market", "updatePriceMult", "()V");
    require(
        indexOf(method, twConfirm) < indexOf(method, report) && indexOf(method, report) < indexOf(method, guard)
            && indexOf(method, guard) < indexOf(method, fallback) && indexOf(method, fallback) < indexOf(method, price),
        "trade semantic call order changed");

    MethodInsnNode prepare = uniqueCall(method, RUNTIME, PREPARE, PREPARE_DESC);
    AbstractInsnNode prepareMarket = previousMeaningful(prepare);
    require(
        prepareMarket instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD
            && node.name.equals(field.owner) && expectedMarketField.equals(field.name) && MARKET_DESC.equals(field.desc),
        "trade preparation does not use the selected market-field alias");
  }

  private static void inspectCargo(byte[] bytes) {
    ClassNode node = read(bytes);
    require(field(node, "spp$patched$aotdDetachedCargoContext") != null, "Cargo marker missing from composed class");
    int guards = 0;
    int fallbacks = 0;
    for (MethodNode method : node.methods) {
      guards += calls(method, RUNTIME, "shouldSkipVanillaCargoEconomyStep", CARGO_GUARD_DESC);
      fallbacks += calls(method, ECONOMY_API, "tripleStep", "()V");
    }
    require(guards == 1, "Cargo guard count changed in composed class");
    require(fallbacks == 1, "Cargo tripleStep fallback count changed in composed class");
  }

  private static void inspectRuntimeFailOpenBoundaries() throws Exception {
    String resource = "com/fs/starfarer/api/StarsectorPrepatcherUiEconomyRuntime.class";
    byte[] bytes;
    try (var input = TradeMarketMutationTransformerTest.class.getClassLoader().getResourceAsStream(resource)) {
      require(input != null, "missing runtime bridge class resource");
      bytes = input.readAllBytes();
    }
    ClassNode runtime = read(bytes);
    MethodNode trade = method(runtime, "shouldHandleTradeMarketMutationEconomyStep", GUARD_DESC);
    require(calls(trade, ECONOMY_API, "doubleStep", "()V") == 0,
        "runtime trade guard still owns the original doubleStep");
    requireThrowableCoveredCall(trade, "com/fs/starfarer/api/campaign/PlayerMarketTransaction", "getMarket",
        "()Lcom/fs/starfarer/api/campaign/econ/MarketAPI;");
    requireThrowableCoveredCall(trade, "com/fs/starfarer/api/StarsectorPrepatcherUiEconomyRuntime",
        "collectTransactionCommodityIds",
        "(Lcom/fs/starfarer/api/campaign/PlayerMarketTransaction;)[Ljava/lang/String;");
    requireThrowableCoveredCall(trade, "com/fs/starfarer/api/Global", "getSector",
        "()Lcom/fs/starfarer/api/campaign/SectorAPI;");
    requireThrowableCoveredCall(trade, "com/fs/starfarer/api/StarsectorPrepatcherUiEconomyRuntime",
        "containsMarketIdentity",
        "(Lcom/fs/starfarer/campaign/econ/reach/ReachEconomy;" + "Lcom/fs/starfarer/campaign/econ/Market;)Z");

    MethodNode shared =
        method(runtime, "shouldHandleVanillaUiMutationEconomyStep", "(Ljava/lang/Object;Ljava/lang/Object;)Z");
    requireThrowableCoveredCall(shared, "com/fs/starfarer/api/Global", "getSector",
        "()Lcom/fs/starfarer/api/campaign/SectorAPI;");
    requireThrowableCoveredCall(shared, "com/fs/starfarer/api/StarsectorPrepatcherUiEconomyRuntime",
        "containsMarketIdentity",
        "(Lcom/fs/starfarer/campaign/econ/reach/ReachEconomy;" + "Lcom/fs/starfarer/campaign/econ/Market;)Z");

    MethodNode marketOpen =
        method(runtime, "shouldHandleVanillaMarketOpenEconomyStep", "(Ljava/lang/Object;Ljava/lang/Object;)Z");
    requireThrowableCoveredCall(marketOpen, "com/fs/starfarer/api/Global", "getSector",
        "()Lcom/fs/starfarer/api/campaign/SectorAPI;");
    requireThrowableCoveredCall(marketOpen, "com/fs/starfarer/api/StarsectorPrepatcherUiEconomyRuntime",
        "containsMarketIdentity",
        "(Lcom/fs/starfarer/campaign/econ/reach/ReachEconomy;" + "Lcom/fs/starfarer/campaign/econ/Market;)Z");
  }

  private static void requireThrowableCoveredCall(MethodNode method, String owner, String name, String desc) {
    int found = 0;
    for (AbstractInsnNode instruction : method.instructions) {
      if (!(instruction instanceof MethodInsnNode call) || !owner.equals(call.owner) || !name.equals(call.name)
          || !desc.equals(call.desc)) {
        continue;
      }
      found++;
      int callIndex = indexOf(method, call);
      boolean covered = false;
      for (TryCatchBlockNode block : method.tryCatchBlocks) {
        if ("java/lang/Throwable".equals(block.type) && indexOf(method, block.start) <= callIndex
            && callIndex < indexOf(method, block.end)) {
          covered = true;
          break;
        }
      }
      require(covered, owner + "." + name + " is outside the Throwable fail-open boundary in " + method.name);
    }
    require(found > 0, "missing proof call " + owner + "." + name + " in " + method.name);
  }

  private static void assertFieldRejections(byte[] original, String marketField) {
    ClassNode missing = read(original);
    missing.fields.remove(field(missing, marketField));
    assertRejected(write(missing), "missing trade market field was accepted");

    ClassNode wrongType = read(original);
    field(wrongType, marketField).desc = "Ljava/lang/Object;";
    assertRejected(write(wrongType), "wrong trade market-field descriptor was accepted");

    ClassNode ambiguous = read(original);
    FieldNode market = field(ambiguous, marketField);
    ambiguous.fields
        .add(new FieldNode(Opcodes.ASM9, market.access, marketField, market.desc, market.signature, null));
    assertRejected(write(ambiguous), "ambiguous trade market-field aliases were accepted");
  }

  private static void assertRejected(byte[] bytes, String message) {
    byte[] before = bytes.clone();
    String owner = new ClassReader(bytes).getClassName();
    TradeMarketMutationTransformer transformer = new TradeMarketMutationTransformer(true, null, owner);
    System.clearProperty(TradeMarketMutationTransformer.statusProperty());
    require(transformer.transform(null, owner, null, null, bytes) == null, message);
    require(Arrays.equals(bytes, before), "rejected trade bytes were mutated");
    require("SKIPPED_STRUCTURAL".equals(System.getProperty(TradeMarketMutationTransformer.statusProperty())),
        "trade market-field rejection status is not SKIPPED_STRUCTURAL");
  }

  private static byte[] renameMarketField(byte[] bytes, String from, String to) {
    ClassNode node = read(bytes);
    FieldNode declaration = field(node, from);
    require(declaration != null, "missing field alias " + from);
    declaration.name = to;
    for (MethodNode method : node.methods) {
      for (AbstractInsnNode instruction : method.instructions) {
        if (instruction instanceof FieldInsnNode field && TARGET.equals(field.owner) && from.equals(field.name)) {
          field.name = to;
        }
      }
    }
    return write(node);
  }

  private static byte[] changeCallName(byte[] bytes, String owner, String name, String desc, String replacement) {
    ClassNode node = read(bytes);
    uniqueCall(method(node, "confirmTransaction", "()V"), owner, name, desc).name = replacement;
    return write(node);
  }

  private static byte[] changeFakeMarketLiteral(byte[] bytes) {
    ClassNode node = read(bytes);
    int changed = 0;
    for (MethodNode method : node.methods) {
      for (AbstractInsnNode instruction : method.instructions.toArray()) {
        if (instruction instanceof LdcInsnNode ldc && "fake_market".equals(ldc.cst)) {
          ldc.cst = "future_fake_market";
          changed++;
        }
      }
    }
    require(changed == 1, "fake_market fixture literal count changed: " + changed);
    return write(node);
  }

  private static byte[] readClass(Path jarPath, String internalName) throws Exception {
    try (JarFile jar = new JarFile(jarPath.toFile())) {
      var entry = jar.getJarEntry(internalName + ".class");
      require(entry != null, "missing " + internalName);
      try (var input = jar.getInputStream(entry)) {
        return input.readAllBytes();
      }
    }
  }

  private static void verify(byte[] bytes) throws Exception {
    ClassNode node = read(bytes);
    for (MethodNode method : node.methods) {
      if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) continue;
      new Analyzer<BasicValue>(new BasicVerifier()).analyze(node.name, method);
    }
  }

  private static ClassNode read(byte[] bytes) {
    ClassNode node = new ClassNode(Opcodes.ASM8);
    new ClassReader(bytes).accept(node, 0);
    return node;
  }

  private static byte[] write(ClassNode node) {
    ClassWriter writer = new ClassWriter(0);
    node.accept(writer);
    return writer.toByteArray();
  }

  private static MethodNode method(ClassNode node, String name, String desc) {
    for (MethodNode method : node.methods) {
      if (name.equals(method.name) && desc.equals(method.desc)) return method;
    }
    throw new AssertionError("missing method " + name + desc);
  }

  private static MethodInsnNode uniqueCall(MethodNode method, String owner, String name, String desc) {
    MethodInsnNode result = null;
    for (AbstractInsnNode instruction : method.instructions) {
      if (instruction instanceof MethodInsnNode call && owner.equals(call.owner) && name.equals(call.name)
          && desc.equals(call.desc)) {
        require(result == null, "duplicate call " + owner + "." + name);
        result = call;
      }
    }
    require(result != null, "missing call " + owner + "." + name);
    return result;
  }

  private static int calls(MethodNode method, String owner, String name, String desc) {
    int count = 0;
    for (AbstractInsnNode instruction : method.instructions) {
      if (instruction instanceof MethodInsnNode call && owner.equals(call.owner) && name.equals(call.name)
          && desc.equals(call.desc)) {
        count++;
      }
    }
    return count;
  }

  private static int indexOf(MethodNode method, AbstractInsnNode target) {
    return method.instructions.indexOf(target);
  }

  private static FieldNode field(ClassNode node, String name) {
    for (FieldNode field : node.fields) if (name.equals(field.name)) return field;
    return null;
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }
}
