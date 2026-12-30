import com.starsector.prepatcher.headless.compat.CampaignModDevices;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.combat.ViewportAPI;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;

/** Compare the original script and its headless adapter across detection, travel and removal. */
public final class Sensors extends URLClassLoader {
  private final boolean patch;
  private final List<EveryFrameScript> scripts = new ArrayList<>();
  private final List<CustomCampaignEntityPlugin> active = new ArrayList<>();
  private final List<String> events = new ArrayList<>();
  private final Map<String, Object> data = new HashMap<>();
  private final Vector2f playerPos = new Vector2f(100, 300);
  private final Vector2f targetPos = new Vector2f(110, 315);
  private VisibilityLevel visibility = VisibilityLevel.COMPOSITION_DETAILS;
  private LocationAPI current;
  private int uiReads;

  private Sensors(String file, boolean patch) throws Exception {
    super(new URL[]{Path.of(file).toUri().toURL()});
    this.patch = patch;
  }

  @Override
  protected Class<?> findClass(String name) throws ClassNotFoundException {
    String key = name.replace('.', '/');
    if (!patch || !key.equals(CampaignModDevices.SENSORS)) return super.findClass(name);
    try (var in = getResourceAsStream(key + ".class")) {
      var bytes = new CampaignGuards().transform(this, key, null, null, in.readAllBytes());
      return defineClass(name, bytes, 0, bytes.length);
    } catch (IOException e) {
      throw new ClassNotFoundException(name, e);
    }
  }

  private static <T> T mock(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  private final SectorEntityToken contact = mock(SectorEntityToken.class, (p, m, a) -> switch (m.getName()) {
    case "getSensorProfile" -> 3f;
    case "getCustomData" -> data;
    case "getVisibilityLevelToPlayerFleet" -> visibility;
    case "getLocation" -> targetPos;
    case "getName" -> "Cargo Pods";
    case "getRadius" -> 30f;
    default -> throw new AssertionError(m);
  });

  private LocationAPI location(String name) {
    return mock(LocationAPI.class, (p, m, a) -> switch (m.getName()) {
      case "equals" -> p == a[0];
      case "getAllEntities" -> List.of(contact);
      case "removeEntity" -> {
        events.add(name + " remove");
        active.removeFirst();
        yield null;
      }
      case "addCustomEntity" -> {
        events.add(name + " add " + a[0]);
        var dummy = mock(CustomCampaignEntityAPI.class, (o, c, b) -> switch (c.getName()) {
          case "getContainingLocation" -> p;
          case "setRadius", "setFixedLocation" -> {
            events.add(name + " " + c.getName() + Arrays.toString(b));
            yield null;
          }
          default -> throw new AssertionError(c);
        });
        var plugin = (CustomCampaignEntityPlugin) loadClass("com.dp.mnemonicsensors.MnemonicSensorsDummyEntityScript")
            .getConstructor().newInstance();
        active.add(plugin);
        plugin.init(dummy, a[4]);
        yield dummy;
      }
      default -> throw new AssertionError(m);
    });
  }

  private void setup() {
    Global.setSettings(mock(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getCurrentState" -> GameState.CAMPAIGN;
      case "getScreenScaleMult" -> 1f;
      case "getScreenWidthPixels" -> 1024f;
      case "getScreenHeightPixels" -> 768f;
      case "getInt" -> 6000;
      default -> throw new AssertionError(m);
    }));
    current = location("first");
    var player = mock(CampaignFleetAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getContainingLocation" -> current;
      case "getLocation" -> playerPos;
      default -> throw new AssertionError(m);
    });
    var viewport = mock(ViewportAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getVisibleWidth" -> 1024f;
      case "getVisibleHeight" -> 768f;
      case "getViewMult" -> 1f;
      case "convertWorldXtoScreenX", "convertWorldYtoScreenY" -> a[0];
      default -> throw new AssertionError(m);
    });
    // A visible dialog lets the unmodified render return before its first GL call.
    var ui = mock(CampaignUIAPI.class, (p, m, a) -> switch (m.getName()) {
      case "isShowingDialog" -> {
        uiReads++;
        yield true;
      }
      default -> throw new AssertionError(m);
    });
    Global.setSector(mock(SectorAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getCampaignUI" -> ui;
      case "getPlayerFleet" -> player;
      case "getViewport" -> viewport;
      case "getTransientScripts" -> scripts;
      default -> throw new AssertionError(m);
    }));
  }

  private List<String> run() throws Exception {
    setup();
    var script = (EveryFrameScript) loadClass(CampaignModDevices.SENSORS.replace('/', '.')).getConstructor().newInstance();
    scripts.add(script);
    var locs = script.getClass().getDeclaredField("locs");
    locs.setAccessible(true);
    for (int step = 0; step < 5; step++) {
      if (step == 1) visibility = VisibilityLevel.SENSOR_CONTACT;
      if (step == 2) targetPos.x = 7000;
      if (step == 3) current = location("second");
      if (step == 4) scripts.clear();
      if (!active.isEmpty()) active.getFirst().advance(1f / 60);
      if (!scripts.isEmpty()) script.advance(1f / 60);
      var projections = (List<?>) locs.get(script);
      int expected = step == 0 ? 0 : step == 1 ? 2 : 1;
      if (projections.size() != expected || active.size() != (step == 4 ? 0 : 1)
          || !data.equals(Map.of("MS_TMPKEY", "known")))
        throw new AssertionError(events);
      events.add(data + " " + projections);
    }
    if (uiReads != (patch ? 0 : 3)) throw new AssertionError("Unexpected UI queries " + uiReads);
    return events;
  }

  public static void main(String[] args) throws Exception {
    try (var a = new Sensors(args[0], false); var b = new Sensors(args[0], true)) {
      var reference = a.run();
      var observed = b.run();
      if (!reference.equals(observed)) throw new AssertionError(reference + " vs " + observed);
      System.out
          .println("PASS Mnemonic Sensors events=" + observed.size() + " UI queries=" + a.uiReads + "/" + b.uiReads);
    }
  }
}
