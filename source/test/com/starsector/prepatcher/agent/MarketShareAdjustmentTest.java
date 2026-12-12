package com.starsector.prepatcher.agent;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.econ.CommodityMarketDataAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketShareDataAPI;
import com.fs.starfarer.campaign.econ.reach.MarketShareData;
import com.starsector.prepatcher.agent.economy.MarketShareAdjustment;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import org.objectweb.asm.tree.*;
import sun.misc.Unsafe;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.jar.JarFile;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.COMMODITY_MARKET_DATA;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.meaningfulInstructions;
import static com.starsector.prepatcher.agent.economy.MarketShareAdjustment.*;
import static org.objectweb.asm.Opcodes.*;

/** Run RC10's real adjustment method with the original and transformed comparator pair. */
public final class MarketShareAdjustmentTest extends ClassLoader {
  private static final String FORK = "data/kaysaar/aotd/tot/scripts/commoditydata/AoTDCommodityMarketData";
  private static final String ID = "marketShareAdjustment";

  public static void main(String[] args) throws Exception {
    if (args.length < 1 || args.length > 2) throw new IllegalArgumentException("Expected game JAR and optional AoTD JAR");
    var settings = Global.getSettings();
    try (var game = new JarFile(args[0]); var fork = args.length == 2 ? new JarFile(args[1]) : null) {
      Global.setSettings((SettingsAPI) Proxy.newProxyInstance(MarketShareAdjustmentTest.class.getClassLoader(),
          new Class<?>[]{SettingsAPI.class}, (p, method, a) -> {
            if (method.getName().equals("getFloat")) return 1f;
            throw new AssertionError(method);
          }));
      var vanilla = new MarketShareAdjustmentTest();
      var patched = new MarketShareAdjustmentTest();
      for (String name : List.of(COMMODITY_MARKET_DATA, PRODUCERS, CONSUMERS, FORK)) {
        if (fork == null && name.equals(FORK)) continue;
        var jar = name.equals(FORK) ? fork : game;
        byte[] bytes = jar.getInputStream(jar.getJarEntry(name + ".class")).readAllBytes();
        vanilla.defineClass(null, bytes, 0, bytes.length);
        if (name.equals(PRODUCERS) || name.equals(CONSUMERS)) bytes = transform(bytes);
        patched.defineClass(null, bytes, 0, bytes.length);
      }
      for (String name : List.of(PRODUCERS, CONSUMERS)) {
        for (int fail = 0; fail <= 4; fail++) {
          require(vanilla.compareChanging(name, fail) == patched.compareChanging(name, fail), name + " getter mismatch");
        }
      }
      for (String name : List.of(COMMODITY_MARKET_DATA, FORK)) {
        if (fork == null && name.equals(FORK)) continue;
        for (int n : new int[]{0, 1, 16, 33, 1000, 2000}) {
          require(vanilla.adjust(name, n).equals(patched.adjust(name, n)), name + " mismatch at " + n);
        }
      }
    } finally {
      Global.setSettings(settings);
    }
    System.out.println("OK market-share adjustment, AoTD=" + (args.length == 2) + ", callback trace, order, bits, repeat and damage");
  }

  @SuppressWarnings("unchecked")
  private int compareChanging(String name, int fail) throws Exception {
    var ctor = loadClass(name.replace('/', '.')).getDeclaredConstructors()[0];
    ctor.setAccessible(true);
    var comparator = (Comparator<MarketShareDataAPI>) ctor.newInstance((Object) null);
    var failure = new IllegalStateException();
    var reads = new ArrayList<Integer>();
    var pair = new MarketShareDataAPI[2];
    for (int i = 0; i < pair.length; i++) {
      int side = i;
      pair[i] = (MarketShareDataAPI) Proxy.newProxyInstance(getParent(), new Class<?>[]{MarketShareDataAPI.class},
          (p, method, args) -> {
            require(method.getName().equals(name.equals(PRODUCERS) ? "getExportMarketShare" : "getMarketValueFraction"),
                "wrong share getter");
            require(side == reads.size() / 2, "wrong getter order");
            reads.add(side);
            if (reads.size() == fail) throw failure;
            return reads.size() == 4 ? .02f : reads.size() * .001f;
          });
    }
    try {
      int result = comparator.compare(pair[0], pair[1]);
      require(fail == 0 && reads.size() == 4, "missing getter call");
      return result;
    } catch (IllegalStateException ex) {
      require(ex == failure && reads.size() == fail, "wrong getter exception");
      return 0;
    }
  }

  private static byte[] transform(byte[] bytes) {
    byte[] result = apply(bytes, "APPLIED");
    apply(result, "ALREADY_APPLIED");
    for (int damage = 0; damage < 10; damage++) {
      var node = readClass(damage < 3 || damage == 7 ? bytes : result);
      var method = node.methods.stream().filter(m -> m.desc.startsWith("(Lcom/fs/") && m.desc.endsWith(")I"))
          .findFirst().orElseThrow();
      var code = meaningfulInstructions(method);
      switch (damage) {
        case 0 -> node.methods.remove(method);
        case 1 -> node.methods.add(method);
        case 2 -> ((VarInsnNode) code.get(0)).var = 2;
        case 3 -> node.fields.removeIf(f -> f.name.endsWith(ID));
        case 4 -> node.fields.stream().filter(f -> f.name.endsWith(ID)).findFirst().orElseThrow().value = "foreign";
        case 5 -> ((JumpInsnNode) code.get(27)).label = ((JumpInsnNode) code.get(33)).label;
        case 6 -> method.instructions.set(code.get(36), new InsnNode(ICONST_1));
        case 7, 8 -> {
          // Both inputs are JVM-valid. The float at signum would be an int at the new return.
          String share = MarketShareDataAPI.class.getName().replace('.', '/');
          method.instructions.insertBefore(code.get(damage == 7 ? 27 : 37),
              new FrameNode(F_FULL, 5, new Object[]{node.name, share, share, FLOAT, FLOAT},
                  1, new Object[]{damage == 7 ? FLOAT : INTEGER}));
        }
        case 9 -> {
          for (var insn : method.instructions) {
            if (insn instanceof FrameNode) {
              method.instructions.remove(insn);
              break;
            }
          }
        }
      }
      byte[] candidate = writeClass(node);
      if (damage == 7 || damage == 8) {
        new MarketShareAdjustmentTest().defineClass(null, candidate, 0, candidate.length).getDeclaredMethods();
      }
      apply(candidate, "SKIPPED_STRUCTURAL");
    }
    return result;
  }

  private static byte[] apply(byte[] input, String expected) {
    String name = readClass(input).name;
    String key = "starsector.prepatcher.patchStatus." + name.replace('/', '.') + "." + ID;
    System.clearProperty(key);
    var envelope = new StructuralPatchEnvelope(null);
    var state = new StructuralPatchEnvelope.TransformState(name, input,
        PresentationStructuralContract.inspect(name, input, null));
    envelope.apply(state, ID, true, new MarketShareAdjustment());
    require(envelope.validateFinalComposition(state), "composition failed");
    envelope.finalizeAppliedPatches(state);
    require(expected.equals(System.getProperty(key)), key + " expected " + expected);
    require(expected.equals("APPLIED") == (input != state.bytes), "unexpected byte replacement");
    return state.bytes;
  }

  private List<Integer> adjust(String name, int n) throws Exception {
    var type = loadClass(name.replace('/', '.'));
    var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
    unsafe.setAccessible(true);
    var data = (CommodityMarketDataAPI) ((Unsafe) unsafe.get(null)).allocateInstance(type);
    var base = loadClass(COMMODITY_MARKET_DATA.replace('/', '.'));
    var adjust = base.getMethod("adjustMarketShare", List.class);
    var field = base.getDeclaredField("marketShareData");
    field.setAccessible(true);
    var map = new LinkedHashMap<MarketAPI, Share>();
    field.set(data, map);
    var trace = new ArrayList<Integer>();
    for (int i = 0; i < n; i++) {
      int id = i;
      var market = (MarketAPI) Proxy.newProxyInstance(getParent(), new Class<?>[]{MarketAPI.class},
          (p, method, a) -> switch (method.getName()) {
            case "hashCode" -> id;
            case "equals" -> p == a[0];
            default -> throw new AssertionError(method);
          });
      map.put(market, new Share(id, trace));
    }
    var markets = new ArrayList<>(map.keySet());
    Collections.reverse(markets);
    var random = new Random(71);
    float[] edge = {0f, -0f, 0.125f, 0.375f, .01f, Math.nextDown(.01f), Math.nextUp(.01f), -0.003f,
        Float.MIN_VALUE, Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN};
    for (int pass = 0; pass < 2; pass++) {
      for (var s : map.values()) {
        s.setExportMarketShare(n == 16 ? edge[s.id % edge.length] : pass == 0 ? random.nextFloat() / n : 0f);
        s.setMarketValueFraction(n == 16 ? edge[(s.id + 4) % edge.length] : pass == 0 ? random.nextFloat() / n
            : random.nextInt(7) * .001f);
      }
      var oldP = data.getSortedProducers();
      var oldC = data.getSortedConsumers();
      adjust.invoke(data, markets);
      var p = data.getSortedProducers();
      var c = data.getSortedConsumers();
      require(p != c && p != oldP && c != oldC && p.size() == n && c.size() == n, "list ownership");
      for (List<MarketShareDataAPI> list : List.of(p, c)) {
        for (var s : list) trace.add(((Share) s).id);
        list.clear();
      }
      for (var s : map.values()) {
        trace.add(Float.floatToRawIntBits(s.getExportMarketShare()));
        trace.add(Float.floatToRawIntBits(s.getMarketValueFraction()));
      }
    }
    return trace;
  }

  private static final class Share extends MarketShareData {
    final int id;
    final List<Integer> trace;

    Share(int id, List<Integer> trace) {
      this.id = id;
      this.trace = trace;
    }

    @Override public float getExportMarketShare() {
      trace.add(id + 1);
      return super.getExportMarketShare();
    }

    @Override public float getMarketValueFraction() {
      trace.add(-id - 1);
      return super.getMarketValueFraction();
    }
  }

  private static void require(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }
}
