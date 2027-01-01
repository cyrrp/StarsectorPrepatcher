import static com.fs.starfarer.api.input.InputEventType.*;

import com.fs.starfarer.api.input.InputEventType;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.title.TitleScreenState;
import com.starsector.prepatcher.headless.core.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.lwjgl.input.Keyboard;

/** Play the installed lessons twice, including the native Fleet Command deployment while paused. */
public final class TutorialCheck {
  private record Result(MissionSelection choice, int tick, long missionRng, int clouds) {}

  private static void send(CampaignInput input, InputEventType kind, int x, int y, int value)
      throws ReflectiveOperationException {
    input.pointer(x, y, false, true);
    input.add(kind, x, y, value, '\0', 0, 0, false, false, false, false);
  }

  private static Result run(MissionSelection selection) throws Exception {
    boolean fleet = selection.tutorial() == MissionSelection.Tutorial.COMMAND_TUTORIAL;
    try (var scope = StandaloneBattle.open(); var input = new CampaignInput(true)) {
      var mission = scope.mission(42, selection);
      var engine = CombatEngine.getInstance();
      engine.setStateToReturnTo(TitleScreenState.STATE_ID);
      var accepted = selection.withTutorialRoster(engine);
      var ui = new CampaignCombat(mission);
      if (ui.tutorial() == null || ui.opening()) throw new AssertionError("Missing RC10 tutorial");
      var pos = engine.getPlayerShip().getLocation();
      var view = engine.getViewport();
      view.set(pos.x - 512, pos.y - 384, 1024, 768);
      view.setViewMult(1f);
      var panel = new PanelCommands();
      var session = mission.start(true);
      var nebula = CombatBackground.nebula();
      // Compare the factory before the first deployment creates RC10's process-wide campaign UI data.
      long missionRng = CombatRandom.fingerprint();
      Object instruction = null;
      for (int i = 0; i < 185; ++i) {
        if (fleet) {
          if (i == 16 || i == 22 || i == 28) send(input, KEY_DOWN, 512, 384, Keyboard.KEY_RIGHT);
          if (i == 17 || i == 23 || i == 29) send(input, KEY_UP, 512, 384, Keyboard.KEY_RIGHT);
          if (i == 40) send(input, KEY_DOWN, 512, 384, Keyboard.KEY_G);
          if (i == 41) send(input, KEY_UP, 512, 384, Keyboard.KEY_G);
          if (i == 78) {
            if (!ui.dialog()) throw new AssertionError("Expected deployment dialog");
            instruction = ui.tutorial().getMessage();
            send(input, MOUSE_DOWN, 665, 189, 0);
          }
          if (i == 79) send(input, MOUSE_UP, 665, 189, 0);
          if (i == 89) send(input, MOUSE_DOWN, 560, 189, 0);
          if (i == 90) send(input, MOUSE_UP, 560, 189, 0);
        }
        var events = input.poll();
        ui.advance(events, 1f / CombatSession.TICKS_PER_SECOND);
        float physics = engine.getTotalElapsedTime(false);
        float wall = engine.getTotalElapsedTime(true);
        boolean paused = ui.paused();
        if (i != 0) ui.fly(session, events);
        if (i != 0 && paused && (physics != engine.getTotalElapsedTime(false) || wall >= engine.getTotalElapsedTime(true)))
          throw new AssertionError("Expected a paused world and advancing lesson");
        if (!ui.draw(panel).hasRemaining()) throw new AssertionError("Missing lesson UI");
      }
      if (ui.paused() == (selection.tutorial() == MissionSelection.Tutorial.COMBAT_TUTORIAL_2) || ui.map() != fleet || ui.dialog() || ui.tutorial().getMessage() == null)
        throw new AssertionError("Unexpected lesson state");
      if (fleet && (engine.getPlayerFleetManager().getDeployed().size() != 5
          || instruction == null || ui.tutorial().getMessage() == instruction))
        throw new AssertionError("Fleet Command failed to advance after deployment");
      return new Result(accepted, session.tick(), missionRng, nebula == null ? 0 : nebula.clouds().hashCode());
    }
  }

  public static void main(String[] args) throws Exception {
    ShipMaterials.select();
    GameResources.initialWindow(1024, 768);
    HeadlessAgent.loadMenu(Files.readAllLines(Path.of("../order.txt")));
    for (var tutorial : MissionSelection.Tutorial.values()) {
      var first = run(MissionSelection.tutorial(tutorial.name()));
      var second = run(MissionSelection.decode(first.choice().encode()));
      if (!first.equals(second)) throw new AssertionError("Changed lesson: " + first + " vs " + second);
      System.out.printf("PASS %s tick=%d missionRng=%016x%n", tutorial, first.tick(), first.missionRng());
    }
    HeadlessAgent.check();
    System.exit(0);
  }
}
