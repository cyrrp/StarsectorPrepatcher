package com.starsector.prepatcher.agent.templates;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.StarsectorPrepatcherTradeDemand;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.campaign.econ.Market;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Only private helpers enter the mod. Compile-time names are rebound to the fork's own members. */
abstract class TradeDemandTemplate {
  static class ForkEconomy {}
  static class Scope { static Scope SECTOR, FACTION, MARKET; }
  static class Target { String commodityId, factionId, marketId; int percent; }
  static class Settings { static Set<String> excludedCommodities; static String excludedCommodityTag; }
  static abstract class Contraband extends TradeDemandTemplate {}
  static abstract class Available { abstract Data getSupplyDemandDataIfInitialized(); }
  static abstract class Commodity implements CommodityOnMarketAPI {
    abstract Available getAoTDAvailableStat();
  }
  static abstract class Extra extends MutableStat {
    Extra() { super(0f); }
    abstract List<String> getSources();
  }
  static class Spec { String calculationScript; }
  static class Specs { static LinkedHashMap<String,Spec> specs; }
  static class Base {}
  static class Exponential {}
  static abstract class Data {
    Spec ecSpec;
    Extra additionalDemand, additionalProduction;
    abstract int getTotalRawUnitsFromDemand();
    abstract int getTotalRawUnitsFromSupply();
  }

  abstract Scope getScope();
  abstract LinkedHashMap<String, ?> getOrders();
  abstract String getUniqueEventTypeID();
  abstract boolean isEligibleCommodity(String id);
  abstract int getCandidateDemandAmount(Data data, MarketAPI market, int percent);
  abstract String getSourceIdForEvent(String id, String faction, String market);
  static native boolean isEligibleMarket(MarketAPI market, String event);

  static class Candidate {
    String commodityId;
    double demand, supply;
    Set<String> factions;
    LinkedHashMap<String, MarketAPI> markets;
    Candidate(String id) {}
  }
  static abstract class Manager {
    static native Manager getInstance();
    abstract LinkedHashMap<String, ?> getEvents();
  }

  abstract List<Candidate> getCandidates(int percent);

  // Match these two consumers against the original fork. Neither method nor
  // its predicates is installed in the event.
  boolean singleMarket, sectorWide;

  private boolean matchesTarget(Target target) {
    for (Candidate candidate : getCandidates(target.percent)) {
      if (!candidate.commodityId.equals(target.commodityId)) continue;
      if (singleMarket) {
        MarketAPI market = candidate.markets.get(target.marketId);
        return market != null && market.getFactionId().equals(target.factionId);
      }
      return sectorWide || candidate.factions.contains(target.factionId);
    }
    return false;
  }

  private List<Candidate> filterOrders(int percent, LinkedHashMap<String, Candidate> items, Set<String> blocked) {
    List<Candidate> result = new java.util.ArrayList<>();
    for (Candidate candidate : items.values()) {
      if (singleMarket) {
        candidate.markets.keySet().removeIf(id -> blocked.contains(getSourceIdForEvent(candidate.commodityId, null, id)));
        if (!candidate.markets.isEmpty()) result.add(candidate);
        continue;
      }
      if (sectorWide) {
        if (blocked.contains(getSourceIdForEvent(candidate.commodityId, null, null))) continue;
      } else {
        candidate.factions.removeIf(id -> blocked.contains(getSourceIdForEvent(candidate.commodityId, id, null)));
      }
      if (!candidate.factions.isEmpty()) result.add(candidate);
    }
    return result;
  }

  private static boolean spp$standard(TradeDemandTemplate event) {
    boolean ordinary = event.getClass() == TradeDemandTemplate.class;
    if (!ordinary && event.getClass() != Contraband.class) return false;
    // The base calculator takes the demand multiplier from the registry, not data.ecSpec.
    var specs = Specs.specs;
    if (specs == null || specs.getClass() != LinkedHashMap.class) return false;
    for (var spec : specs.values()) if (spec == null || spec.getClass() != Spec.class) return false;
    if (ordinary) return true;
    for (var entry : Manager.getInstance().getEvents().values()) {
      if (entry instanceof Contraband && entry.getClass() != Contraband.class) return false;
    }
    return true;
  }

  // In RC10 these IDs are the very same SpecStore keys that Market.getAllCommodities
  // copies for each market. Resolve the whole market before testing the first item.
  private static String[] spp$ids(EconomyAPI economy) {
    Class<?> type = economy.getClass();
    if (type != ForkEconomy.class && type != com.fs.starfarer.campaign.econ.Economy.class)
      return null;
    return economy.getAllCommodityIds().toArray(new String[0]);
  }

  private static void spp$goods(Market market, String[] ids, CommodityOnMarketAPI[] goods) {
    for (int i = 0; i < ids.length; ++i) goods[i] = market.getCommodityData(ids[i]);
  }

  // Local to the original weighted draw. The candidate order and floating point additions
  // follow the stock nested iteration, including contributions from ineligible markets.
  private static List<Candidate> spp$weighted(TradeDemandTemplate event, int percent) {
    if (!spp$standard(event)) return event.getCandidates(percent);
    var blocked = new HashSet<>(event.getOrders().keySet());
    var economy = Global.getSector().getEconomy();
    var ids = spp$ids(economy);
    if (ids == null) return event.getCandidates(percent);
    // Preserve first-seen order even if the first market has no data for an earlier ID.
    // The slot belongs to a registry key. Fall back if a market returns an alias.
    var items = new java.util.ArrayList<Candidate>(ids.length);
    var indexed = new Candidate[ids.length];
    var excluded = new boolean[ids.length];
    var goods = new CommodityOnMarketAPI[ids.length];
    for (MarketAPI market : economy.getMarketsCopy()) {
      if (!StarsectorPrepatcherTradeDemand.stockMarket(market.getClass())) return event.getCandidates(percent);
      boolean hidden = market.isHidden();
      boolean checked = false, eligible = false;
      spp$goods((Market) market, ids, goods);
      for (int i = 0; i < goods.length; ++i) {
        var item = goods[i];
        if (!(item instanceof Commodity c)) continue;
        var stat = spp$available(c);
        if (stat == null) return event.getCandidates(percent);
        var data = stat.getSupplyDemandDataIfInitialized();
        if (data == null) continue;
        if (!spp$sources(data, blocked)) return event.getCandidates(percent);
        if (hidden) continue;
        String id = item.getId();
        if (!ids[i].equals(id)) return event.getCandidates(percent);
        if (excluded[i]) continue;
        var candidate = indexed[i];
        if (candidate == null) {
          if (!spp$eligible(event, id)) {
            excluded[i] = true;
            continue;
          }
          candidate = new Candidate(id);
          indexed[i] = candidate;
          items.add(candidate);
        }
        candidate.demand += Math.max(0, data.getTotalRawUnitsFromDemand());
        candidate.supply += Math.max(0, data.getTotalRawUnitsFromSupply());
        if (!checked) {
          eligible = isEligibleMarket(market, event.getUniqueEventTypeID());
          checked = true;
        }
        if (eligible && event.getCandidateDemandAmount(data, market, percent) > 0) {
          candidate.factions.add(market.getFactionId());
          candidate.markets.put(market.getId(), market);
        }
      }
    }
    var out = new java.util.ArrayList<Candidate>(items.size());
    var scope = event.getScope();
    for (Candidate candidate : items) {
      if (!blocked.isEmpty()) {
        String id = candidate.commodityId;
        if (scope == Scope.MARKET) {
          for (var it = candidate.markets.keySet().iterator(); it.hasNext();)
            if (blocked.contains(event.getSourceIdForEvent(id, null, it.next()))) it.remove();
        } else if (scope == Scope.FACTION) {
          for (var it = candidate.factions.iterator(); it.hasNext();)
            if (blocked.contains(event.getSourceIdForEvent(id, it.next(), null))) it.remove();
        } else if (blocked.contains(event.getSourceIdForEvent(id, null, null))) continue;
      }
      if (scope == Scope.MARKET ? !candidate.markets.isEmpty() : !candidate.factions.isEmpty()) out.add(candidate);
    }
    return out;
  }

  private static boolean spp$eligible(TradeDemandTemplate event, String id) {
    var spec = Global.getSettings().getCommoditySpec(id);
    return !(spec.getEconUnit() <= 0f) && event.isEligibleCommodity(id)
        && !Settings.excludedCommodities.contains(id) && !spec.hasTag(Settings.excludedCommodityTag);
  }

  private static Available spp$available(Commodity item) {
    if (item.getClass() != Commodity.class) return null;
    var stat = item.getAoTDAvailableStat();
    return stat != null && stat.getClass() == Available.class ? stat : null;
  }

  private static boolean spp$sources(Data data, Set<String> blocked) {
    if (data.getClass() != Data.class) return false;
    Extra demand = data.additionalDemand, supply = data.additionalProduction;
    if (demand == null || supply == null || demand.getClass() != Extra.class || supply.getClass() != Extra.class)
      return false;
    int n = StarsectorPrepatcherTradeDemand.sources(demand, supply);
    if (n < 0 || !spp$builtIn(data)) return false;
    if (n != 0) blocked.addAll(demand.getSources());
    return true;
  }

  private static boolean spp$builtIn(Data data) {
    var spec = data.ecSpec;
    return spec != null && spec.getClass() == Spec.class
        && (Base.class.getName().equals(spec.calculationScript) || Exponential.class.getName().equals(spec.calculationScript));
  }

  // During the two boolean queries we need a witness
  // and all source vetoes, even those on hidden markets encountered *after* that witness.
  private static int spp$possible(TradeDemandTemplate event, int percent, Target target) {
    if (!spp$standard(event)) return -1;
    Scope scope = event.getScope();
    var blocked = new HashSet<>(event.getOrders().keySet());
    String found = null;
    var economy = Global.getSector().getEconomy();
    var ids = spp$ids(economy);
    if (ids == null) return -1;
    var allowed = new byte[ids.length]; // Local to this search. The next order may change eligibility.
    var goods = new CommodityOnMarketAPI[ids.length];
    for (MarketAPI market : economy.getMarketsCopy()) {
      if (!StarsectorPrepatcherTradeDemand.stockMarket(market.getClass())) return -1;
      boolean hidden = market.isHidden();
      boolean checked = false, eligible = false;
      if (found != null && target != null && scope == Scope.MARKET && java.util.Objects.equals(target.marketId, market.getId()))
        return -1; // Duplicate IDs need the last entry of the original map.
      spp$goods((Market) market, ids, goods);
      for (int i = 0; i < goods.length; ++i) {
        var item = goods[i];
        if (!(item instanceof Commodity c)) continue;
        var stat = spp$available(c);
        if (stat == null) return -1;
        var data = stat.getSupplyDemandDataIfInitialized();
        if (data == null) continue;
        if (!spp$sources(data, blocked)) return -1;
        if (found != null || hidden) continue;
        String id = item.getId();
        if (target != null && (!id.equals(target.commodityId)
            || scope != Scope.SECTOR && !market.getFactionId().equals(target.factionId)
            || scope == Scope.MARKET && !java.util.Objects.equals(target.marketId, market.getId()))) continue;
        if (!ids[i].equals(id)) return -1;
        if (allowed[i] == 0) allowed[i] = (byte) (spp$eligible(event, id) ? 1 : -1);
        if (allowed[i] < 0) continue;
        if (!checked) {
          eligible = isEligibleMarket(market, event.getUniqueEventTypeID());
          checked = true;
        }
        if (!eligible || event.getCandidateDemandAmount(data, market, percent) <= 0) continue;
        String source = event.getSourceIdForEvent(id, scope == Scope.FACTION ? market.getFactionId() : null,
            scope == Scope.MARKET ? market.getId() : null);
        if (!blocked.contains(source)) found = source;
      }
    }
    if (found == null) return 0;
    if (!blocked.contains(found)) return 1;
    // A configured target has exactly one source. Otherwise there could be another valid choice.
    return target == null ? -1 : 0;
  }
}
