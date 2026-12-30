import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL30.*;

import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FleetMemberPickerListener;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.input.*;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.fleet.CrewComposition;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.coreui.p;
import com.fs.starfarer.coreui.refit.G;
import com.fs.starfarer.coreui.refit.U;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.ui.interfacenew;
import com.starsector.prepatcher.headless.core.GameResources;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.*;

/** One isolated LWJGL 2 display thread. No window swap or gameplay tick in draw(). */
public final class DisplayUI implements AutoCloseable {
  private static final int WIDTH = 1024, HEIGHT = 640;
  private final int surface, pixels, logicalHeight;
  private final java.awt.Frame hidden;
  private final FlightLayer flight;
  private final Refit refit;
  private CombatHud hud;
  private long sequence;
  private ByteBuffer reply;

  public DisplayUI(String[] variants, String mode) throws Exception {
    boolean direct = mode.equals("--hud");
    if (!List.of("--panel", "--refit", "--hud").contains(mode) || variants.length != (direct ? 2 : 0))
      throw new IllegalArgumentException("Invalid display mode or variant count");
    GameResources resources = mode.equals("--panel") ? null
        : GameResources.configure(Files.readAllLines(Path.of("../order.txt")), (mods, jars) -> {});
    logicalHeight = resources == null ? HEIGHT : 768;
    Display.setDisplayMode(new DisplayMode(WIDTH, logicalHeight));
    // A standalone LWJGL 2 WindowsDisplay calls SetForegroundWindow even when moved offscreen.
    // pack() realizes the Canvas for WGL without showing the parent.
    hidden = new java.awt.Frame();
    try {
      hidden.setUndecorated(true);
      hidden.setFocusableWindowState(false);
      hidden.setAutoRequestFocus(false);
      var canvas = new java.awt.Canvas();
      canvas.setPreferredSize(new java.awt.Dimension(WIDTH, logicalHeight));
      hidden.add(canvas);
      hidden.pack();
      Display.setParent(canvas);
      Display.create(new PixelFormat().withStencilBits(8));
      if (resources == null) {
        flight = new FlightLayer();
        refit = null;
      } else {
        resources.load(true);
        flight = "1".equals(System.getenv("SSP_LEGACY_HUD")) ? new FlightLayer(true) : null;
        CampaignEngine.getInstance();
        GLListManager.suspend = true;
        // Register the transfer shuttle required by the detached ship preview.
        Arrays.stream(com.fs.starfarer.combat.B.class.getDeclaredMethods())
            .filter(m -> Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 0
                && m.getReturnType() == HullVariantSpec.class).findFirst().orElseThrow().invoke(null);
        refit = direct ? null : new Refit();
        if (direct) hud = new CombatHud(Refit.ship(variants[0]), Refit.ship(variants[1]), WIDTH, HEIGHT);
      }
      Display.setVSyncEnabled(false);
      glDisable(GL_DITHER);
      surface = framebuffer(logicalHeight, true);
      pixels = framebuffer(HEIGHT, false);
    } catch (Exception | Error failure) {
      close();
      throw failure;
    }
  }

  private static int framebuffer(int height, boolean stencil) {
    int id = glGenFramebuffers();
    glBindFramebuffer(GL_FRAMEBUFFER, id);
    for (int i = 0; i < (stencil ? 2 : 1); ++i) {
      int rb = glGenRenderbuffers();
      glBindRenderbuffer(GL_RENDERBUFFER, rb);
      glRenderbufferStorage(GL_RENDERBUFFER, i == 0 ? GL_RGBA8 : GL_DEPTH24_STENCIL8, WIDTH, height);
      glFramebufferRenderbuffer(GL_FRAMEBUFFER, i == 0 ? GL_COLOR_ATTACHMENT0 : GL_DEPTH_STENCIL_ATTACHMENT,
          GL_RENDERBUFFER, rb);
    }
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
      throw new IllegalStateException("Incomplete UI framebuffer");
    return id;
  }

  /** FLC1 in, top-left premultiplied RGBA8 out. Both buffer positions are preserved. */
  public long draw(ByteBuffer packet, ByteBuffer rgba) throws Exception {
    if (!rgba.isDirect() || rgba.isReadOnly() || rgba.remaining() != WIDTH * HEIGHT * 4)
      throw new IllegalArgumentException("Expected 1024x640 RGBA output");
    if (done()) throw new IllegalStateException("Refit ended");
    packet = packet.slice().order(ByteOrder.LITTLE_ENDIAN);
    reply = null;
    Display.processMessages();
    glBindFramebuffer(GL_FRAMEBUFFER, surface);
    boolean inFlight = hud != null;
    int rows = inFlight ? HEIGHT : logicalHeight;
    glViewport(0, 0, WIDTH, rows);
    glDisable(GL_SCISSOR_TEST);
    glColorMask(true, true, true, true);
    glDepthMask(true);
    glStencilMask(-1);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT | GL_STENCIL_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    // Legacy GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA also squares alpha. Preserve coverage.
    GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_MAX);
    int size = WIDTH * HEIGHT / rows, left = (WIDTH - size) / 2;
    long mask = 0;
    int flags = packet.getInt(32);
    int y = inFlight && (flags & 2) != 0 ? (logicalHeight - HEIGHT) / 2 : 0;
    if (inFlight) {
      // The guide is a Vulkan panel. The tactical map uses the middle 640 rows.
      if (flight == null || (flags & 4) == 0) hud.draw(packet);
      if (flight != null) {
        glViewport(0, y, WIDTH, HEIGHT);
        glDisable(GL_SCISSOR_TEST);
        packet.rewind().limit(40 + packet.getInt(36) * 20);
        mask = flight.draw(++sequence, WIDTH, HEIGHT, packet);
      }
    } else mask = refit != null ? refit.draw(packet, left, size)
        : flight.draw(++sequence, WIDTH, HEIGHT, packet);
    glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, pixels);
    glColorMask(true, true, true, true);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT);
    glBlitFramebuffer(0, y, WIDTH, y + rows, left, HEIGHT, left + size, 0, GL_COLOR_BUFFER_BIT, GL_LINEAR);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, pixels);
    glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    return mask;
  }

  public ByteBuffer reply() { return reply; }
  public boolean done() { return hud == null && refit != null && refit.done; }
  @Override public void close() {
    try { Display.destroy(); }
    finally { hidden.dispose(); }
  }

  static final class RefitInput {
    private final Constructor<?> event;
    private final Method poll, shift, ctrl, alt, dx, dy;
    private final Field mouseX = Mouse.class.getDeclaredField("x"), mouseY = Mouse.class.getDeclaredField("y");
    private int lastX, lastY;
    private boolean positioned;

    RefitInput() throws Exception {
      // RC10's concrete event type and input pump live in the same obfuscated package.
      var type = Arrays.stream(com.fs.starfarer.ui.newui.String.class.getMethods())
          .filter(m -> m.getName().equals("fleetMemberClicked")).findFirst().orElseThrow().getParameterTypes()[2];
      event = type.getConstructor(InputEventClass.class, InputEventType.class, int.class, int.class, int.class, char.class);
      String pkg = type.getPackageName();
      poll = Class.forName(pkg + pkg.substring(pkg.lastIndexOf('.'))).getMethod("Ó00000");
      shift = type.getMethod("setShiftDown", boolean.class);
      ctrl = type.getMethod("setCtrlDown", boolean.class);
      alt = type.getMethod("setAltDown", boolean.class);
      dx = type.getMethod("setDX", int.class);
      dy = type.getMethod("setDY", int.class);
      mouseX.setAccessible(true);
      mouseY.setAccessible(true);
    }

    void reset() throws ReflectiveOperationException {
      var focus = Global.getFocusManager();
      if (focus.getAllEventsFocusOwner() instanceof com.fs.starfarer.ui.g scroll) {
        // RC10's scroller inherits an empty focusLost(). End a thumb or content drag
        // through its scroll handler alone: a short drag can replay a click to children.
        var list = poll.getReturnType();
        var release = com.fs.starfarer.ui.g.class.getMethod("processScrollInputOnly", list, boolean.class);
        for (int button = 0; button <= 1 && focus.getAllEventsFocusOwner() == scroll; ++button) {
          var events = list.getConstructor().newInstance();
          list.getMethod("add", Object.class).invoke(events, event.newInstance(InputEventClass.MOUSE_EVENT,
              InputEventType.MOUSE_UP, lastX, lastY, button, '\0'));
          release.invoke(scroll, events, false);
        }
      }
      // W cancels an armed button without triggering its action.
      focus.clear();
      positioned = false;
    }

    InputEventAPI make(InputEventClass source, InputEventType type, int x, int y, int value, char ch, int mods)
        throws ReflectiveOperationException {
      var e = (InputEventAPI) event.newInstance(source, type, x, y, value, ch);
      shift.invoke(e, (mods & 1) != 0);
      ctrl.invoke(e, (mods & 4) != 0);
      alt.invoke(e, (mods & 8) != 0);
      if (source == InputEventClass.MOUSE_EVENT) {
        if (type == InputEventType.MOUSE_MOVE && positioned) {
          dx.invoke(e, x - lastX);
          dy.invoke(e, y - lastY);
        }
        lastX = x;
        lastY = y;
        positioned = true;
      }
      return e;
    }

    void navigate(Object map, int x, int y, int wheel) throws ReflectiveOperationException {
      poll.invoke(null);
      mouseX.setInt(null, x);
      mouseY.setInt(null, y);
      if (wheel == 0) return;
      var type = poll.getReturnType();
      var events = type.getConstructor().newInstance();
      var add = type.getMethod("add", Object.class);
      for (int i = 0; i < Math.min(16, Math.abs(wheel)); i++)
        add.invoke(events, make(InputEventClass.MOUSE_EVENT, InputEventType.MOUSE_SCROLL,
            x, y, wheel > 0 ? 120 : -120, '\0', 0));
      map.getClass().getMethod("processInput", type).invoke(map, events);
    }

    void syncPointer() throws IllegalAccessException {
      // RC10 reads Mouse.getX/Y directly for scroll track clicks. Restore the LWJGL 2
      // cache after each hidden device poll, without warping the desktop cursor.
      mouseX.setInt(null, positioned ? lastX : -1);
      mouseY.setInt(null, positioned ? lastY : -1);
    }
  }

  private final class Refit {
    private static final int W = WIDTH, H = 768;
    private static final List<String> FIRST = List.of("hammerhead_Balanced", "lasher_Standard", "heron_Strike");
    private final List<String> ids;
    private final interfacenew root = new interfacenew(W, H);
    private final p core = p.getMissionInstance();
    private final G tab = (G) core.getCurrentTabData().Ò00000;
    private final RefitInput input;
    private FleetMember picked;
    private final com.fs.starfarer.title.B title = new com.fs.starfarer.title.B(item -> {});
    private String enemy, player;
    private boolean open, home, back, expand, selected;
    private boolean confirmed, cancelled, done;
    private long last = System.nanoTime();

    private static FleetMember ship(String id) {
      var member = new FleetMember(0, id, FleetMemberType.SHIP);
      var crew = new CrewComposition();
      crew.addCrew(member.getMinCrew());
      member.setCrewComposition(crew);
      member.getRepairTracker().setCR(FleetMember.getBaseCRForCrewXPLevel());
      member.setShipName(member.getHullSpec().getHullName());
      member.updateStats();
      return member;
    }

    private Refit() throws Exception {
      var settings = Global.getSettings();
      var ordered = new LinkedHashSet<>(FIRST);
      var stock = settings.getAllVariantIds().stream().map(settings::getVariant)
          .filter(GameResources::stockCombatShip)
          .sorted(Comparator.comparing((ShipVariantAPI v) -> v.getHullSpec().getHullName())
              .thenComparing(ShipVariantAPI::getHullVariantId))
          .map(ShipVariantAPI::getHullVariantId).toList();
      if (!stock.containsAll(FIRST)) throw new IllegalStateException("Missing starter ship");
      ordered.addAll(stock);
      ids = List.copyOf(ordered);
      input = new RefitInput();
      for (var c : title.getChildrenCopy()) if (c instanceof com.fs.starfarer.ui.d) title.remove(c);
      // RC10 Missions and Quit buttons. Bind by identity even when a translation replaces their text.
      var menu = title.getMainMenu();
      var missions = menu.getClass().getDeclaredField("Ô0Øo00");
      var quit = menu.getClass().getDeclaredField("ÖOØo00");
      missions.setAccessible(true);
      quit.setAccessible(true);
      bind(menu, missions.get(menu), quit.get(menu));
      showTitle();
    }

    private void showTitle() {
      player = enemy = null;
      home = true;
      root.add(title);
      title.getPosition().inMid();
      title.show();
    }

    private void bind(interfacenew panel, Object missions, Object quit) {
      for (var c : panel.getChildrenCopy()) {
        if (c instanceof com.fs.starfarer.ui.o0O0 b) {
          if (b == missions) {
            b.setText("Local pilot");
            b.setListener((action, source) -> open = true);
          } else if (b == quit) b.setListener((action, source) -> cancelled = true);
          else b.setEnabled(false);
        } else if (c instanceof interfacenew child) bind(child, missions, quit);
      }
    }

    private void picker(boolean all) {
      selected = false;
      var ships = new ArrayList<FleetMemberAPI>();
      for (var id : all ? ids : FIRST) ships.add(ship(id));
      var text = enemy == null ? "Select an opponent" : "Select your ship";
      var picker = new com.fs.starfarer.ui.newui.String(text, enemy == null ? "Next" : "Refit", "Cancel",
          all ? 5 : 1, all ? 8 : FIRST.size(), all ? 110f : 155f,
          true, false, ships, root, null, new FleetMemberPickerListener() {
            public void pickedFleetMembers(List<FleetMemberAPI> members) {
              if (members.size() == 1) picked = (FleetMember) members.getFirst();
              else back = true;
            }
            public void cancelledFleetMemberPicking() { back = true; }
          });
      var panel = picker.getInnerPanel();
      if (!all) {
        var more = com.fs.starfarer.ui.Q.Ò00000("All ships", "graphics/fonts/orbitron20aa.fnt", (action, source) -> {
          expand = true;
          picker.dismiss(0);
        });
        more.setSize(150, 25);
        panel.add(more).inBL(10, 10);
      }
      var label = panel.getChildrenCopy().stream().filter(com.fs.starfarer.ui.d.class::isInstance)
          .map(com.fs.starfarer.ui.d.class::cast).findFirst().orElseThrow();
      for (var c : panel.getChildrenCopy()) if (c instanceof com.fs.starfarer.campaign.ui.supersuper grid) {
        for (var m : grid.getMembers()) {
          var button = grid.getButtonForMember(m);
          var listener = button.getListener();
          button.setListener((action, source) -> {
            listener.actionPerformed(action, source);
            selected = grid.getIconForMember(m).ÕO0000() == 1;
            var v = m.getVariant();
            label.setText(selected ? v.getFullDesignationWithHullName() + "  [" + v.getHullVariantId() + "]" : text);
          });
        }
      }
      picker.show(.3f, .2f);
    }

    private void refit(FleetMember selected) {
      var plugin = new com.fs.starfarer.title.C.D(null, W, H) {
        public List<FleetMember> getFleetMembers() { return List.of(selected); }
        public void notifyFleetMemberChanged(U source, FleetMember member) { member.updateStats(); }
        public void notifyCoreUIDismissed() { back = true; }
      };
      core.showAsDialog(root, plugin, .66f);
      core.setPlugin(plugin);
      // Replace both the simulation action and its shortcut. Closing the dialog cancels.
      var launch = tab.getRefitPanel().getDesignDisplay().getRunSimulationButton();
      launch.setListener((action, source) -> confirmed = true);
      launch.setShortcut(Keyboard.KEY_RETURN, false);
      launch.setText("Launch [Enter]");
    }

    private ByteBuffer encode(HullVariantSpec variant) throws Exception {
      if (!variant.getModuleSlots().isEmpty()) throw new IllegalArgumentException("Expected a single hull");
      var json = variant.toJSONObject().put("variantId", player);
      byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
      var a = player.getBytes(StandardCharsets.UTF_8);
      var b = enemy.getBytes(StandardCharsets.UTF_8);
      int size = 8 + a.length + b.length + bytes.length;
      if (size > 65536) throw new IllegalArgumentException("Oversized variant");
      return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
          .putInt(a.length).putInt(b.length).put(a).put(b).put(bytes).flip();
    }

    private void dispatch(List<InputEventAPI> events) throws IllegalAccessException {
      input.syncPointer();
      Global.getFocusManager().processInput(events);
      root.processInput(events);
    }

    private void processInput(ByteBuffer packet, int count, int left, int size) throws Exception {
      input.poll.invoke(null); // reset RC10's per-frame click guard and drain private device events
      var events = new ArrayList<InputEventAPI>(count);
      boolean pressed = false;
      for (int i = 0; i < count; ++i) {
        int kind = packet.getInt(), detail = packet.getInt();
        int x = Math.floorDiv((packet.getInt() - left) * W, size);
        int y = Math.floorDiv(packet.getInt() * H, HEIGHT);
        int mods = packet.getInt();
        if (kind == 2 || kind == 3) {
          boolean esc = detail == 9, enter = detail == 36 || detail == 104;
          // The picker advertises G and also accepts Enter with no selection. Guard both shortcuts.
          if (home) {
            if (kind == 2 && esc) cancelled = true;
            if (kind == 2 && enter) open = true;
          } else if (esc || (enter && player != null) || (selected && (enter || detail == 42))) {
            events.add(input.make(InputEventClass.KEYBOARD_EVENT,
                kind == 2 ? InputEventType.KEY_DOWN : InputEventType.KEY_UP, x, y,
                esc ? Keyboard.KEY_ESCAPE : Keyboard.KEY_RETURN, esc ? (char)27 : '\r', mods));
          }
        } else if (kind == 6 || (kind == 4 || kind == 5) && detail >= 1 && detail <= (kind == 4 ? 5 : 3)) {
          if (kind == 5 && pressed) {
            // The RC10 vents/capacitors controls read their pressed state in advance().
            // Expose an entire short click even when down and up arrived together.
            dispatch(events);
            root.advance(0f);
            events.clear();
            pressed = false;
          }
          if (kind == 4 && detail <= 3) pressed = true;
          var type = kind == 6 ? InputEventType.MOUSE_MOVE : detail >= 4 ? InputEventType.MOUSE_SCROLL
              : kind == 4 ? InputEventType.MOUSE_DOWN : InputEventType.MOUSE_UP;
          int value = kind == 6 ? -1 : detail == 2 ? 2 : detail == 3 ? 1 : detail == 4 ? 120 : detail == 5 ? -120 : 0;
          events.add(input.make(InputEventClass.MOUSE_EVENT, type, x, y, value, '\0', mods));
        }
      }
      dispatch(events);
    }

    long draw(ByteBuffer packet, int left, int size) throws Exception {
      if (packet.getInt() != 0x31434c46) throw new IllegalArgumentException("Expected FLC1");
      packet.position(32);
      int flags = packet.getInt(), count = packet.getInt();
      if (count < 0 || count > 56) throw new IllegalArgumentException("Invalid input count");
      if ((flags & 8) == 0) return 0;
      if ((flags & 16) != 0) input.reset();
      processInput(packet, count, left, size);
      long now = System.nanoTime();
      root.advance(Math.min(.05f, (now - last) * 1e-9f));
      last = now;
      if (back) {
        back = expand = confirmed = false;
        picked = null;
        showTitle();
      } else if (expand) {
        expand = false;
        picker(true);
      } else if (open) {
        open = home = false;
        root.remove(title);
        picker(false);
      } else if (picked != null) {
        var id = picked.getSpecId();
        if (enemy == null) {
          enemy = id;
          picker(false);
        } else {
          player = id;
          refit(picked);
        }
        picked = null;
        selected = false;
      }
      glMatrixMode(GL_PROJECTION);
      glLoadIdentity();
      glOrtho(0, W, 0, H, -1, 1);
      glMatrixMode(GL_MODELVIEW);
      glLoadIdentity();
      glEnable(GL_TEXTURE_2D);
      glColor4f(1, 1, 1, 1);
      glEnable(GL_BLEND);
      glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
      root.render(1f);
      GLListManager.nextFrame();
      long mask = (1L << count) - 1;
      if (!confirmed && !cancelled) return mask;
      done = true;
      if (cancelled) return mask | (255L << 56);
      var panel = tab.getRefitPanel();
      panel.saveCurrentVariant();
      var member = panel.getMember();
      if (!player.equals(member.getSpecId())) throw new IllegalStateException("Changed refit member");
      reply = encode(member.getVariant());
      hud = new CombatHud(member, ship(enemy), WIDTH, HEIGHT);
      return mask | (1L << 56);
    }
  }
}
