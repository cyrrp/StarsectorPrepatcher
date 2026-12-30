import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.codehaus.janino.SimpleCompiler;

/** Verify the real fleet allocation sites and exercise the real Avali Janino script. */
public final class WorldLordsCheck extends ClassLoader {
  private void allocations(String name, Map<String, Integer> expected) throws Exception {
    var counts = new java.util.TreeMap<String, Integer>();
    byte[] raw;
    try (var in = getResourceAsStream(name + ".class")) {
      raw = in.readAllBytes();
    }
    var routed = CampaignRandomCalls.apply(this, name, raw);
    if (expected.isEmpty()) {
      if (routed != null) throw new AssertionError(name);
      return;
    }
    var cf = ClassFile.of();
    if (routed == null || !cf.verify(routed).isEmpty() || CampaignRandomCalls.apply(this, name, routed) != null)
      throw new AssertionError(name);
    for (var m : cf.parse(routed).methods()) if (m.code().isPresent()) {
      for (var op : m.code().get())
        if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")
            && !i.name().equalsString("active"))
          counts.merge(m.methodName() + "/" + i.name(), 1, Integer::sum);
    }
    if (!counts.equals(expected)) throw new AssertionError(name + " " + counts);
  }

  private static <T> T stub(Class<T> type, java.lang.reflect.InvocationHandler body) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, body));
  }

  private void avali(Path path) throws Exception {
    var janino = new SimpleCompiler();
    janino.cook(Files.readString(path));
    String name = "data.scripts.world.AvaliModMarketGen";
    var loader = janino.getClassLoader();
    var field = loader.getClass().getDeclaredField("classes");
    field.setAccessible(true);
    var raw = (byte[]) ((Map<?, ?>) field.get(loader)).get(name);
    var id = name.replace('.', '/');
    if (CampaignRandomCalls.apply(loader, id, raw) != null) throw new AssertionError("Avali seed");
    var traced = CampaignRandomCalls.audit(loader, id, raw);
    if (traced == null || CampaignRandomCalls.audit(loader, id, traced) != null)
      throw new AssertionError("Missing or repeated chance audit");
    var classes = List.of(loader.loadClass(name), defineClass(name, traced, 0, traced.length));
    var faction = stub(FactionAPI.class, (p, m, a) -> "independent");
    Global.setSector(stub(SectorAPI.class, (p, m, a) -> "sample"));
    var original = System.out;
    var log = new ByteArrayOutputStream();
    var actual = new ArrayList<String>();
    CampaignRandom.start(53);
    try (var stream = new PrintStream(log)) {
      System.setOut(stream);
      for (var type : classes) {
        var target = type.getConstructor().newInstance();
        var add = type.getDeclaredMethod("AddRandomTypeAvaliSubmarket", MarketAPI.class, float.class);
        add.setAccessible(true);
        var events = new ArrayList<String>();
        for (int i = 0; i < 128; i++) {
          var market = "market_" + i;
          add.invoke(target, stub(MarketAPI.class, (p, m, a) -> switch (m.getName()) {
            case "getId" -> market;
            case "getFactionId" -> "independent";
            case "getFaction" -> faction;
            case "hasCondition" -> a[0].equals("cold");
            case "addSubmarket", "addCondition" -> {
              events.add(market + "/" + a[0]);
              yield null;
            }
            default -> throw new AssertionError(m);
          }), 0.25f);
        }
        if (type == classes.getFirst()) actual.addAll(events);
        else if (actual.isEmpty() || !actual.equals(events)) throw new AssertionError("Avali output changed");
      }
    } finally {
      System.setOut(original);
      Global.setSector(null);
      CampaignRandom.finish(Path.of("avali-random.tsv"));
    }
    var lines = log.toString().lines().filter(s -> s.startsWith("[AvaliCall]")).toList();
    if (lines.size() != 128) throw new AssertionError(lines.size());
    for (int i = 0; i < 128; i++) {
      float roll = new Random(("sampleindependentmarket_" + i).hashCode()).nextFloat();
      if (!lines.get(i).endsWith(" chance=0.25 factor=0.3125 roll=" + roll)) throw new AssertionError(lines.get(i));
    }
  }

  public static void main(String[] args) throws Exception {
    var check = new WorldLordsCheck();
    check.allocations("starlords/util/Utils", Map.of());
    check.allocations("starlords/controllers/LordController",
        Map.of("createAllLords/nextSeed", 2, "createAllLords/direct", 1));
    check.allocations("starlords/util/LordFleetFactory", Map.of("populateCaptains/nextSeed", 1));
    check.allocations("lostsector/ModPlugin",
        Map.of("onNewGameAfterProcGen/nextSeed", 1, "onNewGameAfterTimePass/nextSeed", 1));
    check.avali(Path.of(args[0]));
    System.out.println("PASS StarLords and Lost.Sector fleet seeds, 128 unchanged Avali draws");
  }
}
