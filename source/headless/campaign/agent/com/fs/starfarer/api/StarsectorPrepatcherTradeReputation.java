package com.fs.starfarer.api;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.impl.campaign.shared.PlayerActivityTracker;
import com.fs.starfarer.api.impl.campaign.shared.PlayerTradeDataForSubmarket;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import com.fs.starfarer.api.impl.campaign.submarkets.LocalResourcesSubmarketPlugin;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.impl.campaign.submarkets.BlackMarketPlugin;
import com.fs.starfarer.campaign.Faction;
import com.fs.starfarer.campaign.econ.Economy;
import com.fs.starfarer.campaign.econ.Market;
import com.fs.starfarer.campaign.econ.Submarket;
import com.starsector.prepatcher.agent.economy.SubmarketMethods;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** A single RC10 or Nex trade reputation sweep, including the first lazy trade-data reads in RC10 order. */
public final class StarsectorPrepatcherTradeReputation {
  private static final ThreadLocal<StarsectorPrepatcherTradeReputation> ACTIVE = new ThreadLocal<>();
  private enum Participation { NEVER, ORDINARY, CUSTOM_TRADE, CUSTOM_PARTICIPATION }
  private static volatile Plugins plugins = new Plugins();
  private static final SubmarketMethods METHODS = new SubmarketMethods(() -> plugins = new Plugins());
  private static boolean watching;

  // Registered by the headless host after all premain transformers and before mod scripts load.
  public static synchronized void watch(Instrumentation inst) {
    if (!watching && StarsectorPrepatcherHooks.config.tradeReputationMarkets) {
      inst.addTransformer(METHODS, true);
      watching = true;
    }
  }

  private static final class Plugins extends ClassValue<Participation> {
    @Override protected Participation computeValue(Class<?> type) {
      try {
        Class<?> owner = type.getMethod("isParticipatesInEconomy").getDeclaringClass();
        if (METHODS.changed(owner)) return Participation.CUSTOM_PARTICIPATION;
        if (owner == StoragePlugin.class || owner == LocalResourcesSubmarketPlugin.class)
          return Participation.NEVER;
        Boolean participates = owner == BaseSubmarketPlugin.class ? Boolean.TRUE : METHODS.constant(owner, "isParticipatesInEconomy");
        if (Boolean.FALSE.equals(participates)) return Participation.NEVER;
        if (Boolean.TRUE.equals(participates)) {
          Class<?> trade = type.getMethod("isBlackMarket").getDeclaringClass();
          if (METHODS.changed(trade)) return Participation.CUSTOM_TRADE;
          return trade == BaseSubmarketPlugin.class || trade == BlackMarketPlugin.class
              || METHODS.constant(trade, "isBlackMarket") != null ? Participation.ORDINARY : Participation.CUSTOM_TRADE;
        }
      } catch (ReflectiveOperationException | SecurityException | LinkageError unknown) {
        // The entire sweep stays native if a participation check may change a different market.
      }
      return Participation.CUSTOM_PARTICIPATION;
    }
  }

  private final Plugins checks = plugins;
  private final StarsectorPrepatcherTradeReputation parent = ACTIVE.get();
  private final Object tracker;
  private IdentityHashMap<FactionAPI, List<MarketAPI>> groups;
  private final IdentityHashMap<FactionAPI, Boolean> recheck = new IdentityHashMap<>();
  private FactionAPI building;
  private boolean enabled;
  private FactionAPI requested;
  private EconomyAPI source;

  private StarsectorPrepatcherTradeReputation(Object tracker, Class<?> type) {
    this.tracker = tracker;
    enabled = tracker.getClass() == type;
    if (parent != null) parent.invalidate();
  }

  public static void begin(Object event, Class<?> type) {
    ACTIVE.set(new StarsectorPrepatcherTradeReputation(event, type));
  }

  public static void end() {
    var parent = ACTIVE.get().parent;
    if (parent == null) ACTIVE.remove();
    else ACTIVE.set(parent);
  }

  public static void checking(FactionAPI faction) { ACTIVE.get().requested = faction; }

  // Spending trade volume and awarding reputation can run arbitrary listeners.
  public static void payout() {
    var sweep = ACTIVE.get();
    if (sweep != null) sweep.invalidate();
  }

  private void invalidate() {
    requested = null;
    groups = null;
    building = null;
    recheck.clear();
  }

  // A subclass can change unrelated behavior such as immigration or travel.
  // Only the two reads on each receiver have to retain their RC10 semantics.
  private static boolean inherited(Class<?> type, Class<?> stock, String first, String second) {
    if (type == stock) return true;
    try {
      return type.getMethod(first).getDeclaringClass() == stock
          && type.getMethod(second).getDeclaringClass() == stock;
    } catch (ReflectiveOperationException | SecurityException | LinkageError unknown) {
      return false;
    }
  }

  private static final ClassValue<Boolean> MARKETS = new ClassValue<>() {
    @Override protected Boolean computeValue(Class<?> type) {
      return inherited(type, Market.class, "getSubmarketsCopy", "getFaction");
    }
  };

  // Overridden trade-volume getters can change ownership in the middle of a pass.
  private static boolean nativeAccounts() {
    var shared = SharedData.getData();
    if (shared.getClass() != SharedData.class) return false;
    var tracker = shared.getPlayerActivityTracker();
    if (tracker == null || tracker.getClass() != PlayerActivityTracker.class) return false;
    var accounts = tracker.getSubmarketTradeData();
    if (accounts == null || accounts.getClass() != java.util.LinkedHashMap.class) return false;
    for (var account : accounts.values())
      if (account == null || account.getClass() != PlayerTradeDataForSubmarket.class) return false;
    return true;
  }

  public static List<MarketAPI> markets(EconomyAPI economy, Object event, FactionAPI faction) {
    var sweep = ACTIVE.get();
    if (sweep == null || !sweep.enabled || sweep.checks != plugins) return economy.getMarketsCopy();
    if (sweep.source == null) {
      sweep.enabled = inherited(economy.getClass(), Economy.class, "getMarketsCopy", "getMarkets");
      sweep.source = economy;
    }
    if (!sweep.enabled || event != sweep.tracker || faction == null || faction.getClass() != Faction.class
        || faction != sweep.requested || economy != sweep.source) {
      sweep.invalidate();
      return economy.getMarketsCopy();
    }
    sweep.requested = null;
    if (sweep.recheck.containsKey(faction)) {
      sweep.invalidate();
      return economy.getMarketsCopy();
    }
    sweep.building = sweep.groups == null ? faction : null;
    if (sweep.building != null) {
      sweep.groups = new IdentityHashMap<>();
      return economy.getMarketsCopy();
    }
    return sweep.groups.getOrDefault(faction, List.of());
  }

  public static List<SubmarketAPI> submarkets(MarketAPI market) {
    var subs = market.getSubmarketsCopy();
    var sweep = ACTIVE.get();
    if (sweep != null && sweep.building != null && !sweep.index(market, subs)) {
      // A mod can mutate any other market between two visits. Keep the entire remaining sweep native.
      sweep.enabled = false;
      sweep.invalidate();
    }
    return subs;
  }

  private boolean index(MarketAPI market, List<SubmarketAPI> subs) {
    if (market.getClass() != Market.class && !MARKETS.get(market.getClass())) return false;
    for (var sub : subs) {
      if (sub == null || sub.getClass() != Submarket.class) return false;
      var plugin = sub.getPlugin();
      if (plugin == null) return false;
      Participation kind = checks.get(plugin.getClass());
      if (kind == Participation.NEVER) continue;
      if (kind == Participation.CUSTOM_PARTICIPATION) return false;
      // RC10's first participating submarket always reads SharedData next, even with zero trade.
      if (groups.isEmpty() && !nativeAccounts()) return false;
      FactionAPI owner = market.getFaction(), seller = sub.getFaction();
      if (owner == null || owner.getClass() != Faction.class || seller == null || seller.getClass() != Faction.class)
        return false;
      // The game may call isBlackMarket only on this owner's pass. Unfamiliar code may change
      // any subsequent market, so visit the whole list for that faction and rebuild afterwards.
      if (kind == Participation.CUSTOM_TRADE) {
        if (building == owner) {
          invalidate();
          return true;
        }
        recheck.put(owner, Boolean.TRUE);
      }
      add(owner, market);
      if (seller != owner) add(seller, market);
    }
    return true;
  }

  private void add(FactionAPI faction, MarketAPI market) {
    var list = groups.computeIfAbsent(faction, key -> new ArrayList<>());
    if (list.isEmpty() || list.get(list.size() - 1) != market) list.add(market);
  }
}
