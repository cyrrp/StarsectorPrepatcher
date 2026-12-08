package com.starsector.prepatcher.runtime;

import com.fs.starfarer.api.StarsectorPrepatcherHooks;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.campaign.econ.CommodityOnMarket;
import com.fs.starfarer.campaign.econ.Market;
import data.kaysaar.aotd.tot.compat.SchedulerBridge;
import data.kaysaar.aotd.tot.scripts.commoditydata.AoTDAvailableStat;
import data.kaysaar.aotd.tot.scripts.commoditydata.AoTDCommodityOnMarket;
import java.util.ArrayList;
import java.util.List;

import static com.starsector.prepatcher.runtime.CommodityTemporalAgentSmokeTest.*;

public final class AoTDCommodityTemporalSmokeTest {
  public static void main(String[] args) throws Exception {
    Object engine = new Object();
    long token = StarsectorPrepatcherHooks.beginCampaignEngineChange(engine);
    StarsectorPrepatcherHooks.completeCampaignEngineChange(engine, token);
    Market market = (Market) U.allocateInstance(Market.class);
    AoTDCommodityOnMarket commodity = commodity(AoTDCommodityOnMarket.class, market, "ore");
    commodity.data = new AoTDCommodityOnMarket.Data();
    AoTDAvailableStat stat = new AoTDAvailableStat();
    setVar(CommodityOnMarket.class, commodity, "available", MutableStatWithTempMods.class, stat);
    set(market, "commodities", new ArrayList<>(List.of(commodity)));
    Object state = tick(market, null);
    check(state, stat, 1, 1, 0); // Before handshake the original virtual loop owns delivery.
    if (SchedulerBridge.initialize() != SchedulerBridge.State.ACTIVE) throw new AssertionError("V11 handshake");
    stat.advances = 0;
    stat.days = 0f;
    for (int i = 0; i < 20; i++) state = tick(market, state);
    check(state, stat, 0, 0, 1);

    stat.setWork(true);
    for (int i = 0; i < 3; i++) state = tick(market, state);
    check(state, stat, 1, 3, 1);
    stat.clearDuringDelivery = true;
    state = tick(market, state);
    check(state, stat, 0, 4, 1);
    for (int i = 0; i < 20; i++) state = tick(market, state);
    check(state, stat, 0, 4, 1);

    // Rebuild with already-restored work, without a transition notification.
    stat.clearDuringDelivery = false;
    stat.work = true;
    set(market, "commodities", new ArrayList<>(List.of(commodity)));
    state = tick(market, state);
    check(state, stat, 1, 5, 2);
    stat.setWork(false);
    state = tick(market, state);
    check(state, stat, 0, 5, 2);
    stat.addTemporaryModFlat(0.5f, "base", "base", 1f);
    stat.setWork(true);
    state = tick(market, state);
    check(state, stat, 1, 6, 2);
    stat.setWork(false);
    state = tick(market, state);
    check(state, stat, 0, 7, 2);
    System.out.println("OK V11 idle, wake, active, clear within delivery, rebind, external clear");
  }

  private static Object tick(Market market, Object state) {
    return StarsectorPrepatcherHooks.advanceMarketCommodityTemporalState(market, state, 0.25f);
  }

  private static void check(Object state, AoTDAvailableStat stat, int active, int advances, int queries)
      throws Exception {
    if (state == null || activeSize(state) != active || stat.advances != advances || stat.days != advances * 0.25f
        || stat.queries != queries) {
      throw new AssertionError("active=" + (state == null ? "missing" : activeSize(state)) + " advances="
          + stat.advances + " days=" + stat.days + " bind queries=" + stat.queries);
    }
  }
}
