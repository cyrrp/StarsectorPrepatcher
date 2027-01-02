import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.events.CampaignEventPlugin;
import com.fs.starfarer.api.campaign.events.CampaignEventTarget;
import com.fs.starfarer.api.impl.campaign.events.RepTrackerEvent;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.ids.Terrain;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.impl.campaign.submarkets.OpenMarketPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceAutomaton;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2.SlipstreamSegment;
import com.fs.starfarer.api.util.IntervalUtil;
import com.fs.starfarer.campaign.econ.Economy;
import com.fs.starfarer.campaign.econ.Market;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.starsector.prepatcher.headless.core.CampaignRandom;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;

/** Run the same real sector once per JVM. Vary only the campaign agent and its switches. */
public final class SlowTicks {
    private static Object get(Object instance, String name) throws ReflectiveOperationException {
        var field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    // Move a sale at a later market into this faction's group. It must pay out on this pass
    // even after a nested call to the same tracker.
    private static void callbacks(PrintWriter out, Runnable sweep, boolean participation)
            throws ReflectiveOperationException {
        var sector = Global.getSector();
        // The first faction always sees the full list, so test a later one.
        var factions = sector.getAllFactions().stream()
                .filter(f -> !f.isPlayerFaction() && !f.isNeutralFaction()).skip(1).toList();
        var open = sector.getEconomy().getMarketsCopy().stream().map(m -> m.getSubmarket(Submarkets.SUBMARKET_OPEN))
                .filter(s -> s != null && s.getFaction() == s.getMarket().getFaction()).toList();
        var source = open.stream().filter(s -> factions.contains(s.getFaction())).findFirst().orElseThrow();
        var owner = source.getFaction();
        var target = open.stream().skip(open.indexOf(source) + 1)
                .filter(s -> s.getMarket().getSubmarketsCopy().stream().noneMatch(t -> t.getFaction() == owner))
                .findFirst().orElseThrow();
        var account = SharedData.getData().getPlayerActivityTracker().getPlayerTradeData(target);
        var trace = new StringBuilder();
        float sale = Global.getSettings().getFloat("economyPlayerTradeVolumeForRepChangeMax") + .125f;
        class Trade extends OpenMarketPlugin {
            int calls;
            @Override public boolean isBlackMarket() {
                trace.append('T');
                if (++calls == 1) {
                    trace.append('[');
                    sweep.run();
                    trace.append(']');
                    if (calls == 1) throw new AssertionError("Nested trade pass not reached");
                    target.setFaction(owner);
                    account.setAccumulatedPlayerTradeValueForPositive(sale);
                }
                return false;
            }
        }
        // Inherit participation for the trade-only case. A custom participation check disables grouping.
        var custom = participation ? new Trade() {
            @Override public boolean isParticipatesInEconomy() {
                trace.append('P');
                return trace.length() > 1; // Opt out only on the first faction.
            }
        } : new Trade();
        custom.init(source);
        var plugin = source.getClass().getDeclaredField("plugin");
        plugin.setAccessible(true);
        var original = source.getPlugin();
        var seller = target.getFaction();
        try {
            plugin.set(source, custom);
            sweep.run();
            if (custom.calls == 0 || !(account.getAccumulatedPlayerTradeValueForPositive() < sale))
                throw new AssertionError("Missing callback or payout: " + trace);
            out.println("callbacks " + source.getMarket().getId() + " " + target.getMarket().getId() + " " + trace);
        } finally {
            plugin.set(source, original);
            target.setFaction(seller);
        }
    }

    private static void streams(PrintWriter out) throws ReflectiveOperationException {
        var scope = CampaignRandom.class.getDeclaredField("current");
        var active = CampaignRandom.class.getDeclaredField("active");
        scope.setAccessible(true);
        active.setAccessible(true);
        var streams = (Map<?, ?>) active.get(scope.get(null));
        if (streams.isEmpty()) throw new AssertionError("Missing campaign streams");
        for (var entry : streams.entrySet()) {
            var stream = (SimulationRandomStream) entry.getValue();
            out.printf("rng %s %d %016x%n", entry.getKey(), stream.calls(), stream.digest());
        }
    }

    // RC10 can compile plugin source directly. Neither a jar nor a class resource is required.
    private static void scriptedMarket(CampaignEventPlugin event, Runnable sweep) throws Exception {
        var economy = (Economy) Global.getSector().getEconomy();
        var market = new Market("trade_probe", "Trade probe", 3, economy) {};
        market.setFactionId("independent");
        market.addSubmarket(Submarkets.SUBMARKET_OPEN);
        market.addSubmarket(Submarkets.SUBMARKET_STORAGE);
        for (var sub : market.getSubmarketsCopy()) {
            var plugin = sub.getSpecId().equals(Submarkets.SUBMARKET_OPEN) ? new OpenMarketPlugin() {
                @Override public boolean isParticipatesInEconomy() { return true; }
                @Override public boolean isBlackMarket() { return false; }
            } : new OpenMarketPlugin() {
                @Override public boolean isParticipatesInEconomy() { return false; }
            };
            plugin.init(sub);
            sub.setFaction(market.getFaction());
            var field = sub.getClass().getDeclaredField("plugin");
            field.setAccessible(true);
            field.set(sub, plugin);
        }
        economy.addMarket(market, false);
        try {
            var open = market.getSubmarket(Submarkets.SUBMARKET_OPEN);
            var account = SharedData.getData().getPlayerActivityTracker().getPlayerTradeData(open);
            float sale = Global.getSettings().getFloat("economyPlayerTradeVolumeForRepChangeMax") + .125f;
            account.setAccumulatedPlayerTradeValueForPositive(sale);
            ExecutionProbe.watchMarket(event, market, market.getFaction());
            sweep.run();
            if (!(account.getAccumulatedPlayerTradeValueForPositive() < sale))
                throw new AssertionError("Scripted sale did not pay out");

            // A later agent can change a plugin already classified by the first sweep.
            ExecutionProbe.watch(null, null);
            market.removeSubmarket(Submarkets.SUBMARKET_OPEN);
            var storage = market.getSubmarket(Submarkets.SUBMARKET_STORAGE);
            if (storage.getPlugin().isParticipatesInEconomy()) throw new AssertionError("Unexpected participant");
            ExecutionProbe.refresh(storage.getPlugin().getClass());
            if (!storage.getPlugin().isParticipatesInEconomy()) throw new AssertionError("Plugin did not change");
            var next = SharedData.getData().getPlayerActivityTracker().getPlayerTradeData(storage);
            next.setAccumulatedPlayerTradeValueForPositive(sale);
            sweep.run();
            if (!(next.getAccumulatedPlayerTradeValueForPositive() < sale))
                throw new AssertionError("Retransformed submarket did not pay out");
        } finally {
            ExecutionProbe.watch(null, null);
            economy.removeMarket(market);
        }
    }

    private static void reputation(PrintWriter out, CampaignSession session, boolean nex) throws Exception {
        var sector = Global.getSector();
        var event = sector.getPersistentData().get("nex_repTracker");
        for (int i = 0; i < 2 && event == null && session.snapshot().stop() == CampaignSession.Stop.READY; i++) {
            session.step();
            event = sector.getPersistentData().get("nex_repTracker");
        }
        if (nex != (event != null)) throw new AssertionError("Unexpected reputation tracker");
        if (!nex) {
            var stock = new RepTrackerEvent();
            stock.init("rep_tracker", new CampaignEventTarget(sector.getPlayerFleet()));
            stock.startEvent();
            event = stock;
        }
        var tracker = (CampaignEventPlugin) event;
        var timer = (IntervalUtil) get(event, "tracker");
        var accounts = SharedData.getData().getPlayerActivityTracker().getSubmarketTradeData();
        Runnable sweep = () -> {
            timer.advance(0);
            timer.forceIntervalElapsed();
            tracker.advance(0f);
        };
        for (int i = 0; i < 8; i++) {
            // Let the trigger create accounts first. Alternate trade, payout and idle sweeps.
            var recipients = new HashSet<String>();
            int n = 0;
            for (var account : accounts.values()) {
                var sub = account.getSubmarket();
                var f = sub.getMarket().getFaction();
                if (i == 1) {
                    account.setAccumulatedPlayerTradeValueForPositive(++n * 1.23456f);
                    account.setAccumulatedPlayerTradeValueForNegative(n * 3.45678f);
                } else if ((i == 2 || i == 4) && recipients.size() < 2 && !f.isPlayerFaction()
                        && !f.isNeutralFaction() && sub.getPlugin().isBlackMarket() == (i == 4)
                        && (i == 4 || sub.getFaction() == f) && recipients.add(f.getId())) {
                    if (i == 2) account.setAccumulatedPlayerTradeValueForPositive(153427.3f);
                    else account.setAccumulatedPlayerTradeValueForNegative(467861.4f);
                }
            }
            if ((i == 2 || i == 4) && recipients.isEmpty()) throw new AssertionError("No trade recipients");
            if (i == 5) scriptedMarket(tracker, sweep);
            else if (i < 6) sweep.run();
            else callbacks(out, sweep, i == 7);
            var rep = (Map<?, ?>) get(event, "repData");
            out.println("trade " + i);
            streams(out);
            for (var f : sector.getAllFactions()) {
                out.printf("%s %a%n", f.getId(), f.getRelationship("player"));
                if (rep.get(f.getId()) instanceof RepTrackerEvent.FactionTradeRepData entry)
                    out.printf("volume %a%n", entry.currVolumePerPoint);
            }
            for (var account : accounts.values()) {
                var sub = account.getSubmarket();
                out.printf("%s %s %s %a %a %a%n", sub.getMarket().getId(), sub.getSpecId(), sub.getFaction().getId(),
                        account.getAccumulatedPlayerTradeValueForPositive(),
                        account.getAccumulatedPlayerTradeValueForNegative(), account.getTracker().getIntervalDuration());
            }
        }
    }

    private static void storms(PrintWriter out) throws Exception {
        // Expose every possible 3x3 neighbourhood to the real RC10 update, including its edge cells.
        var outcomes = new HashSet<String>();
        for (int bits = 0; bits < 512; bits++) {
            var grid = new HyperspaceAutomaton(3, 3, 1f, 1f);
            var cells = grid.getCells();
            for (int i = 0; i < 9; i++) cells[i / 3][i % 3] = (bits >>> i) & 1;
            // Cross two generation boundaries so dying cells (2) and the copy loop run too.
            for (float dt : new float[]{.9f, .2f, .9f, .9f}) {
                grid.advance(dt);
                String state = Arrays.deepToString((int[][]) get(grid, "next"));
                outcomes.add(state);
                out.println(state);
            }
        }
        if (outcomes.size() < 2) throw new AssertionError("Storm grid never changed");
        var type = HyperspaceTerrainPlugin.class;
        var plugin = Global.getSector().getHyperspace().getTerrainCopy().stream().map(t -> t.getPlugin())
                .filter(p -> p.getClass() == type).map(type::cast).findFirst().orElseThrow();
        var cells = plugin.getActiveCells();
        var tracker = new CellStateTracker(0, 0, 1f, 1f);
        for (var row : cells) Arrays.fill(row, tracker);
        var clear = type.getDeclaredMethod("clearCellsNotNearPlayer", type);
        clear.setAccessible(true);
        clear.invoke(null, plugin);
        int cleared = 0;
        for (var row : cells) {
            for (var cell : row) {
                if (cell == null) cleared++;
                out.print(cell == null ? '.' : '#');
            }
            out.println();
        }
        if (cleared == 0) throw new AssertionError("No distant storm cells cleared");
    }

    private static void slipstream(PrintWriter out) throws ReflectiveOperationException {
        var flow = new SlipstreamTerrainPlugin2();
        var token = Global.getSector().getHyperspace().createToken(0f, 0f);
        flow.init(Terrain.SLIPSTREAM, token, new SlipstreamTerrainPlugin2.SlipstreamParams2());
        ExecutionProbe.watch(flow, "slipstream");
        // Cross section boundaries, with a coincident pair and a short final section.
        for (int i = 0; i < 45; i++) {
            var s = new SlipstreamSegment();
            int j = i == 31 ? i - 1 : i;
            s.loc.set(237f * j - 5000f, ((j * j + j) % 17 - 8) * 55f);
            s.width = 385f + 32f * (i % 7);
            flow.getSegments().add(s);
        }
        for (boolean dynamic : new boolean[]{false, true}) {
            flow.setDynamic(dynamic);
            if (dynamic) flow.getSegments().get(20).loc.y += 177.25f;
            flow.recompute(); // Includes RC10's updateBoundingBoxes.
            if (flow.getBounds().size() < 2) throw new AssertionError("Missing slipstream sections");
            out.println("flow " + dynamic + " " + token.getLocation() + " " + flow.getTotalLength());
            for (var s : flow.getSegments())
                out.println(s.index + " " + s.dir + " " + s.normal + " " + s.locB + " " + s.tx + " " + s.txe1
                        + " " + s.txe2 + " " + s.lengthToPrev + " " + s.lengthToNext + " " + s.totalLength);
            for (var b : flow.getBounds())
                out.println("bounds " + get(b, "convexHull") + " " + get(b, "box") + " " + get(b, "angle")
                        + " " + Arrays.toString((float[]) get(b, "rotatedBox")) + " " + get(b, "center")
                        + " " + get(b, "radius") + " " + b.pointNeedsDetailedCheck(token.getLocation()));
        }
    }

    public static void main(String[] args) {
        try {
            ExecutionProbe.install();
            var session = Sector.start(123456L);
            ExecutionProbe.reset();
            try (var out = new PrintWriter(Path.of("../output/state.txt").toFile())) {
                if (args[0].equals("aotd")) DemandCheck.run(out);
                reputation(out, session, !args[0].equals("core"));
                storms(out);
                slipstream(out);
                streams(out);
                if (out.checkError()) throw new AssertionError("Missing sector state");
                ExecutionProbe.report(args);
                HeadlessAgent.check();
            } finally {
                HeadlessAgent.finishCampaign();
            }
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
        System.exit(0);
    }
}
