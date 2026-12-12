package com.starsector.prepatcher.agent;

import java.util.List;
import java.util.function.Predicate;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Binds UI classes from the local game. The logical names below belong to the existing patch matchers. */
final class UiBindings {
  static final List<String> ANCHORS = List.of("twConfirm", "fake_market", "getCommandData",
      "recreateWithEconUpdate", "updateTextDescription", "updateFactionBasedValues");
  private static final String BASE = "com/fs/starfarer/";
  private static final String CAM = BASE + "campaign/";
  private static final String PANELS = CAM + "ui/marketinfo/";
  private static final String UI = BASE + "ui/";
  private static final String API = BASE + "api/campaign/";
  private static final String MARKET = "L" + API + "econ/MarketAPI;";
  private static final String COMMODITY = CAM + "econ/CommodityOnMarket";
  private static final String TRADE = CAM + "ui/o0OO";
  private static final String OUTPOST = CAM + "command/OutpostListPanel$Oo";
  private static final String TABS = BASE + "coreui/_$o";
  private static final String OVERVIEW = PANELS + "s";
  private static final String POLICY = PANELS + "oOo" + "O".repeat(253);
  private static final String COMMAND = CAM + "command/F";
  private static final String LEGACY = PANELS + "CommodityDetailDialog";
  private static final String V2 = PANELS + "cdd/CommodityDetailDialogV2";
  private static final String ACTION = "(Ljava/lang/Object;Ljava/lang/Object;)V";
  static final List<String> TYPES = List.of(TRADE, TRADE + "$Oo", OUTPOST, TABS, UI + "U", OVERVIEW, POLICY,
      PANELS + "o0o0", UI + "classnew", COMMAND, LEGACY, V2, UI + "newui/S", UI + "z", UI + "public$o");

  private UiBindings() {}

  static void discover(RoleBindings b) {
    TYPES.forEach(b::reserveClass);
    b.reserveField(OVERVIEW, "ooøO00", MARKET);
    b.group("ui.trade", () -> {
      ClassNode trade = find(b, "twConfirm", node -> has(node, "twConfirm", "()V")
          && node.methods.stream().anyMatch(m -> m.name.equals("confirmTransaction") && m.desc.equals("()V")
              && calls(m, node.name, "twConfirm") == 1
              && calls(m, CAM + "CampaignEngine", "reportPlayerMarketTransaction") == 1
              && calls(m, API + "econ/EconomyAPI", "doubleStep") == 1
              && calls(m, CAM + "econ/Market", "updatePriceMult") == 1));
      b.bindClass("ui.trade", TRADE, trade.name);
    });
    b.group("ui.cargo", () -> cargo(b));
    b.group("ui.command", () -> command(b));
    b.group("ui.overview", () -> overview(b));
    b.group("ui.commodity.legacy", () -> commodity(b, "ui.commodity.legacy", LEGACY, "updateTextDescription"));
    b.group("ui.commodity.v2", () -> commodity(b, "ui.commodity.v2", V2, "updateFactionBasedValues"));
  }

  private static void cargo(RoleBindings b) {
    ClassNode node = find(b, "fake_market", c -> c.methods.stream().anyMatch(UiBindings::cargoConstructor));
    Type[] args = Type.getArgumentTypes(one(node, UiBindings::cargoConstructor).desc);
    ClassNode mode = b.node(args[0].getInternalName());
    ClassNode listener = b.node(args[6].getInternalName());
    if (mode == null || (mode.access & Opcodes.ACC_ENUM) == 0 || !literal(mode, "CARGO") || !literal(mode, "LOOT")
        || !has(node, "getOutpostPanelParams", "()" + args[2].getDescriptor())
        || !tabs(b, args[5]) || !has(listener, "actionPerformed", ACTION)) {
      throw new IllegalStateException("Cargo constructor argument contracts");
    }
    b.bindClass("ui.cargo", TRADE, node.name);
    b.bindClass("ui.cargo", TRADE + "$Oo", mode.name);
    b.bindClass("ui.cargo", OUTPOST, args[2].getInternalName());
    b.bindClass("ui.cargo", TABS, args[5].getInternalName());
    b.bindClass("ui.cargo", UI + "U", listener.name);
  }

  private static boolean cargoConstructor(MethodNode m) {
    if (!constructor(m, 7) || calls(m, CAM + "econ/Market", "isPlanetConditionMarketOnly") != 1) return false;
    Type[] args = Type.getArgumentTypes(m.desc);
    return args[1].getInternalName().equals(API + "SectorEntityToken")
        && args[3].getInternalName().equals(CAM + "fleet/CargoData")
        && args[4].getInternalName().equals("java/lang/String");
  }

  private static void command(RoleBindings b) {
    Predicate<MethodNode> init = m -> constructor(m, 2) && m.desc.startsWith("(Ljava/lang/Object;")
        && calls(m, CAM + "CampaignUIPersistentData", "getCommandData") == 1;
    ClassNode node = find(b, "getCommandData", c -> has(c, "showFactionTab", "()V")
        && has(c, "showReportsTab", "()V") && c.methods.stream().anyMatch(init));
    Type tabs = Type.getArgumentTypes(one(node, init).desc)[1];
    if (!tabs(b, tabs)) throw new IllegalStateException("Command constructor tab controller");
    b.bindClass("ui.command", COMMAND, node.name);
    b.bindClass("ui.command", TABS, tabs.getInternalName());
  }

  private static boolean tabs(RoleBindings b, Type type) {
    ClassNode node = b.node(type.getInternalName());
    return has(node, "setCurrentTab", "(Ljava/lang/Object;)V") && has(node, "isCampaignUI", "()Z");
  }

  private static void commodity(RoleBindings b, String role, String logical, String feature) {
    Predicate<MethodNode> init = m -> constructor(m, 4) && m.desc.startsWith("(L" + COMMODITY + ";")
        && calls(m, COMMODITY, "getMarket") > 0;
    ClassNode node = find(b, feature, c -> has(c, "switchToCommodity", "(L" + COMMODITY + ";)V")
        && c.methods.stream().anyMatch(m -> m.name.equals(feature)) && c.methods.stream().anyMatch(init));
    Type[] args = Type.getArgumentTypes(one(node, init).desc);
    ClassNode core = b.node(args[1].getInternalName());
    ClassNode panel = b.node(args[2].getInternalName());
    if (core == null || !core.interfaces.contains(API + "CoreUIAPI") || panel == null
        || !panel.interfaces.contains(BASE + "api/ui/UIPanelAPI") || !core.interfaces.contains(args[3].getInternalName())) {
      throw new IllegalStateException("Commodity detail constructor UI arguments");
    }
    b.bindClass(role, logical, node.name);
    b.bindClass(role, UI + "newui/S", core.name);
    b.bindClass(role, UI + "z", panel.name);
    b.bindClass(role, UI + "public$o", args[3].getInternalName());
  }

  private static void overview(RoleBindings b) {
    Predicate<MethodNode> policyAction = m -> m.name.equals("actionPerformed") && m.desc.equals(ACTION)
        && calls(m, API + "econ/MarketAPI", "setFreePort") == 2
        && calls(m, API + "econ/MarketAPI", "setImmigrationClosed") == 2;
    ClassNode node = find(b, "recreateWithEconUpdate", c -> has(c, "recreateWithEconUpdate", "()V")
        && c.methods.stream().anyMatch(policyAction));
    MethodNode action = one(node, policyAction);
    MethodInsnNode policy = getter(action, "getFreePort");
    MethodInsnNode portrait = getter(action, "getPortrait");
    MethodInsnNode stockpile = getter(action, "getUseStockpiles");
    if (!policy.owner.equals(getter(action, "getClosed").owner)
        || !policy.owner.equals(getter(action, "getIncentivesToggle").owner)
        || !stockpile.owner.equals(PANELS + "ShippingPanel") || !policy.desc.equals(stockpile.desc)
        || !policy.desc.equals(portrait.desc) || calls(action, node.name, "recreateWithEconUpdate") != 5) {
      throw new IllegalStateException("Market policy button contracts");
    }
    String field = null;
    for (var insn : action.instructions) {
      if (insn instanceof FieldInsnNode f && f.getOpcode() == Opcodes.GETFIELD && node.name.equals(f.owner)
          && MARKET.equals(f.desc)) {
        if (field != null && !field.equals(f.name)) throw new IllegalStateException("Ambiguous market policy field");
        field = f.name;
      }
    }
    if (field == null) throw new IllegalStateException("No market policy field");
    b.bindClass("ui.overview", OVERVIEW, node.name);
    b.bindClass("ui.overview", POLICY, policy.owner);
    b.bindClass("ui.overview", PANELS + "o0o0", portrait.owner);
    b.bindClass("ui.overview", UI + "classnew", Type.getReturnType(policy.desc).getInternalName());
    b.bindField("ui.overview", OVERVIEW, "ooøO00", MARKET, field);
  }

  private static MethodInsnNode getter(MethodNode action, String name) {
    MethodInsnNode found = null;
    for (var insn : action.instructions) {
      if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL && call.name.equals(name)
          && call.desc.startsWith("()L")) {
        if (found != null) throw new IllegalStateException("Ambiguous " + name);
        found = call;
      }
    }
    if (found == null) throw new IllegalStateException("Missing " + name);
    return found;
  }

  private static ClassNode find(RoleBindings b, String anchor, Predicate<ClassNode> signature) {
    ClassNode found = null;
    for (String name : b.containing(anchor)) {
      ClassNode node = b.node(name);
      if (node == null || !signature.test(node)) continue;
      if (found != null) throw new IllegalStateException("AMBIGUOUS " + anchor);
      found = node;
    }
    if (found == null) throw new IllegalStateException("NO_MATCH " + anchor);
    return found;
  }

  private static MethodNode one(ClassNode node, Predicate<MethodNode> signature) {
    List<MethodNode> methods = node.methods.stream().filter(signature).toList();
    if (methods.size() != 1) throw new IllegalStateException("Expected one matching method in " + node.name);
    return methods.get(0);
  }

  private static boolean constructor(MethodNode method, int count) {
    if (!method.name.equals("<init>") || (method.access & Opcodes.ACC_PUBLIC) == 0
        || calls(method, API + "econ/EconomyAPI", "tripleStep") != 1) return false;
    Type[] args = Type.getArgumentTypes(method.desc);
    if (args.length != count) return false;
    for (Type arg : args) if (arg.getSort() != Type.OBJECT) return false;
    return true;
  }

  private static boolean literal(ClassNode node, String text) {
    for (MethodNode m : node.methods) {
      for (var insn : m.instructions) if (insn instanceof LdcInsnNode ldc && text.equals(ldc.cst)) return true;
    }
    return false;
  }

  private static boolean has(ClassNode node, String name, String desc) {
    return node != null && node.methods.stream().anyMatch(m -> m.name.equals(name) && m.desc.equals(desc));
  }

  private static int calls(MethodNode method, String owner, String name) {
    int count = 0;
    for (var insn : method.instructions) {
      if (insn instanceof MethodInsnNode call && name.equals(call.name) && owner.equals(call.owner)) count++;
    }
    return count;
  }
}
