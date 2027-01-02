import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.events.CampaignEventTarget;
import com.fs.starfarer.api.impl.campaign.events.RepTrackerEvent;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceAutomaton;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin.CellStateTracker;
import com.fs.starfarer.api.util.IntervalUtil;
import com.starsector.prepatcher.headless.core.CampaignRandom;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;

/** Run the same real sector once per JVM. Only the lab agent changes between runs. */
public final class SlowTicks {
    private static Object get(Object instance, String name) throws ReflectiveOperationException {
        var field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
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
        var advance = event.getClass().getMethod("advance", float.class);
        var timer = (IntervalUtil) get(event, "tracker");
        var accounts = SharedData.getData().getPlayerActivityTracker().getSubmarketTradeData();
        for (int i = 0; i < 6; i++) {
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
            timer.advance(0);
            timer.forceIntervalElapsed();
            advance.invoke(event, 0f);
            var rep = (Map<?, ?>) get(event, "repData");
            out.println("trade " + i + " " + CampaignRandom.draws());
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
            grid.advance(.9f);
            String state = Arrays.deepToString((int[][]) get(grid, "next"));
            outcomes.add(state);
            out.println(state);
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

    public static void main(String[] args) {
        try {
            var session = Sector.start(123456L);
            try (var out = new PrintWriter(Path.of("../output/state.txt").toFile())) {
                if (args[0].equals("aotd")) DemandCheck.run(out);
                reputation(out, session, !args[0].equals("core"));
                storms(out);
                out.println("draws " + CampaignRandom.draws());
                if (out.checkError()) throw new AssertionError("Missing sector state");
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
