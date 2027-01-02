import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.util.Random;
import java.util.StringJoiner;
import java.util.LinkedHashSet;
import java.util.Set;
import com.fs.starfarer.campaign.econ.Economy;
import com.fs.starfarer.campaign.econ.Market;

/** Compare the same AoTD choices in isolated processes with and without demand acceleration. */
final class DemandCheck {
    private static final String EVENTS = "data.kaysaar.aotd.tot.events.";

    @SuppressWarnings("unchecked")
    static void run(PrintWriter out) throws Exception {
        // A search reads the RC10 registry once. Prove it describes the same
        // commodity instances in the same order on every market in this sector.
        var economy = Global.getSector().getEconomy();
        var ids = economy.getAllCommodityIds();
        for (var market : economy.getMarketsCopy()) {
            var goods = market.getAllCommodities();
            if (goods.size() != ids.size()) throw new AssertionError("Commodity count on " + market.getId());
            for (int i = 0; i < goods.size(); i++)
                if (goods.get(i) != market.getCommodityData(ids.get(i)))
                    throw new AssertionError("Commodity order on " + market.getId() + " at " + i);
        }
        var loader = Global.getSettings().getScriptClassLoader();
        var trade = loader.loadClass(EVENTS + "AoTDTradeDemandEvent");
        var contraband = loader.loadClass(EVENTS + "AoTDContrabandDemandEvent");
        var scope = loader.loadClass(trade.getName() + "$Scope");
        var random = trade.getDeclaredMethod("getRandom");
        random.setAccessible(true);
        var excluded = (Set<String>) loader.loadClass(EVENTS + "TradeVolatilitySettings")
                .getField("excludedCommodities").get(null);
        var original = new LinkedHashSet<>(excluded);
        var base = new Market("demand_probe", "Moving base", 3, (Economy) economy) {};
        base.setFactionId("independent");
        var available = trade.getMethod("canEvenFireEvent");
        var configure = trade.getMethod("configureEventBeforeFiringUp");
        var selected = trade.getMethod("createEventData");
        var ready = trade.getMethod("canFireAfterConfiguration");
        var execute = trade.getMethod("executeEvent");
        var eventId = trade.getMethod("getUniqueEventTypeID");

        for (var type : new Class<?>[]{trade, contraband}) {
            var constructor = type.getConstructor(scope);
            for (var area : scope.getEnumConstants()) {
                var path = type.getSimpleName() + "." + ((Enum<?>) area).name();
                boolean vetoTested = false;
                for (int i = 1; i <= 12; i++) {
                    var event = constructor.newInstance(area);
                    ExecutionProbe.watch(event, path);
                    var rng = (Random) random.invoke(event);
                    long seed = i * 74939173L;
                    rng.setSeed(seed);
                    if (i == 1) {
                        economy.addMarket(base, false);
                        try {
                            excluded.addAll(ids);
                            if ((boolean) available.invoke(event)) throw new AssertionError("Excluded order accepted");
                        } finally {
                            excluded.retainAll(original);
                            economy.removeMarket(base);
                        }
                    }
                    boolean possible = (boolean) available.invoke(event);
                    if (possible) configure.invoke(event);
                    var target = selected.invoke(event);
                    boolean accepted = (boolean) ready.invoke(event);
                    if (accepted) {
                        if (!vetoTested) {
                            ExecutionProbe.watch(event, path + ".late");
                            lateVeto(trade, event, target, ready);
                            ExecutionProbe.watch(event, path);
                            vetoTested = true;
                        }
                        execute.invoke(event);
                        if ((boolean) ready.invoke(event)) {
                            throw new AssertionError("Active demand order accepted twice");
                        }
                    }
                    out.println("demand\t" + eventId.invoke(event) + "\t" + seed + "\t" + possible
                            + "\t" + accepted + "\t" + describe(target) + "\t" + rng.nextLong());
                }
                if (!vetoTested) throw new AssertionError("No target for " + type.getSimpleName() + " " + area);
            }
        }
        ExecutionProbe.watch(null, null);
    }

    private static String describe(Object target) throws Exception {
        if (target == null) return "-";
        var fields = new StringJoiner("\t");
        for (String name : new String[]{"commodityId", "factionId", "marketId", "percent",
                "durationMonths", "narrative", "contraband", "postAllocation"}) {
            fields.add(String.valueOf(target.getClass().getField(name).get(target)));
        }
        return fields.toString();
    }

    // Install the selected source on the very last commodity, then restore its original modifiers.
    private static void lateVeto(Class<?> trade, Object event, Object target, Method ready) throws Exception {
        var markets = Global.getSector().getEconomy().getMarketsCopy();
        var goods = markets.get(markets.size() - 1).getAllCommodities();
        var getData = trade.getDeclaredMethod("getData", CommodityOnMarketAPI.class);
        getData.setAccessible(true);
        var data = getData.invoke(null, goods.get(goods.size() - 1));
        var demand = data.getClass().getField("additionalDemand");
        var original = demand.get(data);
        var blocker = demand.getType().getConstructor().newInstance();
        var source = trade.getMethod("getSourceId", target.getClass()).invoke(null, target);
        blocker.getClass().getMethod("modifyFlatExact", String.class, int.class, String.class)
                .invoke(blocker, source, 1, "late veto");
        try {
            demand.set(data, blocker);
            if ((boolean) ready.invoke(event)) throw new AssertionError("Late source ignored");
        } finally {
            demand.set(data, original);
        }
        if (!(boolean) ready.invoke(event)) throw new AssertionError("Source removal ignored");
    }
}
