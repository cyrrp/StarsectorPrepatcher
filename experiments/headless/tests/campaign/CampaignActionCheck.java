package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.compat.CampaignDialogs;
import ConfigMenu.ConfigPlugin;
import Util.UI.UISlider;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.ui.*;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.ui.newui.O;
import com.fs.starfarer.ui.o0O0;
import data.campaign.interactions.RLS_StartupInteraction;
import data.utils.RLS_Utils;
import java.awt.Color;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;
import org.lazywizard.lazylib.JSONUtils.CommonDataJSONObject;

/** Real dialog callbacks with in-memory settings, one ship, and no UI traversal or game startup. */
public final class CampaignActionCheck {
  private static final Map<String, Object> memory = new HashMap<>();
  private static final MutableValue credits = new MutableValue(975);

  private static <T> T mock(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  private static void set(Object receiver, String name, Object value) throws Exception {
    var type = receiver instanceof Class<?> c ? c : receiver.getClass();
    var field = type.getDeclaredField(name);
    field.setAccessible(true);
    field.set(receiver, value);
  }

  private static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  private interface Action {
    void run() throws Exception;
  }

  private static void reject(Action action) throws Exception {
    try {
      action.run();
    } catch (IllegalStateException expected) {
      return;
    }
    throw new AssertionError("Unexpected action");
  }

  private static void setup() {
    Global.setSettings(mock(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getScreenScaleMult", "getFloat" -> 1f;
      case "getColor" -> Color.WHITE;
      case "getAllVariantIds" -> List.of();
      case "getBoolean" -> false;
      case "getInt" -> 0;
      default -> throw new AssertionError(m);
    }));
    var store = mock(MemoryAPI.class, (p, m, a) -> switch (m.getName()) {
      case "get" -> memory.get(a[0]);
      case "set" -> memory.put((String) a[0], a[1]);
      default -> throw new AssertionError(m);
    });
    var cargo = mock(CargoAPI.class, (p, m, a) -> {
      if (m.getName().equals("getCredits")) return credits;
      throw new AssertionError(m);
    });
    var ship = mock(FleetMemberAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getHullId" -> "lasher";
      case "hashCode" -> 1;
      case "isFighterWing" -> false;
      default -> throw new AssertionError(m);
    });
    var fleet = mock(CampaignFleetAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getCargo" -> cargo;
      case "getMembersWithFightersCopy" -> List.of(ship);
      default -> throw new AssertionError(m);
    });
    var economy = mock(EconomyAPI.class, (p, m, a) -> {
      if (!m.getName().equals("getCommoditySpec")) throw new AssertionError(m);
      return mock(CommoditySpecAPI.class, (q, n, b) -> a[0]);
    });
    Global.setSector(mock(SectorAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getMemory" -> store;
      case "getPlayerFleet" -> fleet;
      case "getCampaignUI" -> null;
      case "getEconomy" -> economy;
      case "getFaction" -> mock(FactionAPI.class, (q, n, b) -> a[0]);
      case "getPlayerFaction" -> mock(FactionAPI.class, (q, n, b) -> Color.WHITE);
      default -> throw new AssertionError(m);
    }));
  }

  private static o0O0 button(boolean checked) {
    var button = new o0O0(null, null);
    button.setEnabled(true);
    button.setChecked(checked);
    return button;
  }

  private static UISlider slider(int value) {
    var pos = mock(PositionAPI.class, (p, m, a) -> p);
    var label = mock(LabelAPI.class, (p, m, a) -> m.getName().equals("getPosition") ? pos : 0f);
    var panel = mock(CustomPanelAPI.class, (p, m, a) -> p);
    var tooltip = mock(TooltipMakerAPI.class, (p, m, a) -> m.getName().equals("addPara") ? label : null);
    return new UISlider(value, 0, 200, 1, 150, 30, panel, tooltip, "");
  }

  private static void trucking() throws Exception {
    var callbacks = new ArrayList<String>();
    var dialog = mock(InteractionDialogAPI.class, (p, m, a) -> switch (m.getName()) {
      case "isBeingDismissed2" -> callbacks.contains("dismiss");
      case "dismiss" -> {
        callbacks.add(m.getName());
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    var config = new ConfigPlugin();
    var apply = button(false);
    set(config, "applyButton", apply);
    set(config, "dialogAPI", dialog);
    set(config, "callbacks", mock(CustomVisualDialogDelegate.DialogCallbacks.class, (p, m, a) -> {
      check(memory.size() == 6);
      callbacks.add(m.getName());
      return null;
    }));
    set(config, "factionMap", new HashMap<>(Map.of(button(true), "a", button(false), "b")));
    set(config, "commodityMap", new HashMap<>(Map.of(button(false), "x", button(true), "y")));
    set(config, "rewardSlider", slider(125));
    set(config, "freightImpactSlider", slider(75));
    CampaignDialogs.truckingForm(dialog, config, apply);
    reject(() -> CampaignDialogs.APPLY_TRUCKING.selection().choose(null));
    apply.setEnabled(false);
    reject(() -> CampaignDialogs.APPLY_TRUCKING.selection().choose(dialog));
    check(memory.isEmpty() && callbacks.isEmpty());
    apply.setEnabled(true);
    CampaignDialogs.APPLY_TRUCKING.selection().choose(dialog);
    reject(() -> CampaignDialogs.APPLY_TRUCKING.selection().choose(dialog));
    check(callbacks.equals(List.of("dismissDialog", "dismiss")) && !apply.isChecked());
    check(memory.equals(Map.of("$ST_enabledFactionIDs", List.of("a"), "$ST_disabledFactionIDs", List.of("b"),
        "$ST_enabledCommoditiesIDs", List.of("y"), "$ST_disabledCommoditiesIDs", List.of("x"), "$ST_RewardScale", 1.25f,
        "$ST_FreightTradeImpactScale", .75f)));
  }

  private static void roguelite() throws Exception {
    var unlock = new CommonDataJSONObject("unused");
    var items = new JSONObject();
    for (String type : List.of("ships", "weapons", "fighters", "hullmods")) items.put(type, new JSONArray());
    unlock.put("unlocks", items).put("ShipCreditBudget", 100).put("EquipmentCreditBudget", 550).put("HullModOPBudget",
        1);
    var queue = new HashMap<String, Integer>();
    for (String key : List.of("ShipBudgetUpgrades", "EquipmentBudgetUpgrades", "HullModBudgetUpgrades")) {
      unlock.put(key, 1);
      queue.put(key, 0);
    }
    memory.put("$RLS_unlockValQueue", queue);
    set(RLS_Utils.class, "settings", Global.getSettings());
    set(RLS_Utils.class, "unlockFile", unlock);
    var plugin = new RLS_StartupInteraction();
    var options = new O(100, null, null, null);
    var leave = button(false);
    // Keep the text and data supplied by the actual mod. Do not initialize fonts or screen graphics.
    var build = mock(OptionPanelAPI.class, (p, m, a) -> {
      if (m.getName().equals("addOption") && "leave".equals(a[1]))
        set(options, "õÕØO00", Map.of(leave, new O.Oo((String) a[0], a[1], null, null)));
      if (m.getName().equals("addOptionConfirmation") && "leave".equals(a[0]))
        options.addOptionConfirmation(a[0], (String) a[1], (String) a[2], (String) a[3]);
      if (m.getName().equals("setEnabled") && "leave".equals(a[0])) leave.setEnabled((boolean) a[1]);
      return null;
    });
    var text = mock(TextPanelAPI.class, (p, m, a) -> null);
    boolean[] ready = {false}, closed = {false};
    var dialog = mock(InteractionDialogAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getOptionPanel" -> ready[0] ? options : build;
      case "getTextPanel" -> text;
      case "getPlugin" -> plugin;
      case "isBeingDismissed2" -> closed[0];
      case "dismiss" -> {
        check(!closed[0] && credits.get() == 975);
        closed[0] = true;
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    plugin.init(dialog);
    ready[0] = true;
    check(!closed[0] && credits.get() == 1525 && leave.isEnabled());
    leave.setEnabled(false);
    reject(() -> CampaignDialogs.CONFIRM_ROGUELITE.selection().choose(dialog));
    check(!closed[0] && credits.get() == 1525);
    leave.setEnabled(true);
    CampaignDialogs.CONFIRM_ROGUELITE.selection().choose(dialog);
    check(closed[0] && credits.get() == 975);
    reject(() -> CampaignDialogs.CONFIRM_ROGUELITE.selection().choose(dialog));
    check(credits.get() == 975);
  }

  public static void main(String[] args) throws Exception {
    for (int mask = 0; mask < 32; mask++) {
      boolean notice = CampaignMessage.notice((mask & 1) == 0 ? 1 : 2, (mask & 2) == 0, (mask & 4) != 0,
          (mask & 8) != 0 ? new Object() : null, (mask & 16) != 0 ? new Object() : null);
      check(notice == (mask == 0));
    }
    check(!CampaignEngine.hasInstance() && !CampaignFrame.current(null) && !CampaignEngine.hasInstance());
    check(CampaignCommands.factionButton(false).getName().equals("float_String$new"));
    check(CampaignCommands.factionButton(true).getName().equals("ÖôÓ000"));
    setup();
    trucking();
    roguelite();
    check(!CampaignEngine.hasInstance());
    System.out.println("PASS: inactive campaign, RC10 faction fields, Trucking settings, Roguelite temporary credits");
  }
}
