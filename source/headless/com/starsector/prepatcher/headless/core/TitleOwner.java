package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.save.CampaignGameManager;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.lwjgl.util.vector.Vector2f;

/** The stock title screen, including its mission preview and new-game dialogs, belongs to the owner. */
public final class TitleOwner extends TitleScreenState {
  public sealed interface Choice {}
  public record NewGame(long seed, byte[] character) implements Choice {}
  public record Load(String slot) implements Choice {}
  public record Briefing(MissionSelection mission) implements Choice {}
  public enum Exit implements Choice { INSTANCE }

  private final AtomicLong sequence;
  private final long before;
  private final Field accepted = TitleScreenState.class.getDeclaredField("nextMission");
  private final Method advance = Arrays.stream(TitleScreenState.class.getDeclaredMethods())
      .filter(m -> m.getName().equals("advance") && m.getParameterCount() == 2 && m.getParameterTypes()[0] == float.class)
      .findFirst().orElseThrow();
  private final Class<?> type = advance.getParameterTypes()[1];
  private final Method process = TitleScreenState.class.getDeclaredMethod("processInput", type, float.class);
  private final TitleProjection projection = new TitleProjection(this);
  private final PanelCommands panel;
  private Choice pending;

  public void clearMenu(boolean campaign) throws ReflectiveOperationException {
    Global.getFocusManager().clear();
    if (campaign) onStateTransition("Campaign State");
    // The title demo also advances the source of salvage seeds.
    sequence.set(before);
  }

  public TitleOwner(PanelCommands panel) throws Exception {
    this.panel = panel;
    var seeds = Misc.class.getDeclaredField("seedUniquifier");
    seeds.setAccessible(true);
    sequence = (AtomicLong) seeds.get(null);
    before = sequence.get();
    accepted.setAccessible(true);
    advance.setAccessible(true);
    process.setAccessible(true);
    var keys = Class.forName("com.fs.starfarer.title.Oo" + "O".repeat(254) + ".B");
    keys.getMethod("return").invoke(null);
    keys.getMethod("o00000").invoke(null);
    StarfarerSettings.class.getMethod("new", String.class, boolean.class).invoke(null, "renderVersionAndIdle", false);
    init(AppDriver.getInstance().getSession());
    GameResources.activate(this, GameState.TITLE);
    prepare();
    getFader().fadeIn();
  }

  public Vector2f center() {
    return projection.center;
  }

  public ByteBuffer draw() throws ReflectiveOperationException {
    projection.prepare();
    return panel.capture(() -> projection.render(getFader().getBrightness()));
  }

  @SuppressWarnings("unchecked")
  Choice step(List<InputEventAPI> events, float dt) throws ReflectiveOperationException {
    var batch = (List<InputEventAPI>) type.getConstructor().newInstance();
    batch.addAll(events);
    CampaignInput.beginFrame();
    if (getNextState() == null) {
      Global.getFocusManager().processInput(batch);
      process.invoke(this, batch, dt);
    }
    if (getNextState() != null && getFader().isIdle()) {
      if (accepted.get(this) instanceof MissionDefinitionAPI mission) {
        AppDriver.getInstance().getSession().put("missionPlayed", mission.getClass().getMethod("getSpec").invoke(mission));
        return new Briefing(MissionSelection.preview(mission));
      }
      if ("AppDriver.EXIT_STATE".equals(getNextState())) return Exit.INSTANCE;
    }
    if (dt != 0f) {
      advance.invoke(this, dt, batch);
      getFader().advance(dt);
    }
    return pending instanceof Briefing && !getFader().isIdle() ? null : pending;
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
    if (canSkipTutorial) prefs.putBoolean("canSkipTutorial", true);
  }

  public void loadError(String message) throws ReflectiveOperationException {
    pending = null;
    var show = TitleScreenState.class.getDeclaredMethod("showMessageDialog", String.class);
    show.setAccessible(true);
    show.invoke(this, "Error loading saved game:\n" + message);
  }

  private void load(String slot) {
    pending = new Load(slot);
  }

  @Override
  public void menuItemSelected(ooOO.o.o item) {
    if (pending != null) return;
    var tutorial = MissionSelection.tutorial(item.name());
    if (tutorial != null) {
      // Defer the stock factory to the battle seed, preserving the ordinary title fade.
      AppDriver.getInstance().getSession().remove("missionPlayed");
      pending = new Briefing(tutorial);
      goToState(com.fs.starfarer.combat.CombatState.STATE_ID);
      return;
    }
    if (item != ooOO.o.o.OO0000) {
      super.menuItemSelected(item);
      return;
    }
    // Continue. The original handler would immediately deserialize the sector here.
    var directory = C.Ó00000().ÔO0000().get("continue", null);
    if (directory != null) load(Path.of(directory).getFileName().toString());
  }

  @Override
  public void dialogDismissed(com.fs.starfarer.ui.oo0OOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOO dialog, int result) {
    if (pending != null) return;
    if (result == 0 && dialog instanceof LoadGameDialog load) {
      var selected = load.getSelectedData();
      if (selected != null) load(selected.getSaveDir().getName());
      else super.dialogDismissed(dialog, 1);
      return;
    }
    // When no skill points remain RC10 calls this method recursively with the same final dialog.
    if (result != 0 || !dialog.getClass().getName().equals("com.fs.starfarer.campaign.save.super")) {
      super.dialogDismissed(dialog, result);
      return;
    }
    try {
      var cc = (OOoO) dialog.getClass().getMethod("getGameData").invoke(dialog);
      var serializer = CampaignGameManager.class.getMethod("new", String.class)
          .invoke(null, CampaignGameManager.õ00000);
      String xml = (String) serializer.getClass().getMethod("toXML", Object.class).invoke(serializer, cc);
      pending = new NewGame(cc.getSeed(), xml.getBytes(StandardCharsets.UTF_8));
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Could not accept RC10 character", e);
    }
  }
}
