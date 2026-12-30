package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.ShipHullSpecAPI.ShipTypeHints;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.ui.FocusManagerAPI;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.loading.ResourceLoaderState;
import com.fs.state.AppDriver;
import com.fs.state.AppState;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** RC10 process bootstrap shared by combat and campaign. Run from the isolated core directory. */
public final class GameResources {
  /** Stock single-hull ship builds from the installed game, shared by selection and deployment. */
  public static boolean stockCombatShip(ShipVariantAPI v) {
    return v != null && v.isStockVariant() && !v.isFighter() && !v.isStation()
        && v.getModuleSlots().isEmpty() && v.getStationModules().isEmpty()
        && !v.getHullSpec().getHints().contains(ShipTypeHints.MODULE)
        && (!v.isCivilian() || v.isCarrier() || v.isCombat())
        && v.getHullSpec().getSourceMod() == null && v.getVariantFilePath() != null
        && Path.of(v.getVariantFilePath()).normalize().startsWith(Path.of("data", "variants").toAbsolutePath());
  }

  /** Install script resolution after mounting all roots, before any mod code is loaded. */
  @FunctionalInterface
  public interface Scripts {
    void bind(List<ModSpecAPI> mods, List<String> jars) throws Exception;
  }

  private final boolean content;
  private boolean started;

  private GameResources(boolean content) {
    this.content = content;
  }

  public static GameResources configure(List<String> expectedOrder, Scripts scripts) throws Exception {
    Class<?> files = Class.forName("com.fs.util.C");
    Object fs = files.getMethod("Object").invoke(null);
    files.getMethod("Õ00000").invoke(fs);
    files.getMethod("Õ00000", String.class).invoke(fs, "../starfarer.res/res");
    files.getMethod("Ò00000").invoke(fs);
    var manager = ModManager.getInstance();
    var mods = new ArrayList<>(manager.getEnabledMods());
    mods.sort(Comparator
        .comparing(m -> m.getSortString() == null || m.getSortString().isEmpty() ? m.getName() : m.getSortString()));
    List<String> ids = mods.stream().map(m -> m.getId()).toList();
    if (!ids.equals(expectedOrder)) {
      int i = 0;
      while (i < ids.size() && i < expectedOrder.size() && ids.get(i).equals(expectedOrder.get(i))) i++;
      throw new IllegalStateException("Mod IDs/order differ at " + i + ", expected "
          + (i < expectedOrder.size() ? expectedOrder.get(i) : "<end>") + ", got "
          + (i < ids.size() ? ids.get(i) : "<end>"));
    }
    StarfarerSettings.class.getMethod("ÓO0000", boolean.class).invoke(null,
        mods.stream().anyMatch(m -> m.isTotalConversion()));
    @SuppressWarnings("unchecked") // RC10's mutable list of JAR paths, returned through reflection.
    var jars =
        (List<String>) Class.forName("com.fs.starfarer.loading.scripts.ScriptStore").getMethod("Ö00000").invoke(null);
    for (var m : mods.reversed()) {
      files.getMethod("o00000", String.class, boolean.class, Object.class).invoke(fs, m.getPath(), true, m);
      for (String jar : m.getJars()) jars.add(m.getPath() + "/" + jar);
    }
    scripts.bind(List.copyOf(mods), List.copyOf(jars));
    Class<?> s = StarfarerSettings.class;
    s.getMethod("interface_Object").invoke(null);
    s.getMethod("while", boolean.class).invoke(null, false);
    Class.forName("com.fs.starfarer.String.oO0O").getMethod("Object", boolean.class).invoke(null, false);
    Global.setSettings((SettingsAPI) s.getMethod("new_super").invoke(null));
    Global.setFocusManager((FocusManagerAPI) Class.forName("com.fs.starfarer.ui.W").getMethod("o00000").invoke(null));
    s.getMethod("o00000", float.class, int.class).invoke(null, 1f, 0);
    // CombatMain sets both framebuffer dimensions and UI coordinates, even at scale 1.
    Object screen = s.getMethod("ÓÖ0000").invoke(null);
    screen.getClass().getMethod("Ò00000", int.class).invoke(screen, 1024);
    screen.getClass().getMethod("o00000", int.class).invoke(screen, 768);
    Class.forName("com.fs.starfarer.util.o0oO").getMethod("o00000", int.class, int.class).invoke(null, 1024, 768);
    screen.getClass().getMethod("Ø00000", float.class).invoke(screen, 1024f);
    screen.getClass().getMethod("return", float.class).invoke(screen, 768f);
    SettingsAPI settings = Global.getSettings();
    if (settings.getScreenWidth() != 1024 || settings.getScreenHeight() != 768
        || settings.getScreenWidthPixels() != 1024 || settings.getScreenHeightPixels() != 768
        || settings.getScreenScaleMult() != 1f)
      throw new IllegalStateException("Expected 1024x768 at 1x");
    var sound = Class.forName("com.fs.starfarer.combat.CombatMain$3").getDeclaredConstructor();
    sound.setAccessible(true);
    Global.setSoundPlayer((SoundPlayerAPI) sound.newInstance());
    return new GameResources(mods.size() > 1);
  }

  // AppDriver.begin installs currState immediately before traverse. This worker runs no UI loop.
  public static void activate(AppState state, GameState expected) throws ReflectiveOperationException {
    restore(state);
    if (AppDriver.getInstance().getCurrentState() != state || Global.getCurrentState() != expected)
      throw new IllegalStateException("Could not activate " + expected);
  }

  static void restore(AppState state) throws ReflectiveOperationException {
    var current = AppDriver.class.getDeclaredField("currState");
    current.setAccessible(true);
    current.set(AppDriver.getInstance(), state);
  }

  /** The reference harness can create its device between configure and load. */
  public void load(boolean campaign) throws Exception {
    if (started) throw new IllegalStateException("Resource loading already started");
    started = true;
    Class.forName("com.fs.starfarer.F.B").getMethod("Object").invoke(null);
    // Avoid caching an empty faction manager before the spec store is ready.
    if (content) Global.setFactory(new CampaignEngine());
    else if (!campaign) CampaignEngine.getInstance();
    new ResourceLoaderState().init(AppDriver.getInstance().getSession());
    if (content) {
      var sector = CampaignEngine.getInstance();
      if (sector.getPlayerFaction() == null || Global.getFactory() != sector)
        throw new IllegalStateException("Incomplete campaign bootstrap");
    }
  }
}
