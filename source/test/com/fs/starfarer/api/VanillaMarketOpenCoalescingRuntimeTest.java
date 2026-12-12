package com.fs.starfarer.api;

import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.campaign.econ.CommodityOnMarket;
import com.fs.starfarer.campaign.econ.Market;
import com.fs.starfarer.campaign.econ.reach.CommodityMarketData;
import com.fs.starfarer.rpg.Person;

import java.lang.invoke.MethodHandles;
import java.util.AbstractList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercise one-shot Cargo consumption with a stock market and cold/warm commodity instances. */
public final class VanillaMarketOpenCoalescingRuntimeTest {
  private VanillaMarketOpenCoalescingRuntimeTest() {}

  public static void main(String[] args) throws Exception {
    UiEconomyFixtures.installSettingsStub();
    Object economy = new Object();
    Market market = UiEconomyFixtures.instance(Market.class);
    UiEconomyFixtures.set(market, "power", new MutableStatWithTempMods(5));
    UiEconomyFixtures.set(market, "admin", UiEconomyFixtures.instance(Person.class));
    CommodityOnMarket commodity = UiEconomyFixtures.instance(CommodityOnMarket.class);
    MethodHandles.privateLookupIn(CommodityOnMarket.class, MethodHandles.lookup())
        .findVarHandle(CommodityOnMarket.class, "available", MutableStatWithTempMods.class)
        .set(commodity, new MutableStatWithTempMods(4));
    AtomicInteger reads = new AtomicInteger();
    UiEconomyFixtures.set(market, "commodities", new AbstractList<CommodityOnMarket>() {
      @Override public int size() { return 1; }
      @Override public CommodityOnMarket get(int index) {
        reads.incrementAndGet();
        return commodity;
      }
    });
    var data = StarsectorPrepatcherEconomyRuntime.commodityMarketDataHandle();
    long fingerprint = StarsectorPrepatcherUiEconomyRuntime.vanillaMarketUiFingerprint(market);
    require(data.get(commodity) == null, "recording a token materialized global commodity data");
    reads.set(0);
    require(!skip(economy, market), "missing token coalesced");
    StarsectorPrepatcherUiEconomyRuntime.recordVanillaMarketOpenRefresh(new Object(), market, fingerprint);
    require(!skip(economy, market), "wrong economy coalesced");
    StarsectorPrepatcherUiEconomyRuntime.recordVanillaMarketOpenRefresh(economy, new Object(), fingerprint);
    require(!skip(economy, market), "wrong market coalesced");
    StarsectorPrepatcherUiEconomyRuntime.recordVanillaMarketOpenRefresh(economy, market, fingerprint);
    AtomicBoolean otherThreadConsumed = new AtomicBoolean(true);
    Thread thread = new Thread(() -> otherThreadConsumed.set(skip(economy, market)));
    thread.start();
    thread.join();
    require(!otherThreadConsumed.get() && !skip(economy, market), "cross-thread mismatch did not clear token");
    require(reads.get() == 0, "Cargo inspected commodities without a matching token");

    StarsectorPrepatcherUiEconomyRuntime.recordVanillaMarketOpenRefresh(economy, market, fingerprint);
    require(skip(economy, market) && !skip(economy, market), "matching token was not one-shot");
    require(reads.get() == 1 && data.get(commodity) == null, "Cargo materialized or reread cold data");
    StarsectorPrepatcherUiEconomyRuntime.recordVanillaMarketOpenRefresh(economy, market, fingerprint);
    commodity.setStockpile(2);
    require(!skip(economy, market), "changed local fingerprint coalesced");
    commodity.setStockpile(0);
    require(!skip(economy, market), "fingerprint mismatch did not consume token");
    StarsectorPrepatcherUiEconomyRuntime.recordVanillaMarketOpenRefresh(economy, market, fingerprint);
    data.set(commodity, UiEconomyFixtures.instance(CommodityMarketData.class));
    require(!skip(economy, market), "cold-to-warm transition coalesced");
    long warm = StarsectorPrepatcherUiEconomyRuntime.vanillaMarketUiFingerprint(market);
    StarsectorPrepatcherUiEconomyRuntime.recordVanillaMarketOpenRefresh(economy, market, warm);
    require(skip(economy, market), "unchanged warm data did not coalesce");
    StarsectorPrepatcherUiEconomyRuntime.recordVanillaMarketOpenRefresh(economy, market, warm);
    data.set(commodity, UiEconomyFixtures.instance(CommodityMarketData.class));
    require(!skip(economy, market), "replaced global data coalesced");

    System.out.println("OK vanilla-market-open coalescing one-shot/identity/fingerprint/thread and cold data");
  }

  private static boolean skip(Object economy, Market market) {
    return StarsectorPrepatcherUiEconomyRuntime.consumeVanillaMarketOpenRefresh(economy, market);
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }
}
