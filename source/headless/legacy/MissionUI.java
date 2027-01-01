import static com.starsector.prepatcher.headless.client.MissionProtocol.*;
import static org.lwjgl.opengl.GL11.*;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.combat.B;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatFleetManager;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.combat.E;
import com.fs.starfarer.combat.tasks.CombatTaskManager;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.starfarer.ui.interfacenew;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.MissionSelection;
import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL14;

/** The installed title screen, mission details, refit and deployment. No Display.update or simulation step. */
final class MissionUI {
  private final boolean legacy;
  private final Panel.Paste paste;
  private final PanelInput input = new PanelInput();
  private final Field accepted = TitleScreenState.class.getDeclaredField("nextMission");
  private final Method process = TitleScreenState.class.getDeclaredMethod("processInput", input.type(), float.class);
  private final Sprite cursor = new Sprite("graphics/cursors/cursor_green.png");
  private Title title;
  private boolean generating;
  private CampaignPanel campaign;
  private DisplayState ui;
  private CombatHud hud;
  private final List<ByteBuffer> nebula = new ArrayList<>();
  private OrderInput orders;
  private ByteBuffer reply;
  private boolean done, exiting, beforeExit, opening;
  private MissionResult result;
  private long last;

  MissionUI(boolean legacy, Panel.Paste paste) throws Exception {
    this.paste = paste;
    this.legacy = legacy;
    accepted.setAccessible(true);
    process.setAccessible(true);
    // These are private profiles. Use RC10's default controls in both processes.
    var keys = Class.forName("com.fs.starfarer.title.Oo" + "O".repeat(254) + ".B");
    keys.getMethod("return").invoke(null);
    keys.getMethod("o00000").invoke(null);
    // BaseGameState.traverse owns the FPS counter. There is no swap on this surface.
    StarfarerSettings.class.getMethod("new", String.class, boolean.class).invoke(null, "renderVersionAndIdle", false);
    title = new Title();
  }

  private static final class Title extends NewGameTitle {
    Title() throws Exception {
      init(AppDriver.getInstance().getSession());
      GameResources.activate(this, GameState.TITLE);
      CampaignEngine.getInstance();
      prepare();
      getFader().forceIn();
    }

    void accept() { onStateTransition(CombatState.STATE_ID); }
  }

  void resize(int width, int height) throws ReflectiveOperationException {
    if (title != null) GameResources.resize(title, width, height);
    if (hud != null) hud.resize(width, height);
  }

  boolean fullScreen(ByteBuffer frame) {
    int flags = frame.getInt(32);
    if ((flags & 512) != 0) return false;
    if ((flags & (2 | 8)) != 0 || ui != null && ui.isShowingDialog()) return true;
    return (flags & 64) != 0 && frame.getInt(DisplayUI.payload(frame) + 4) != MESSAGES;
  }
  ByteBuffer reply() { return reply; }
  boolean done() { return done; }

  private static int pasteGestures(List<InputEventAPI> events) {
    int count = 0;
    for (var event : events) {
      if (event.isLMBUpEvent()) count++; // RC10's native paste buttons act on release.
      if (event.isKeyDownEvent() && event.getEventValue() == Keyboard.KEY_V && event.isCtrlDown()) {
        for (var owner : Global.getFocusManager().getFocusOwnerStack())
          if (owner instanceof com.fs.starfarer.api.ui.TextFieldAPI field && field.hasFocus() && field.isHandleCtrlV()) {
            count++;
            break;
          }
      }
    }
    return count;
  }

  private void menu(List<InputEventAPI> events, float dt) throws Exception {
    if (paste != null) paste.remaining = pasteGestures(events);
    try {
      Global.getFocusManager().processInput(events);
      process.invoke(title, input.batch(events), dt);
    } finally {
      if (paste != null) paste.remaining = 0;
    }
    title.getScreenPanel().advance(dt);
    title.getOverlayPanelForCodex().advance(dt);
    title.render(1f);
    reply = title.takeRequest();
    if (reply != null) {
      generating = true;
      return;
    }
    var mission = (MissionDefinitionAPI) accepted.get(title);
    if (mission == null) {
      done = "AppDriver.EXIT_STATE".equals(title.getNextState());
      return;
    }
    var selected = MissionSelection.preview(mission).encode();
    reply = packet(SELECT, selected.remaining()).put(selected).flip();
  }

  private void enterCombat(int width, int height) throws Exception {
    // Load the accepted fleet into the UI's own engine. No combat init, deployment or AI steps here.
    title.accept();
    title = null;
    var engine = CombatEngine.getInstance();
    engine.setStateToReturnTo(TitleScreenState.STATE_ID);
    engine.setPaused(false);
    var managers = engine.getFleetManagers();
    var own = engine.getPlayerFleetManager();
    managers.set(managers.indexOf(own), new DisplayFleet(own));
    ui = new DisplayState();
    hud = new CombatHud(ui, width, height);
    for (var page : nebula) hud.nebula(page);
    nebula.clear();
    var room = CombatState.class.getDeclaredField("warroom");
    room.setAccessible(true);
    room.set(ui, room.getType().getConstructor(CombatState.class, interfacenew.class)
        .newInstance(ui, ui.getWidgetPanel()));
    ui.getWidgetPanel().add(ui.getWarroom()).inBL(0, 0);
    Global.getFocusManager().clear();
  }

  private final class DisplayState extends CombatState {
    private boolean hidden;
    @Override public boolean isHideHud() { return hidden; }
    @Override public boolean isShowingDialog() { return exiting || result != null || super.isShowingDialog(); }
    @Override public void setAutopilot(boolean on) { orders.autopilot(on); }
    @Override public boolean isAutopilotOn() { return orders.autopilot(); }
  }

  // The dialog prepares RC10's own DeploymentSpec, including its order and choice of flank.
  // The authoritative manager executes it. Instantiating ships here would also advance physics.
  private final class DisplayFleet extends CombatFleetManager {
    @Override public B getTransferManager() { return orders.transfer; }

    DisplayFleet(CombatFleetManager original) throws ReflectiveOperationException {
      super(original.getFleet(), original.getGoal(), true);
      setDefaultCommander(original.getDefaultCommander());
      orders = new OrderInput(this);
    }

    @Override public CombatTaskManager getTaskManager(boolean allied) {
      return allied || orders == null ? super.getTaskManager(allied) : orders;
    }

    @Override public void deploy(DeploymentSpec spec) {
      var selected = spec.Ô00000();
      var request = packet(DEPLOY, 8 * selected.size());
      for (var order : selected) {
        var member = order.Ò00000();
        int slot = getFleet().Ó00000().indexOf(member);
        if (slot < 0) throw new IllegalStateException("Unknown selected member");
        int edge = order.o00000() == null ? 0 : switch (order.o00000().name()) {
          case "LEFT" -> 1;
          case "RIGHT" -> 2;
          default -> throw new IllegalArgumentException("Invalid entry direction");
        };
        request.putInt(slot).putInt(edge);
      }
      reply = request.flip();
    }
  }

  private void exitDialog(boolean claim) throws ReflectiveOperationException {
    // Use the settings action installed by CombatState.showBackToMSelDialog. The owner
    // has already checked the enemy's real orders and reserves, including hidden ships.
    var ctor = Class.forName("com.fs.starfarer.combat.CombatState$1").getDeclaredConstructor(CombatState.class);
    ctor.setAccessible(true);
    var settings = (E.o) ctor.newInstance(ui);
    var dialog = new E(ui.getWidgetPanel(), (source, choice) -> {
      if (choice == 0) reply = signal(END);
      else {
        reply = signal(DISMISS);
        exiting = false;
        CombatEngine.getInstance().setPaused(beforeExit);
      }
    }, claim ? E.Oo.Ô00000 : E.Oo.Ø00000, settings);
    dialog.show(.3f, .2f);
    dialog.makeOptionInstant(0);
    if (!Global.getSettings().isDevMode()) dialog.setOptionOnKeyboardConfirm(-1);
  }

  private Object icon(Part part, int owner, int slot) {
    var manager = CombatEngine.getInstance().getFleetManager(owner);
    var member = manager.getFleet().Ó00000().get(slot);
    if (part == Part.MEMBER) return member;
    for (var unit : manager.getAllEverDeployed()) if (unit.getMember() == member) return unit;
    // A ship outside sensor range may appear first in a loss message. Keep its icon
    // detached from the display fleet and from the war room's visible contacts.
    var ship = member.instantiateForCombat(null, 0, manager);
    ship.setOwner(owner);
    ship.setOriginalOwner(owner);
    return new CombatFleetManager.O0(member, ship);
  }

  private void messages(ByteBuffer data) {
    while (data.hasRemaining()) {
      int priority = data.getInt(), count = data.getInt();
      if (count < 0 || count > data.remaining() / 4) throw new IllegalArgumentException("Invalid combat message");
      var args = new ArrayList<Object>(count);
      for (int i = 0; i < count; ++i) {
        var part = Part.values()[data.getInt()];
        switch (part) {
          case TEXT -> args.add(text(data));
          case COLOR -> args.add(new Color(data.getInt(), true));
          case MEMBER, UNIT -> args.add(icon(part, data.getInt(), data.getInt()));
          case OBJECTIVE -> {
            int index = data.getInt();
            var objectives = CombatEngine.getInstance().getObjectives();
            if (index >= 0 && index < objectives.size()) args.add(objectives.get(index));
          }
        }
      }
      ui.addMessage(priority, args.toArray());
    }
  }

  private void dialog(ByteBuffer data) throws Exception {
    int kind = data.getInt();
    if (kind == MENU || kind == RESTART || kind == LOAD_ERROR) {
      input.reset();
      if (kind == RESTART) NewGameTitle.restore(text(data), (data.getInt() & 1) != 0);
      if (kind != MENU) CampaignEngine.resetInstance();
      campaign = null;
      generating = false;
      nebula.clear();
      opening = exiting = beforeExit = false;
      ui = null;
      orders = null;
      hud = null;
      result = null;
      CombatEngine.destroyInstance();
      title = new Title();
      if (kind == LOAD_ERROR) title.loadError(text(data));
      return;
    }
    if (kind == EXIT_DIALOG) {
      exitDialog(data.getInt() != 0);
      return;
    }
    if (kind == RESULTS) {
      @SuppressWarnings("unchecked")
      java.util.Map<String, Object> session = AppDriver.getInstance().getSession();
      result = new MissionResult(data);
      var dialog = new com.fs.starfarer.combat.C.A(ui.getWidgetPanel(), (source, choice) -> {
        session.put("missionResults", result);
        reply = signal(CONTINUE);
      }, result, session);
      dialog.show(.5f, .5f);
      CombatEngine.getInstance().setPaused(true);
      return;
    }
    if (kind != RESERVE) throw new IllegalArgumentException("Unknown mission dialog");
    var engine = CombatEngine.getInstance();
    var own = engine.getPlayerFleetManager();
    hud.fleetPoints(data);
    own.getReserves().clear();
    int count = data.getInt();
    if (count < 0 || count > data.remaining() / 4) throw new IllegalArgumentException("Invalid reserve");
    for (int i = 0; i < count; ++i) own.addToReserves(own.getFleet().Ó00000().get(data.getInt()));
    hud.terrain(data);
    if (data.hasRemaining()) throw new IllegalArgumentException("Trailing reserve data");
    ui.showWarroom();
    ui.showDeployDialog();
    opening = true;
  }

  private void chart(float dt, int height) throws Exception {
    var engine = CombatEngine.getInstance();
    // Only the war room queues objects here (placement and removal of waypoints).
    engine.executeRemoves();
    engine.executeAdds();
    ui.getWidgetPanel().advance(dt);
    GL14.glBlendEquation(GL14.GL_FUNC_ADD);
    ui.getWarroom().renderBelowCombatWidgets();
    hud.messages(height, dt);
    if (!ui.isHideHud() || ui.isShowingDialog()) {
      ui.getWarroom().renderAboveCombatWidgets();
      ui.getWidgetPanel().render(1f);
    }
    // The map uses destination alpha as a temporary fog mask.
    glDisable(GL_SCISSOR_TEST);
    glColorMask(false, false, false, true);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glColorMask(true, true, true, true);
  }

  private void pointer() {
    cursor.setNormalBlend();
    cursor.render(Mouse.getX(), Mouse.getY() - cursor.getHeight());
  }

  private void toggleMap() {
    if (ui.isShowingCommandUI()) ui.hideWarroom();
    else ui.showWarroom();
  }

  private long displayState() {
    return (1L << 62) | (CombatEngine.getInstance().isPaused() ? 1L << 56 : 0)
        | (ui.isShowingCommandUI() ? 1L << 57 : 0);
  }

  boolean hasFlightPanel(int flags) {
    return (flags & (8 | 128)) == 0 && ui != null && !ui.isShowingDialog() && !ui.isHideHud();
  }

  long panel(long mask, long buttons) {
    if ((buttons & (1L << 57)) != 0) CombatEngine.getInstance().setPaused(false);
    if ((buttons & (1L << 58)) != 0) toggleMap();
    return ((mask | buttons) & ((1L << 56) - 1)) | displayState() | ((buttons & (1L << 56)) << 2);
  }

  private long controls(List<InputEventAPI> events, boolean waiting) {
    var engine = CombatEngine.getInstance();
    boolean dialog = ui.isShowingDialog(), map = ui.isShowingCommandUI();
    Global.getFocusManager().processInput(events);
    if (map || dialog) ui.getWidgetPanel().processInput(events);
    long mask = 0;
    for (int i = 0; i < events.size(); ++i) {
      var e = events.get(i);
      if (!dialog && !ui.isShowingDialog() && !e.isConsumed() && e.isKeyDownEvent()) {
        if (e.isControlDownEvent("GENERAL_TOGGLE_UI")) {
          ui.hidden = !ui.hidden;
          e.consume();
        } else if (e.isControlDownEvent("C2_SHOW_REINFORCEMENTS")) {
          if (!waiting && !orders.isInFullRetreat()) ui.showDeployDialog();
          e.consume();
        } else if (e.isControlDownEvent("SHIP_SHOW_WARROOM")) {
          if (!waiting) toggleMap();
          e.consume();
        } else if (e.isControlDownEvent("SHIP_TOGGLE_WEAPON_ARCS")) {
          hud.toggleArcs();
          e.consume();
        } else if (!legacy && e.getEventValue() == Keyboard.KEY_F1) {
          e.consume();
        } else if (e.isControlDownEvent("GENERAL_PAUSE")) {
          if (!waiting) {
            var buttons = ui.getWarroom().getPausePlayWidget();
            if (engine.isPaused()) buttons.getPlayButton().flash();
            else {
              ui.getMessageWidget().o00000("Paused. Press Space again to unpause.");
              buttons.getPauseButton().flash();
            }
            engine.setPaused(!engine.isPaused());
          }
          e.consume();
        } else if (e.getEventValue() == Keyboard.KEY_ESCAPE && !waiting) {
          if (ui.isShowingCommandUI()) ui.hideWarroom();
          else {
            beforeExit = engine.isPaused();
            exiting = true;
            engine.setPaused(true);
            reply = signal(ASK_EXIT);
          }
          e.consume();
        }
      }
      if (dialog || map || e.isConsumed() || ui.isShowingDialog() || ui.isShowingCommandUI()) mask |= input.bit(i);
    }
    return mask | displayState();
  }

  long draw(ByteBuffer frame, int width, int height) throws Exception {
    reply = null;
    if (frame.getInt(0) != 0x31434c46) throw new IllegalArgumentException("Expected FLC1");
    int flags = frame.getInt(32), count = frame.getInt(36);
    if ((flags & 16) != 0 && ui != null) {
      var pane = ui.getWarroom().getMapDisplay();
      if (pane == Global.getFocusManager().getAllEventsFocusOwner() && (pane.isDragging() || pane.isBoxSelecting()))
        input.cancelMapDrag(pane.isDragging() ? 1 : 0);
    }
    var events = input.read(frame, width, height);
    long mask = (1L << count) - 1;
    long now = System.nanoTime();
    float dt = Math.clamp((now - last) * 1e-9f, 0f, .05f);
    last = now;
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    boolean sector = (flags & 256) != 0;
    glOrtho(0, width, 0, height, -4000, 4000);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    glEnable(GL_TEXTURE_2D);
    glColor4f(1, 1, 1, 1);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    if (sector || (flags & 512) != 0) {
      if (campaign == null) {
        campaign = new CampaignPanel();
        generating = false;
        title = null;
      }
      glPushMatrix();
      glTranslatef(.01f, .01f, 0);
      int bytes = sector ? frame.remaining() : frame.getInt();
      campaign.draw(frame.slice(frame.position(), bytes).order(ByteOrder.LITTLE_ENDIAN));
      glPopMatrix();
      pointer();
      GLListManager.nextFrame();
      reply = campaign.input(input.x(), input.y(), frame, events);
      return mask;
    }
    boolean waiting = (flags & 8) != 0;
    ByteBuffer command = null;
    if ((flags & 64) != 0) {
      int size = frame.getInt();
      command = frame.slice(frame.position(), size).order(ByteOrder.LITTLE_ENDIAN);
      frame.position(frame.position() + size);
      // These pages precede the opening dialog or first pose. Keep displaying the briefing.
      if (waiting && command.getInt(0) == NEBULA) {
        command.getInt();
        nebula.add(ByteBuffer.allocate(command.remaining()).order(ByteOrder.LITTLE_ENDIAN).put(command).flip());
        command = null;
      }
    }
    // The title remains read-only until the owner sends its first sector or a load error.
    if (generating && command == null) {
      title.render(1f);
      pointer();
      GLListManager.nextFrame();
      return mask;
    }
    // Loading the simulation can outlast the title JVM. Keep the accepted
    // briefing visible until there is a deployment dialog or a first pose.
    if (title != null && accepted.get(title) != null) {
      if (waiting && command == null) {
        title.render(1f);
        pointer();
        GLListManager.nextFrame();
        return mask;
      }
      enterCombat(width, height);
    }
    boolean notification = command != null && command.getInt(0) == MESSAGES;
    if (command != null && !notification) {
      dialog(command);
      if (title != null) events.clear();
    }
    if (title != null) {
      menu(events, dt);
      pointer();
      GLListManager.nextFrame();
      return done ? mask | (255L << 56) : mask;
    }
    if ((flags & (16 | 128)) != 0) CombatEngine.getInstance().setPaused(true);
    boolean map = waiting || (flags & 2) != 0;
    boolean modal = ui.isShowingDialog();
    boolean help = legacy && (flags & 4) != 0 && !modal;
    if (!waiting && !help && result == null) hud.draw(frame);
    // An automatic deployment can send an objective icon with the first FLT1.
    // Bind the map and roster before looking up the message's references.
    if (notification) {
      command.getInt();
      messages(command);
    }
    if (help) return displayState();
    // Until the first snapshot only the opening deployment is actionable.
    // In particular a queued G cannot re-open the dialog after its reply.
    if ((flags & 128) != 0 || waiting && !opening) mask |= displayState();
    else mask = controls(events, waiting);
    if (map || modal) {
      if (map) chart(dt, height);
      else {
        ui.getWidgetPanel().advance(dt);
        ui.getWidgetPanel().render(1f);
      }
      if (!ui.isHideHud() || modal) pointer();
      GLListManager.nextFrame();
    }
    if (opening && (reply != null || !ui.isShowingDeploymentDialog())) {
      if (reply == null) reply = signal(DEPLOY);
      opening = false;
    }
    if (!waiting && !exiting && result == null && reply == null) reply = orders.take();
    return mask;
  }
}
