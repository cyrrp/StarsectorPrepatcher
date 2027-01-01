import com.fs.graphics.util.B;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.CutStyle;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.launcher.opengl.GLLauncher;
import com.fs.starfarer.launcher.opengl.GLModPickerV2;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.ui.Q;
import com.fs.starfarer.ui.U;
import com.fs.starfarer.ui.W;
import com.fs.starfarer.ui.d;
import com.fs.starfarer.ui.interfacenew;
import com.fs.starfarer.ui.l;
import com.fs.starfarer.ui.o0O0;
import java.awt.Color;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.DisplayMode;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.PixelFormat;

/** Pre-game window. Uses the installation's launcher widgets before any mod code is loaded. */
public final class GameLauncher implements U {
  private static final String BACKGROUND = "graphics/ui/launcher_bg.jpg";
  private static final String FONT = "graphics/fonts/insignia15LTaa.fnt";
  private static final int WIDTH = 960, HEIGHT = 600;
  private final ModManager manager;
  private final interfacenew panel;
  private final o0O0 play, mods;
  private final d count;
  private boolean start;

  private GameLauncher(ModManager manager, Path saves) throws Exception {
    this.manager = manager;
    panel = new interfacenew(WIDTH, HEIGHT);
    panel.pack();
    panel.add(new l(BACKGROUND)).setSize(WIDTH, HEIGHT).inBL(0, 0);
    play = button("Play");
    mods = button("Mods...");
    panel.add(play).setSize(230, 52).inMid().setYAlignOffset(36);
    panel.add(mods).setSize(230, 46).belowMid(play, 14f);
    count = label("", GLLauncher.KEY_FONT);
    panel.add(count).belowMid(mods, 16f);
    updateCount();
    // Bitmap fonts supplied by RC10 lack some path characters. The native title keeps the full path.
    String path = saves.toString();
    var folder = label("Save folder     " + path, FONT);
    if (!path.chars().allMatch(c -> c >= 32 && c < 127) || folder.computeTextWidth(folder.getText()) > WIDTH - 48)
      folder.setText("Save folder     " + Path.of("Starsector", "saves"));
    panel.add(folder).belowMid(count, 12f);
  }

  private static d label(String text, String font) {
    var label = d.create(text, font, Color.WHITE);
    label.setAlignment(Alignment.MID);
    label.setSize(WIDTH - 48, 22);
    return label;
  }

  private o0O0 button(String caption) throws Exception {
    return (o0O0) Q.class.getMethod("super", String.class, String.class, Alignment.class, CutStyle.class, U.class)
        .invoke(null, caption, GLLauncher.BIG_FONT, Alignment.MID, CutStyle.TL_BR, this);
  }

  private void updateCount() {
    int n = manager.getEnabledMods().size();
    count.setText(n + (n == 1 ? " mod enabled" : " mods enabled"));
  }

  @Override public void actionPerformed(Object data, Object source) {
    if (source == play) start = true;
    if (source != mods) return;
    var before = List.copyOf(manager.getEnabledMods());
    new GLModPickerV2(panel, (dialog, result) -> {
      // The picker writes enabled_mods.json itself on Save. Both buttons return the same result.
      var intended = List.copyOf(manager.getEnabledMods());
      if (!intended.equals(before)) {
        manager.loadEnabledModList();
        if (!intended.equals(manager.getEnabledMods())) {
          count.setText("Could not save mods/enabled_mods.json");
          return;
        }
      }
      updateCount();
    }).show(0f, 0f);
  }

  // The host needs RC10's effective directory and sort order, including IDs with significant spaces.
  // Prepatcher is part of the private runtime even when it is disabled for the ordinary launcher.
  private void selection(Path file) throws Exception {
    record Mod(String id, String dir, String order) {}
    var selected = new ArrayList<Mod>();
    for (var mod : manager.getEnabledMods()) {
      if (mod.getId().equals("starsector_prepatcher")) continue;
      String sort = mod.getSortString();
      selected.add(new Mod(mod.getId(), mod.getDirName(), sort == null || sort.isEmpty() ? mod.getName() : sort));
    }
    selected.add(new Mod("starsector_prepatcher", "StarsectorPrepatcher", "StarsectorPrepatcher"));
    selected.sort(Comparator.comparing(Mod::order));
    var pairs = new JSONArray();
    for (var mod : selected) pairs.put(new JSONArray().put(mod.id()).put(mod.dir()));
    Files.writeString(file, pairs.toString());
  }

  private static void create(Path saves) throws Exception {
    // These are the untransformed RC10 names. The launcher runs without a javaagent.
    var settings = StarfarerSettings.class;
    settings.getMethod("interface.Object").invoke(null);
    settings.getMethod("o00000", float.class, int.class).invoke(null, 1f, 0);
    GLLauncher.WIDTH = WIDTH;
    GLLauncher.HEIGHT = HEIGHT;
    var screen = settings.getMethod("ÓÖ0000").invoke(null);
    screen.getClass().getMethod("Ò00000", int.class).invoke(screen, WIDTH);
    screen.getClass().getMethod("o00000", int.class).invoke(screen, HEIGHT);
    screen.getClass().getMethod("Ø00000", float.class).invoke(screen, (float) WIDTH);
    screen.getClass().getMethod("return", float.class).invoke(screen, (float) HEIGHT);
    com.fs.starfarer.util.o0oO.o00000(WIDTH, HEIGHT);
    com.fs.graphics.K.Ó00000 = WIDTH;
    com.fs.graphics.K.OO0000 = HEIGHT;
    Display.setDisplayMode(new DisplayMode(WIDTH, HEIGHT));
    Display.setTitle("Starsector  |  Saves  " + saves);
    Display.create(new PixelFormat().withStencilBits(8));
    Keyboard.enableRepeatEvents(true);
    var image = Class.forName("com.fs.graphics.void").getMethod("Ó00000", String.class, String.class);
    for (String name : List.of(BACKGROUND, "graphics/ui/buttons/toggleA20x_on.png",
        "graphics/ui/buttons/toggleA20x_off.png", "graphics/ui/buttons/arrow_down.png", "graphics/fx/scanline11.png",
        "graphics/ui/bgs/ui_border1b_e.png", "graphics/ui/bgs/ui_border1b_e_bot.png", "graphics/ui/bgs/ui_border1b_e_top.png",
        "graphics/ui/bgs/ui_border1b_w.png", "graphics/cursors/cursor_blue.png", "graphics/cursors/cursor_blue_2x.png"))
      image.invoke(null, name, name);
    var font = Class.forName("com.fs.graphics.A.D").getMethod("super", String.class, String.class);
    for (String name : List.of(GLLauncher.BIG_FONT, GLLauncher.KEY_FONT, "graphics/fonts/orbitron12condensed.fnt", FONT))
      font.invoke(null, name, name);
  }

  @SuppressWarnings("unchecked")
  private void show() throws Exception {
    var pkg = Arrays.stream(com.fs.starfarer.ui.newui.String.class.getMethods())
        .filter(m -> m.getName().equals("fleetMemberClicked")).findFirst().orElseThrow().getParameterTypes()[2].getPackageName();
    var poll = Class.forName(pkg + pkg.substring(pkg.lastIndexOf('.'))).getMethod("Ó00000");
    var focus = W.class.getMethod("o00000", poll.getReturnType());
    long last = System.nanoTime();
    while (!Display.isCloseRequested() && !start) {
      GLListManager.nextFrame();
      GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
      B.o00000(WIDTH, HEIGHT, 1000f);
      panel.render(1f);
      B.Õ00000();
      var events = (List<InputEventAPI>) poll.invoke(null);
      focus.invoke(null, events);
      panel.processInput(events);
      long next = System.nanoTime();
      panel.advance(Math.min(.05f, (next - last) * 1e-9f));
      last = next;
      Display.update();
      Display.sync(60);
    }
  }

  public static void main(String[] args) throws Exception {
    var files = com.fs.util.C.Object();
    files.Õ00000();
    files.Õ00000("../starfarer.res/res");
    files.Ò00000();
    var manager = ModManager.getInstance();
    var saves = Path.of("../saves").toAbsolutePath().normalize();
    try {
      create(saves);
      var window = new GameLauncher(manager, saves);
      window.show();
      if (window.start) window.selection(Path.of(args[0]));
    } finally {
      if (Display.isCreated()) Display.destroy();
    }
  }
}
