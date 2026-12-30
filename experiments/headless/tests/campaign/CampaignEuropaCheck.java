import com.starsector.prepatcher.headless.compat.CampaignEuropa;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;

/** Run the installed EF plugin. Count the calls into the world generator instead of generating a game. */
public final class CampaignEuropaCheck extends ClassLoader {
  private static final String TARGET = CampaignEuropa.TARGET;
  private static final ClassFile CF = ClassFile.of();
  private static int calls;
  private static final List<EveryFrameScript> scripts = new ArrayList<>();
  private static final List<StarSystemAPI> systems = new ArrayList<>();
  private static final Map<String, MarketAPI> markets = new HashMap<>();

  private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> behavior) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (p, m, args) -> behavior.apply(m.getName(), args)));
  }

  private static StarSystemAPI system(String name, String... ids) {
    var bodies = new ArrayList<SectorEntityToken>();
    var star = proxy(PlanetAPI.class, (method, args) -> null);
    var system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
      case "getBaseName" -> name;
      case "getAllEntities" -> bodies;
      case "getStar" -> star;
      default -> throw new AssertionError(method);
    });
    for (String id : ids) {
      var body = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
        case "getId" -> id;
        case "getContainingLocation" -> system;
        case "getMarket" -> markets.get(id);
        default -> throw new AssertionError(method);
      });
      bodies.add(body);
      markets.put(id, proxy(MarketAPI.class, (method, args) -> switch (method) {
        case "getPrimaryEntity" -> body;
        case "getId" -> id;
        case "getFactionId" -> id.equals("freehold_station") ? "FH" : "EF";
        case "getName" -> switch (id) {
          case "EUS1" -> "Europa Station";
          case "freehold_station" -> "Freehold Station";
          default -> id;
        };
        case "getSize" -> switch (id) {
          case "Aurelion" -> 5;
          case "Lyra" -> 2;
          case "Epona" -> 4;
          default -> 3;
        };
        default -> throw new AssertionError(method);
      }));
    }
    return system;
  }

  public static void generate(SectorAPI sector) {
    if (sector != Global.getSector()) throw new AssertionError();
    if (++calls != 1) return;
    systems.add(system("Europa", "Aurelion", "Lyra", "EUS1"));
    systems.add(system("Carthage", "Epona", "freehold_station"));
  }

  private static byte[] intercept(byte[] raw) {
    return CF.transformClass(CF.parse(raw), ClassTransform.transformingMethodBodies((b, e) -> {
      if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals("TM_EF/modname/EFGen")
          && i.name().equalsString("generate"))
        b.invokestatic(ClassDesc.of("CampaignEuropaCheck"), "generate", i.typeSymbol());
      else b.with(e);
    }));
  }

  private static void reject(Runnable op) {
    try {
      op.run();
    } catch (IllegalStateException expected) {
      return;
    }
    throw new AssertionError("Invalid EF state accepted");
  }

  private void run(byte[] raw, boolean patched) throws Exception {
    systems.clear();
    markets.clear();
    scripts.clear();
    calls = 0;
    byte[] current = intercept(raw);
    byte[] bytes = patched ? CampaignEuropa.apply(this, current) : current;
    byte[] routed = CampaignRandomCalls.apply(this, TARGET, bytes);
    if (routed != null) bytes = routed;
    var plugin = (ModPlugin) defineClass(null, bytes, 0, bytes.length).getConstructor().newInstance();
    if (patched) CampaignEuropa.require(List.of(plugin));
    plugin.onNewGame();
    if (calls != 1) throw new AssertionError("Lost first EF generation");
    systems.add(system("Europa", "batavia_market"));
    plugin.onGameLoad(true);
    if (calls != (patched ? 1 : 2)) throw new AssertionError("Unexpected onGameLoad(true)");
    plugin.onGameLoad(false);
    if (calls != (patched ? 1 : 3) || scripts.size() != 1) throw new AssertionError("Unexpected reload");
    if (!patched) return;
    var sector = Global.getSector();
    CampaignEuropa.verify(sector, "test");
    systems.add(systems.getFirst());
    reject(() -> CampaignEuropa.verify(sector, "duplicate"));
    systems.removeLast();
    var station = markets.remove("EUS1");
    reject(() -> CampaignEuropa.verify(sector, "missing"));
    plugin.onGameLoad(false);
    if (calls != 2) throw new AssertionError("Skipped missing station");
    markets.put("EUS1", station);
    systems.clear();
    plugin.onGameLoad(false);
    if (calls != 3) throw new AssertionError("Skipped missing Europa");
  }

  public static void main(String[] args) throws Exception {
    byte[] raw;
    try (var in = CampaignEuropaCheck.class.getResourceAsStream("/" + TARGET + ".class")) {
      raw = in.readAllBytes();
    }
    var loader = CampaignEuropaCheck.class.getClassLoader();
    var changed = CampaignEuropa.apply(loader, raw);
    var original = CF.parse(raw).methods();
    var after = CF.parse(changed).methods();
    for (int n = 0; n < original.size(); n++) {
      var method = original.get(n);
      var before = ((CodeAttribute) method.code().orElseThrow()).codeArray();
      var result = ((CodeAttribute) after.get(n).code().orElseThrow()).codeArray();
      if (method.methodName().equalsString("onGameLoad")) {
        if (before[50] != Opcode.LDC.bytecode() || before[51] == result[51]) throw new AssertionError();
        before[51] = result[51];
      }
      if (!Arrays.equals(before, result)) throw new AssertionError("Unexpected change to " + method.methodName());
    }
    reject(() -> CampaignEuropa.apply(loader, changed));
    var wrong = CF.transformClass(CF.parse(raw), ClassTransform.transformingMethodBodies((b, e) -> {
      if (e instanceof InvokeInstruction i && i.name().equalsString("getMarket"))
        b.invokeinterface(i.owner().asSymbol(), "other", i.typeSymbol());
      else b.with(e);
    }));
    reject(() -> CampaignEuropa.apply(loader, wrong));
    var economy = proxy(EconomyAPI.class, (name, a) -> markets.get(a[0]));
    var mods = proxy(ModManagerAPI.class, (name, a) -> false);
    Global.setSettings(proxy(SettingsAPI.class, (name, a) -> mods));
    Global.setSector(proxy(SectorAPI.class, (name, a) -> switch (name) {
      case "getEconomy" -> economy;
      case "getStarSystems" -> systems;
      case "getStarSystem" -> systems.stream().filter(s -> s.getBaseName().equals(a[0])).findFirst().orElse(null);
      case "getScripts" -> scripts;
      case "addScript" -> scripts.add((EveryFrameScript) a[0]);
      default -> throw new AssertionError(name);
    }));
    new CampaignEuropaCheck().run(raw, false);
    new CampaignEuropaCheck().run(raw, true);
    System.out.println("PASS EF generator calls 1/2/3 vs 1/1/1, original missing-content checks and spawner retained");
  }
}
