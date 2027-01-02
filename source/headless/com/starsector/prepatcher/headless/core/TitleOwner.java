package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.save.LoadGameDialog;
import com.fs.starfarer.campaign.save.OOoO;
import com.fs.starfarer.launcher.C;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.starfarer.title.ooOO;
import com.fs.state.AppDriver;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.lwjgl.util.vector.Vector2f;

/** The stock title screen, including its mission preview and new-game dialogs, belongs to the owner. */
public final class TitleOwner {
  public sealed interface Choice {}
  public record NewGame(OOoO character, TitleScreenState title) implements Choice {}
  public record Load(String slot) implements Choice {}
  public record Briefing(MissionSelection mission) implements Choice {}
  public enum Exit implements Choice { INSTANCE }

  private static final ScopedValue<TitleOwner> CURRENT = ScopedValue.newInstance();
  final TitleScreenState screen = new TitleScreenState();
  private final AtomicLong sequence;
  private final long before;
  private final Field accepted = TitleScreenState.class.getDeclaredField("nextMission");
  private final Method advance = Arrays.stream(TitleScreenState.class.getDeclaredMethods())
      .filter(m -> m.getName().equals("advance") && m.getParameterCount() == 2 && m.getParameterTypes()[0] == float.class)
      .findFirst().orElseThrow();
  private final Class<?> type = advance.getParameterTypes()[1];
  private final Method process = method("processInput", type, float.class);
  private final TitleProjection projection = new TitleProjection(screen);
  private final PanelCommands panel;
  private final PanelCommands overlay = new PanelCommands();
  private final Runnable onNewGame;
  private Choice pending;

  public void clearMenu(boolean campaign) throws ReflectiveOperationException {
    try {
      Global.getFocusManager().clear();
      if (campaign) method("onStateTransition", String.class).invoke(screen, "Campaign State");
    } finally {
      // The title demo also advances the source of salvage seeds.
      sequence.set(before);
    }
  }

  private static Method method(String name, Class<?>... types) throws ReflectiveOperationException {
    var method = TitleScreenState.class.getDeclaredMethod(name, types);
    method.setAccessible(true);
    return method;
  }

  public TitleOwner(PanelCommands panel, Runnable onNewGame) throws Exception {
    this.onNewGame = onNewGame;
    ScreenActions.TITLE.require(screen.getClass());
    this.panel = panel;
    var seeds = Misc.class.getDeclaredField("seedUniquifier");
    seeds.setAccessible(true);
    sequence = (AtomicLong) seeds.get(null);
    before = sequence.get();
    accepted.setAccessible(true);
    advance.setAccessible(true);
    var keys = Class.forName("com.fs.starfarer.title.Oo" + "O".repeat(254) + ".B");
    keys.getMethod("return").invoke(null);
    keys.getMethod("o00000").invoke(null);
    StarfarerSettings.class.getMethod("new", String.class, boolean.class).invoke(null, "renderVersionAndIdle", false);
    screen.init(AppDriver.getInstance().getSession());
    GameResources.activate(screen, GameState.TITLE);
    method("prepare").invoke(screen);
    screen.getFader().fadeIn();
  }

  /** A replay enters the same dialog directly, without revisiting earlier menus. */
  public void newGame() {
    screen.menuItemSelected(ooOO.o.o.ø00000);
  }

  public void resize(int width, int height) throws ReflectiveOperationException {
    GameResources.resize(screen, width, height);
  }

  public Vector2f center() {
    return projection.center;
  }

  public ByteBuffer draw() throws ReflectiveOperationException {
    projection.prepare();
    return panel.capture(() -> {
      panel.prepend(overlay);
      projection.render(screen.getFader().getBrightness());
    });
  }

  Choice step(List<InputEventAPI> events, float dt) throws ReflectiveOperationException {
    return ScopedValue.where(CURRENT, this).call(() -> traverse(events, dt));
  }

  @SuppressWarnings("unchecked")
  private Choice traverse(List<InputEventAPI> events, float dt) throws ReflectiveOperationException {
    var batch = (List<InputEventAPI>) type.getConstructor().newInstance();
    batch.addAll(events);
    CampaignInput.beginFrame();
    if (screen.getNextState() == null) {
      Global.getFocusManager().processInput(batch);
      process.invoke(screen, batch, dt);
    }
    if (screen.getNextState() != null && screen.getFader().isIdle()) {
      if (accepted.get(screen) instanceof MissionDefinitionAPI mission) {
        AppDriver.getInstance().getSession().put("missionPlayed", mission.getClass().getMethod("getSpec").invoke(mission));
        return new Briefing(MissionSelection.preview(mission));
      }
      if ("AppDriver.EXIT_STATE".equals(screen.getNextState())) return Exit.INSTANCE;
    }
    if (dt != 0f) {
      overlay.advance(() -> advance.invoke(screen, dt, batch));
      screen.getFader().advance(dt);
    }
    return pending instanceof Briefing && !screen.getFader().isIdle() ? null : pending;
  }

  public static void restore(String slot, boolean canSkipTutorial) {
    var prefs = C.Ó00000().ÔO0000();
    var saves = Path.of(StarfarerSettings.oÓ0000()).toAbsolutePath().normalize();
    // A fresh in-memory owner can return without saving or loading in this session.
    String previous = prefs.get("continue", null);
    if (slot.isEmpty() && previous != null) slot = Path.of(previous).getFileName().toString();
    var path = saves.resolve(slot).normalize();
    if (saves.equals(path.getParent()) && slot.equals(path.getFileName().toString())
        && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) prefs.put("continue", path.toString());
    else prefs.remove("continue");
    prefs.putBoolean("canSkipTutorial", canSkipTutorial);
  }

  public void loadError(String message) throws ReflectiveOperationException {
    pending = null;
    method("showMessageDialog", String.class).invoke(screen, "Error loading saved game:\n" + message);
  }

  public static boolean menuItemSelected(TitleScreenState screen, ooOO.o.o item) {
    if (!CURRENT.isBound()) return false;
    var owner = CURRENT.get();
    if (owner.screen != screen) return false;
    if (owner.pending != null) return true;
    var tutorial = MissionSelection.tutorial(item.name());
    if (tutorial != null) {
      // Defer the stock factory to the battle seed, preserving the ordinary title fade.
      AppDriver.getInstance().getSession().remove("missionPlayed");
      owner.pending = new Briefing(tutorial);
      screen.goToState(com.fs.starfarer.combat.CombatState.STATE_ID);
      return true;
    }
    if (item == ooOO.o.o.ø00000 && owner.onNewGame != null) owner.onNewGame.run();
    if (item != ooOO.o.o.OO0000) return false;
    // Continue. The original handler would immediately deserialize the sector here.
    var directory = C.Ó00000().ÔO0000().get("continue", null);
    if (directory != null) owner.pending = new Load(Path.of(directory).getFileName().toString());
    return true;
  }

  public static boolean dialogDismissed(TitleScreenState screen, Object dialog, int result) {
    if (!CURRENT.isBound()) return false;
    var owner = CURRENT.get();
    if (owner.screen != screen) return false;
    if (owner.pending != null) return true;
    if (result == 0 && dialog instanceof LoadGameDialog load) {
      var selected = load.getSelectedData();
      if (selected == null) {
        screen.dialogDismissed(load, 1);
        return true;
      }
      owner.pending = new Load(selected.getSaveDir().getName());
      return true;
    }
    // When no skill points remain RC10 calls this method recursively with the same final dialog.
    if (result != 0 || !dialog.getClass().getName().equals("com.fs.starfarer.campaign.save.super")) return false;
    try {
      owner.pending = new NewGame((OOoO) dialog.getClass().getMethod("getGameData").invoke(dialog), owner.screen);
      return true;
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Could not accept RC10 character", e);
    }
  }
}
