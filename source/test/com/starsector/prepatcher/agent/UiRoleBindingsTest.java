package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.uieconomy.IndustryMarketMutationTransformer;
import com.starsector.prepatcher.agent.uieconomy.MarketOverviewMutationTransformer;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import com.starsector.prepatcher.agent.uieconomy.TradeMarketMutationTransformer;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.BasicVerifier;

import static com.starsector.prepatcher.agent.bytecode.Contract.requireMethod;
import static com.starsector.prepatcher.agent.bytecode.Queries.countCalls;

/** Run once per native game classpath. Exercise the same ordered stages as premain. */
public final class UiRoleBindingsTest {
  private static final String TRADE = TradeMarketMutationTransformer.TARGET;
  private static final String CARGO_STATUS = "starsector.prepatcher.campaignCargoNoGlobalEconomyStepPatch";
  private static final ClassLoader LOADER = UiRoleBindingsTest.class.getClassLoader();

  private UiRoleBindingsTest() {}

  public static void main(String[] args) throws Exception {
    require(args.length == 1 || args.length == 2, "Usage: UiRoleBindingsTest <all-enabled properties> [ExerelinCore.jar]");
    GameNamespace namespace = GameNamespace.current();
    for (String id : List.of("ui.trade", "ui.cargo", "ui.command", "ui.overview", "ui.commodity.legacy",
        "ui.commodity.v2", "industry.dialog", "industry.dismiss")) {
      require(namespace.available(id), "missing " + id);
    }
    Path path = Path.of(args[0]).toAbsolutePath();
    PrepatcherConfig config = PrepatcherConfig.load(path);
    checkCommodityApi(namespace);
    for (boolean repair : new boolean[]{false, true}) {
      var pipeline = PrepatcherAgent.createOrderedPipeline(config, new PrepatcherTransformer(config, LOADER),
          LOADER, path.getParent(), false, true, true, true, true, repair);
      for (String target : ReadOnlyUiEconomyStepTransformer.TARGET_CLASSES) {
        if (target.equals(ReadOnlyUiEconomyStepTransformer.NEX_MARKET_CMD)) {
          if (args.length == 1) continue;
          try (JarFile nex = new JarFile(args[1]);
              var input = nex.getInputStream(nex.getJarEntry(target + ".class"))) {
            exercise(pipeline, new ClassLoader(LOADER) {}, target, input.readAllBytes(),
                ReadOnlyUiEconomyStepTransformer.statusProperty(target));
          }
        } else {
          check(pipeline, namespace, target, ReadOnlyUiEconomyStepTransformer.statusProperty(target));
        }
      }
      check(pipeline, namespace, MarketOverviewMutationTransformer.TARGET,
          MarketOverviewMutationTransformer.statusProperty());
      check(pipeline, namespace, TRADE, TradeMarketMutationTransformer.statusProperty(), CARGO_STATUS);
      for (String industry : List.of(IndustryMarketMutationTransformer.INDUSTRY_DIALOG,
          IndustryMarketMutationTransformer.INDUSTRY_PANEL)) {
        check(pipeline, namespace, industry, IndustryMarketMutationTransformer.statusProperty(industry));
        String expected = industry.equals(IndustryMarketMutationTransformer.INDUSTRY_PANEL) ? "ready" : "awaiting-targets";
        require(expected.equals(System.getProperty(IndustryMarketMutationTransformer.groupStatusProperty())),
            "industry activated without both verified targets");
      }
      System.out.println("OK native UI roles, ordered pipeline, trade/Cargo, industry, idempotence, repair=" + repair);
    }
    checkDiscovery(namespace, config, path.getParent());
  }

  private static void checkCommodityApi(GameNamespace namespace) throws Exception {
    String runtime = "com/fs/starfarer/api/StarsectorPrepatcherUiEconomyRuntime.class";
    ClassNode node = new ClassNode();
    try (var input = LOADER.getResourceAsStream(runtime)) {
      new ClassReader(namespace.runtimePayload(input.readAllBytes())).accept(node, 0);
    }
    String api = "com/fs/starfarer/api/campaign/econ/";
    var method = requireMethod(node, "updateLocalCommodityVector", "(Lcom/fs/starfarer/campaign/econ/Market;)V");
    require(countCalls(method, Opcodes.INVOKEINTERFACE, api + "CommodityOnMarketAPI", "getCommodity",
        "()L" + api + "CommoditySpecAPI;") == 2, "commodity reads lost their stable API descriptor");
    require(countCalls(method, Opcodes.INVOKEINTERFACE, api + "CommoditySpecAPI", "isPrimary", "()Z") == 1,
        "primary test depends on an obfuscated concrete class");
  }

  private static void checkDiscovery(GameNamespace namespace, PrepatcherConfig config, Path root) throws Exception {
    var labels = new ArrayList<>(UiBindings.TYPES);
    labels.add(IndustryMarketMutationTransformer.INDUSTRY_DIALOG);
    labels.add("com/fs/starfarer/ui/public");
    Map<String, String> rename = new HashMap<>();
    for (String label : labels) rename.put(namespace.nativeName(label), "fixture/Component" + rename.size());
    Map<String, byte[]> fixture = new HashMap<>();
    for (String label : labels) {
      try (var input = LOADER.getResourceAsStream(namespace.nativeName(label) + ".class")) {
        fixture.put(label, remap(input.readAllBytes(), rename));
      }
    }
    RoleBindings renamed = discover(fixture);
    for (String label : labels) {
      require(renamed.nativeName(label).equals(rename.get(namespace.nativeName(label))),
          "unresolved renamed " + label + " " + renamed.issues);
    }
    var duplicate = new HashMap<>(fixture);
    String renamedTrade = renamed.nativeName(TRADE);
    duplicate.put("extra", remap(fixture.get(TRADE), Map.of(renamedTrade, TRADE)));
    RoleBindings ambiguous = discover(duplicate);
    for (String id : List.of("ui.trade", "ui.cargo")) {
      require(ambiguous.issues.getOrDefault(id, "").startsWith("AMBIGUOUS"), "canonical spelling won " + id);
    }

    var noTrade = new HashMap<>(fixture);
    noTrade.put(TRADE, remap(fixture.get(TRADE), Map.of(renamedTrade + ".twConfirm()V", "other")));
    discover(noTrade).publish();
    var cargo = PrepatcherAgent.createOrderedPipeline(config, new PrepatcherTransformer(config, LOADER),
        LOADER, root, false, true, true, true, true, false);
    System.clearProperty(TradeMarketMutationTransformer.statusProperty());
    check(cargo, namespace, TRADE, CARGO_STATUS);
    require(System.getProperty(TradeMarketMutationTransformer.statusProperty()) == null, "unresolved Trade was attempted");

    // Drop one prerequisite on each of three independent surfaces. The remaining trade stage must still commit.
    fixture.remove(TRADE + "$Oo");
    fixture.remove(ReadOnlyUiEconomyStepTransformer.COMMODITY_DETAIL_LEGACY);
    fixture.remove(IndustryMarketMutationTransformer.INDUSTRY_DIALOG);
    RoleBindings partial = discover(fixture);
    partial.publish();
    var readOnly = new ReadOnlyUiEconomyStepTransformer(true, true, true, LOADER);
    require(!readOnly.isTargetEnabled(ReadOnlyUiEconomyStepTransformer.COMMODITY_DETAIL_LEGACY)
        && readOnly.isTargetEnabled(ReadOnlyUiEconomyStepTransformer.COMMODITY_DETAIL_V2)
        && readOnly.isTargetEnabled(ReadOnlyUiEconomyStepTransformer.COMMAND_TAB)
        && readOnly.isTargetEnabled(ReadOnlyUiEconomyStepTransformer.MARKET_CMD), "read-only roles coupled");
    require(!new IndustryMarketMutationTransformer(true, LOADER)
        .isTargetEnabled(IndustryMarketMutationTransformer.INDUSTRY_PANEL), "orphan industry panel active");
    var pipeline = PrepatcherAgent.createOrderedPipeline(config, new PrepatcherTransformer(config, LOADER),
        LOADER, root, false, true, true, true, true, false);
    System.clearProperty(CARGO_STATUS);
    check(pipeline, namespace, TRADE, TradeMarketMutationTransformer.statusProperty());
    require(System.getProperty(CARGO_STATUS) == null, "unresolved Cargo was attempted");
    System.out.println("OK renamed UI bindings, ambiguity, partial availability, independent trade and Cargo");
  }

  private static byte[] remap(byte[] bytes, Map<String, String> rename) {
    ClassWriter writer = new ClassWriter(0);
    new ClassReader(bytes).accept(new ClassRemapper(writer, new SimpleRemapper(Opcodes.ASM9, rename)), 0);
    return writer.toByteArray();
  }

  private static RoleBindings discover(Map<String, byte[]> fixture) throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (JarOutputStream jar = new JarOutputStream(bytes)) {
      for (byte[] value : fixture.values()) {
        jar.putNextEntry(new JarEntry(new ClassReader(value).getClassName() + ".class"));
        jar.write(value);
        jar.closeEntry();
      }
    }
    return RoleBindings.discover(bytes.toByteArray());
  }

  private static void check(OrderedTransformerPipeline pipeline, GameNamespace namespace, String target,
      String... statuses) throws Exception {
    String name = namespace.nativeName(target);
    try (var input = LOADER.getResourceAsStream(name + ".class")) {
      require(input != null, "missing " + name);
      byte[] raw = input.readAllBytes();
      exercise(pipeline, LOADER, name, raw, statuses);
      byte[] repaired = IllegalObfuscatedMemberNameRepair.repair(name, raw);
      if (repaired != raw) exercise(pipeline, LOADER, name, repaired, statuses);
    }
  }

  private static void exercise(OrderedTransformerPipeline pipeline, ClassLoader loader, String name, byte[] raw,
      String... statuses) throws Exception {
    for (String status : statuses) System.clearProperty(status);
    byte[] result = pipeline.transform(loader, name, null, null, raw);
    require(result != null, "no transformation for " + name);
    if (IllegalObfuscatedMemberNameRepair.repair(name, raw) == raw) {
      require(IllegalObfuscatedMemberNameRepair.repair(name, result) == result, "lost name repair on " + name);
    }
    for (String status : statuses) require("APPLIED".equals(System.getProperty(status)), status + " not applied");
    ClassNode node = new ClassNode();
    new ClassReader(result).accept(node, 0);
    require(name.equals(node.name), "owner changed " + name);
    for (var m : node.methods) {
      if ((m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
        new Analyzer<>(new BasicVerifier()).analyze(name, m);
      }
    }
    require(pipeline.transform(loader, name, null, null, result) == null, "unexpected second rewrite " + name);
    for (String status : statuses) {
      require("ALREADY_APPLIED".equals(System.getProperty(status)), status + " lost postcondition");
    }
  }

  private static void require(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }
}
