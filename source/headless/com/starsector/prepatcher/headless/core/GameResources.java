package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.ui.FocusManagerAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.ui.interfacenew;
import com.fs.starfarer.ui.newui.Y;
import java.lang.reflect.Field;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.loading.ResourceLoaderState;
import com.fs.state.AppDriver;
import com.fs.state.AppState;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** RC10 process bootstrap shared by combat and campaign. Run from the isolated core directory. */
public final class GameResources {
  /** Install script resolution after mounting all roots, before any mod code is loaded. */
  @FunctionalInterface
  public interface Scripts {
    void bind(List<ModSpecAPI> mods, List<String> jars) throws Exception;
  }

  @FunctionalInterface
  public interface ScreenListener {
    void resize(int width, int height) throws ReflectiveOperationException;
  }

  private static volatile ScreenListener listener;
  public static void onResize(ScreenListener screen) { listener = screen; }

  private final boolean content;
  private boolean started;
  private static int initialWidth = 1024, initialHeight = 768; // Autonomous sessions have no window.

  /** Called before configuring RC10 in the local client and when replaying its window input. */
  public static void initialWindow(int width, int height) {
    if (width < 1024 || height < 768) throw new IllegalArgumentException("Invalid client area");
    initialWidth = width;
    initialHeight = height;
  }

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
    screen(initialWidth, initialHeight);
    var sound = Class.forName("com.fs.starfarer.combat.CombatMain$3").getDeclaredConstructor();
    sound.setAccessible(true);
    Global.setSoundPlayer((SoundPlayerAPI) sound.newInstance());
    return new GameResources(mods.size() > 1);
  }

  public static void screen(int width, int height) throws ReflectiveOperationException {
    // CombatMain sets both framebuffer dimensions and UI coordinates, even at scale 1.
    Object screen = StarfarerSettings.class.getMethod("ÓÖ0000").invoke(null);
    screen.getClass().getMethod("Ò00000", int.class).invoke(screen, width);
    screen.getClass().getMethod("o00000", int.class).invoke(screen, height);
    Class.forName("com.fs.starfarer.util.o0oO").getMethod("o00000", int.class, int.class).invoke(null, width, height);
    screen.getClass().getMethod("Ø00000", float.class).invoke(screen, (float) width);
    screen.getClass().getMethod("return", float.class).invoke(screen, (float) height);
    SettingsAPI settings = Global.getSettings();
    if (settings.getScreenWidth() != width || settings.getScreenHeight() != height
        || settings.getScreenWidthPixels() != width || settings.getScreenHeightPixels() != height
        || settings.getScreenScaleMult() != 1f)
      throw new IllegalStateException("Unexpected screen dimensions at 1x");
    var target = listener;
    if (target != null) target.resize(width, height);
  }

  /** Reflow RC10's existing children. Only full-screen panels follow their parent in size. */
  public static boolean resize(interfacenew panel, int width, int height) throws ReflectiveOperationException {
    var settings = Global.getSettings();
    if (settings.getScreenWidth() != width || settings.getScreenHeight() != height) screen(width, height);
    if (panel.getWidth() == width && panel.getHeight() == height) return false;
    layout(panel, width, height);
    return true;
  }

  private static void layout(interfacenew panel, int width, int height) {
    float w = panel.getWidth(), h = panel.getHeight();
    panel.setSize(width, height);
    // Y.sizeChanged re-adds its background at the top of an already populated dialog.
    if (panel instanceof Y dialog) dialog.sendToBottomWithinItself(dialog.getBg());
    if (panel instanceof InteractionDialogAPI dialog && dialog.getOptionPanel() instanceof com.fs.starfarer.ui.newui.O options) {
      // The window fits whole 29-pixel option rows below the text and prompt.
      float available = (height - dialog.getTextHeight()) * .5f + dialog.getYOffset() - 50;
      options.getParent().getParent().setHeight(29 * (int) (available / 29));
    }
    for (var child : panel.getChildrenCopy()) {
      if (!(child instanceof interfacenew nested) || child.getWidth() != w || child.getHeight() != h) continue;
      // The centered mission results always occupy 1024 x 768, even when that equals the old window.
      if (!(nested instanceof com.fs.starfarer.combat.C.A)) layout(nested, width, height);
    }
  }

  private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
    var field = type.getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  private static void effects(Object owner, Class<?> type, String scanlines, String noise, int width, int height)
      throws ReflectiveOperationException {
    ((com.fs.starfarer.o0OO.F) field(type, scanlines).get(owner)).o00000(width, height);
    var texture = field(type, noise).get(owner);
    texture.getClass().getMethod("Ò00000", float.class, float.class).invoke(texture, width, height);
  }

  /** Keep selection, focus and map coordinates while moving the existing combat panels. */
  public static void resize(CombatState ui, int width, int height) throws ReflectiveOperationException {
    if (!resize(ui.getWidgetPanel(), width, height)) return;
    var room = ui.getWarroom();
    if (room == null) return;
    // The direct HUD attaches only the map pane, leaving its war room outside the root panel.
    if (room.getWidth() != width || room.getHeight() != height) room.setSize(width, height);
    room.getObjectiveWidget().getPosition().setLocation(width - 270, height - 270);
    var orders = field(room.getClass(), "õöOo00");
    ((interfacenew) orders.get(room)).setWidth(width - 40);
    effects(room, room.getClass(), "OöOo00", "ööOo00", width, height);
  }

  /** The fixed 1024 x 768 title, mission preview and refit are centered, even at their minimum size. */
  public static void resize(com.fs.starfarer.title.TitleScreenState title, int width, int height)
      throws ReflectiveOperationException {
    var root = title.getScreenPanel();
    if (root.getWidth() == width && root.getHeight() == height) return;
    resize(title.getOverlayPanelForCodex(), width, height);
    root.setSize(width, height);
    var dialogs = Y.class.getSuperclass();
    for (var child : root.getChildrenCopy()) {
      if (!dialogs.isInstance(child)) continue;
      var shield = (interfacenew) dialogs.getMethod("getInterceptor").invoke(child);
      shield.setSize(width, height);
      if (child instanceof Y full) layout(full, width, height);
    }
    // TitleScreenState.prepare uses the unscaled viewport for windowed rendering.
    var type = com.fs.starfarer.title.TitleScreenState.class;
    field(type, "worldCoordsScreenWidthAtZoomOne").setFloat(title, width);
    field(type, "worldCoordsScreenHeightAtZoomOne").setFloat(title, height);
    effects(title, type, "scanlines", "noise", width, height);
  }

  /** A detached refit preview can ask for the player ship before the first transfer manager exists. */
  public static void registerShuttle() throws ReflectiveOperationException {
    Arrays.stream(com.fs.starfarer.combat.B.class.getDeclaredMethods())
        .filter(m -> Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 0
            && m.getReturnType() == HullVariantSpec.class).findFirst().orElseThrow().invoke(null);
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
    // Constructing even a temporary campaign engine before RC10 loads aptitude_data.csv
    // makes CharacterStats cache an empty aptitude list for the entire process.
    new ResourceLoaderState().init(AppDriver.getInstance().getSession());
    if (content || !campaign) {
      var sector = CampaignEngine.getInstance();
      if (sector.getPlayerFaction() == null || Global.getFactory() != sector)
        throw new IllegalStateException("Incomplete campaign bootstrap");
    }
  }
}
