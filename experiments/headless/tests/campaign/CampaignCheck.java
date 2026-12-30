package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.StarsectorPrepatcherHooks;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.starsector.prepatcher.headless.core.CampaignSession.Action;
import com.starsector.prepatcher.headless.core.CampaignSession.Command;
import com.starsector.prepatcher.headless.compat.CampaignDialogs;
import com.starsector.prepatcher.headless.core.CampaignSession.Stop;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.ui.newui.O;
import com.starsector.prepatcher.agent.PrepatcherConfig;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** No game entry point or advance. Exercise the real scheduler and an empty sector proxy. */
public final class CampaignCheck {
  private static void tick() {
    StarsectorPrepatcherHooks.beginMarketSchedulerTick();
    StarsectorPrepatcherHooks.endMarketSchedulerTick();
  }

  private static void reject(Runnable test) {
    try {
      test.run();
      throw new AssertionError("Invalid group accepted");
    } catch (IllegalStateException expected) {
      System.out.println("Rejected " + expected.getMessage());
    }
  }

  private static Object newEngine() {
    Object engine = new Object();
    long transition = StarsectorPrepatcherHooks.beginCampaignEngineChange(engine);
    StarsectorPrepatcherHooks.completeCampaignEngineChange(engine, transition);
    return engine;
  }

  private static long batches() throws Exception {
    var metrics = Class.forName("com.fs.starfarer.api.StarsectorPrepatcherMetrics");
    var field = metrics.getDeclaredField("MARKET_SCHEDULER_RENDER_BATCHES");
    field.setAccessible(true);
    return ((Number) field.get(null)).longValue();
  }

  private static ButtonAPI button(String label, boolean enabled) {
    return (ButtonAPI) Proxy.newProxyInstance(CampaignCheck.class.getClassLoader(), new Class<?>[]{ButtonAPI.class},
        (obj, method, args) -> switch (method.getName()) {
          case "getText" -> label;
          case "isEnabled" -> enabled;
          default -> throw new AssertionError(method);
        });
  }

  private static void commands() {
    List<Command> commands = List.of(Action.CONFIRM_FACTION, Action.CANCEL_FACTION, Action.CONFIRM_MESSAGE,
        Action.CANCEL_MESSAGE, CampaignDialogs.APPLY_TRUCKING, CampaignDialogs.CONFIRM_ROGUELITE, Action.RESUME);
    if (!commands.stream().map(Command::id).toList().equals(List.of("confirm-faction", "cancel-faction",
        "confirm-message", "cancel-message", "apply-trucking", "confirm-roguelite-start", "resume")))
      throw new AssertionError("Campaign CLI changed");
    for (Command action : commands) {
      if (CampaignDialogs.parse(action.id()) != action) throw new AssertionError(action);
      for (Stop stop : Stop.values())
        for (String dialog : new String[]{null, "CONFIRM", "FACTION_CONFIG", "MESSAGE_WITH_ACTION"}) {
          boolean allowed = switch (stop) {
            case PAUSE -> action == Action.RESUME && dialog == null;
            case DIALOG ->
              (action == Action.CONFIRM_FACTION || action == Action.CANCEL_FACTION) && "FACTION_CONFIG".equals(dialog)
                  || (action == Action.CONFIRM_MESSAGE || action == Action.CANCEL_MESSAGE)
                      && "MESSAGE_WITH_ACTION".equals(dialog);
            default -> false;
          };
          if (action.accepts(stop, dialog, null) != allowed)
            throw new AssertionError(action + " " + stop + " " + dialog);
          if (action.accepts(stop, "INTERACTION",
              "ConfigMenu.ConfigIDP") != (stop == Stop.DIALOG && action == CampaignDialogs.APPLY_TRUCKING))
            throw new AssertionError(action);
          if (action.accepts(stop, "INTERACTION",
              "data.campaign.interactions.RLS_StartupInteraction") != (stop == Stop.DIALOG
                  && action == CampaignDialogs.CONFIRM_ROGUELITE))
            throw new AssertionError(action);
          if (action.accepts(stop, "INTERACTION", "another.plugin")
              || action.accepts(stop, dialog, "ConfigMenu.ConfigIDP")
              || action.accepts(stop, dialog, "data.campaign.interactions.RLS_StartupInteraction"))
            throw new AssertionError(action);
        }
    }
    try {
      CampaignDialogs.parse("unknown");
      throw new AssertionError("Invalid decision accepted");
    } catch (IllegalArgumentException expected) {
      // Reject unknown actions before generating the campaign.
    }
    var yes = button("Confirm [C]", true);
    var no = button("Cancel", true);
    CampaignCommands.choice(List.of(yes, no), yes, true);
    CampaignCommands.choice(List.of(yes, no), no, false);
    reject(() -> CampaignCommands.choice(List.of(yes), no, false));
    reject(() -> CampaignCommands.choice(List.of(yes, yes), yes, true));
    reject(() -> CampaignCommands.choice(List.of(yes), button("Confirm [C]", true), true));
    var disabled = button("Confirm", false);
    reject(() -> CampaignCommands.choice(List.of(disabled), disabled, true));
    var option = new O.Oo("Leave", "leave", null, null);
    reject(() -> CampaignCommands.confirmable(Map.of(yes, option), "leave"));
    option.ø00000 = "Confirm";
    if (CampaignCommands.confirmable(Map.of(yes, option), "leave") != option) throw new AssertionError();
    reject(() -> CampaignCommands.confirmable(Map.of(disabled, option), "leave"));
    reject(() -> CampaignCommands.confirmable(Map.of(yes, option), "other"));
    option.ö00000 = true;
    reject(() -> CampaignCommands.confirmable(Map.of(yes, option), "leave"));
  }

  private static void phases() throws Exception {
    var type = Class.forName("com.fs.starfarer.api.StarsectorPrepatcherMarketScheduler");
    var method = type.getDeclaredMethod("stableMarketPhaseHash", MarketAPI.class);
    method.setAccessible(true);
    for (String id : new String[]{null, "", "jangala", "volturn", "broken"}) {
      for (int repeat = 0; repeat < 32; repeat++) {
        var market = Proxy.newProxyInstance(CampaignCheck.class.getClassLoader(), new Class<?>[]{MarketAPI.class},
            (obj, call, params) -> {
              if (!call.getName().equals("getId")) throw new AssertionError(call);
              if ("broken".equals(id)) throw new IllegalStateException("test");
              return id;
            });
        int expected = Boolean.getBoolean("worldStreams") ? 0 : System.identityHashCode(market);
        if (id != null && !"broken".equals(id)) expected = 31 * expected + id.hashCode();
        if ((int) method.invoke(null, market) != (expected ^ (expected >>> 16)))
          throw new AssertionError("Unexpected scheduler phase " + id);
      }
    }
  }

  public static void main(String[] args) throws Exception {
    commands();
    phases();
    var config = StarsectorPrepatcherHooks.class.getDeclaredField("config");
    config.setAccessible(true);
    config.set(null, PrepatcherConfig.load(Path.of(args[0])));
    for (int i = 1; i <= 1024; i *= 2) StarsectorPrepatcherHooks.registerMarketSchedulerComponent(i);
    var sector = Proxy.newProxyInstance(CampaignCheck.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
        (obj, method, parameters) -> switch (method.getName()) {
          case "getCurrentLocation", "getCampaignUI" -> null;
          default -> throw new AssertionError(method);
        });
    Global.setSector((SectorAPI) sector);
    Object first = newEngine();
    long start = batches();
    tick(); // Generation opened a startup batch. The claim must close it once.
    reject(() -> StarsectorPrepatcherHooks.claimCampaignMarketGroups(new Object()));
    long token = StarsectorPrepatcherHooks.claimCampaignMarketGroups(first);
    if (batches() != start + 1) throw new AssertionError("Startup batch");
    reject(() -> StarsectorPrepatcherHooks.claimCampaignMarketGroups(first));
    Runnable one = () -> StarsectorPrepatcherHooks.runCampaignMarketGroup(token, 1, CampaignCheck::tick);
    var thrown = new AtomicReference<Throwable>();
    var worker = Thread.ofPlatform().unstarted(() -> reject(one));
    worker.setUncaughtExceptionHandler((thread, error) -> thrown.set(error));
    worker.start();
    worker.join();
    if (thrown.get() != null) throw new AssertionError(thrown.get());
    one.run();
    StarsectorPrepatcherHooks.runCampaignMarketGroup(token, 1, () -> {
      reject(one);
      tick();
      StarsectorPrepatcherHooks.marketSchedulerFastForwardIterationChanged(false);
    });
    if (batches() != start + 3) throw new AssertionError("Unexpected group count");
    reject(() -> StarsectorPrepatcherHooks.runCampaignMarketGroup(token, 2, CampaignCheck::tick));
    reject(one); // A partially run group cannot be retried.
    Object second = newEngine();
    var markets = new CampaignMarkets(second);
    reject(one); // A token from the previous sector is no longer valid.
    for (int i = 1; i <= 600; i++) markets.advance(i, CampaignCheck::tick);
    System.out.println("PASS " + markets);
    tick();
    reject(() -> markets.check(600));
    Object third = newEngine();
    var nested = new CampaignMarkets(third);
    try {
      nested.advance(1, () -> {
        StarsectorPrepatcherHooks.beginMarketSchedulerTick();
        tick();
        StarsectorPrepatcherHooks.endMarketSchedulerTick();
      });
      throw new AssertionError("Nested simulation tick accepted");
    } catch (IllegalStateException expected) {
      if (!expected.getMessage().contains("nested=1")) throw expected;
    }
    java.lang.ref.Reference.reachabilityFence(third);
    java.lang.ref.Reference.reachabilityFence(first);
    java.lang.ref.Reference.reachabilityFence(second);
  }
}
