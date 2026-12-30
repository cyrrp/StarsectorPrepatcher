import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.*;

public final class KotlinWorldCheck extends ClassLoader {
  private static final String MPC = "data/scripts/campaign/niko_MPC_specialProcGenHandler";
  private static final String RAT = "assortment_of_things/abyss/procgen/AbyssBiomeManager";
  private static final String CELL = "assortment_of_things/abyss/procgen/BiomeCellData";
  private static final String PROCGEN = "assortment_of_things/abyss/procgen/";
  private static final String BASE = PROCGEN + "biomes/BaseAbyssBiome";
  private static final long SEED = 71434L;

  private byte[] original(String name) throws Exception {
    try (var file = getResourceAsStream(name + ".class")) {
      return file.readAllBytes();
    }
  }

  private Class<?> define(byte[] code) {
    return defineClass(null, code, 0, code.length);
  }

  private byte[] route(String name, int defaults, int shuffles) throws Exception {
    var routed = CampaignRandomCalls.apply(this, name, original(name));
    var cf = ClassFile.of();
    if (routed == null || !cf.verify(routed).isEmpty() || CampaignRandomCalls.apply(this, name, routed) != null)
      throw new AssertionError(name);
    for (var method : cf.parse(routed).methods())
      if (method.code().isPresent()) for (var e : method.code().get()) if (e instanceof InvokeInstruction i) {
        if (i.name().equalsString("asKotlinRandom")) defaults--;
        if (i.name().equalsString("shuffled") && i.typeSymbol().parameterCount() == 2) shuffles--;
      }
    if (defaults != 0 || shuffles != 0)
      throw new AssertionError(name + " choices=" + defaults + " shuffles=" + shuffles);
    return routed;
  }

  @SuppressWarnings("serial")
  private static final class Visited extends RuntimeException {}

  // Record the order in which the installed MPC handler examines non-procgen systems.
  private void mpc() throws Exception {
    var handler = define(route(MPC, 4, 2));
    var instance = handler.getField("INSTANCE").get(null);
    var emitters = handler.getDeclaredMethod("generateRandomBaryonEmitters");
    emitters.setAccessible(true);
    var systems = new ArrayList<StarSystemAPI>();
    var order = new ArrayList<Integer>();
    for (int i = 0; i < 17; i++) {
      int id = i;
      systems.add((StarSystemAPI) Proxy.newProxyInstance(this, new Class<?>[]{StarSystemAPI.class}, (p, m, args) -> {
        if (!m.getName().equals("isProcgen")) throw new AssertionError(m);
        order.add(id);
        if (order.size() == systems.size()) throw new Visited();
        return false;
      }));
    }
    var memory = Proxy.newProxyInstance(this, new Class<?>[]{MemoryAPI.class}, (p, m, args) -> null);
    Global.setSector(
        (SectorAPI) Proxy.newProxyInstance(this, new Class<?>[]{SectorAPI.class}, (p, m, args) -> switch (m.getName()) {
          case "getMemoryWithoutUpdate" -> memory;
          case "getStarSystems" -> systems;
          default -> throw new AssertionError(m);
        }));
    var ref = SimulationRandomStream.named(SimulationRandomStream.mix(SEED),
        MPC + ".generateRandomBaryonEmitters()Ljava/util/Set;/shuffled");
    try {
      for (int n = 0; n < 16; n++) {
        order.clear();
        var expected = new ArrayList<Integer>();
        for (int i = 0; i < systems.size(); i++) expected.add(i);
        Collections.shuffle(expected, ref);
        try {
          emitters.invoke(instance);
          throw new AssertionError("MPC did not inspect the systems");
        } catch (InvocationTargetException e) {
          if (!(e.getCause() instanceof Visited)) throw e;
        }
        if (!order.equals(expected)) throw new AssertionError("MPC order");
      }
    } finally {
      Global.setSector(null);
    }
  }

  // Supply a small list of actual cells instead of starting the entire RAT settings
  // and sector bootstrap. Keep the manager's filtering and recursive chooser intact.
  private Class<?> withoutSector(ClassModel model) {
    return define(ClassFile.of().transformClass(model,
        ClassTransform.transformingMethods(m -> m.methodName().equalsString("<init>"), (b, e) -> {
          if (e instanceof CodeModel) b.withCode(
              c -> c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_());
          else b.with(e);
        })));
  }

  private void rat() throws Exception {
    var cf = ClassFile.of();
    var base = withoutSector(cf.parse(route(BASE, 10, 0)));
    var model = cf.parse(route(RAT, 3, 2));
    nullable(model);
    define(original(RAT + "$Companion"));
    var type = withoutSector(model);
    var cell = define(original(CELL)).getConstructor(type, int.class, int.class, float.class, float.class);
    var manager = type.getConstructor().newInstance();
    var field = type.getDeclaredField("cellList");
    field.setAccessible(true);
    var cells = new ArrayList<>();
    field.set(manager, cells);
    var choose = type.getMethod("findPointRecursive", float.class, ArrayList.class);
    try {
      choose.invoke(manager, 0f, new ArrayList<>());
      throw new AssertionError("Empty Kotlin random");
    } catch (InvocationTargetException e) {
      if (!(e.getCause() instanceof NoSuchElementException)) throw e;
    }
    var ref = SimulationRandomStream.named(SimulationRandomStream.mix(SEED),
        RAT + ".findPointRecursive(FLjava/util/ArrayList;)L" + CELL + ";/choice");
    for (int bound : List.of(1, 2, 3, 8, 13, 65)) {
      while (cells.size() < bound) cells.add(cell.newInstance(manager, cells.size(), 0, 3f, 4f));
      for (int i = 0; i < 12; i++) if (choose.invoke(manager, 0f, new ArrayList<>()) != cells.get(ref.nextInt(bound)))
        throw new AssertionError("RAT cell selection, size=" + bound);
    }
    // Real cell claims remove the selected cell from the next draw. Preserve
    // Kotlin's nullable empty result and leave the input list order unchanged.
    var sea = define(route(PROCGEN + "biomes/SeaOfTranquility", 1, 0)).getConstructor().newInstance();
    base.getMethod("setCells", ArrayList.class).invoke(sea, cells);
    var claim = base.getMethod("pickAndClaimCell");
    var candidates = new ArrayList<>(cells);
    ref = SimulationRandomStream.named(SimulationRandomStream.mix(SEED),
        BASE + ".pickAndClaimCell()L" + CELL + ";/choice");
    while (!candidates.isEmpty()) {
      var next = candidates.remove(ref.nextInt(candidates.size()));
      if (claim.invoke(sea) != next || !(boolean) next.getClass().getMethod("getClaimed").invoke(next))
        throw new AssertionError("Mismatched RAT cell claim, remaining=" + candidates.size());
    }
    if (claim.invoke(sea) != null || cells.size() != 65) throw new AssertionError("RAT exhausted pool");
    route(PROCGEN + "AbyssProcgenUtils", 2, 0);
    route(PROCGEN + "biomes/EtherealShores", 1, 1);
    route(PROCGEN + "biomes/PrimordialWaters", 1, 1);
  }

  // Extract the real default-source choice after RAT has computed the candidate
  // list. Unlike findPointRecursive, this site must return null for an empty list.
  private void nullable(ClassModel model) throws Exception {
    var cf = ClassFile.of(ClassFile.DebugElementsOption.DROP_DEBUG, ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);
    var body = model.methods().stream().filter(m -> m.methodName().equalsString("generateBiomes")).findFirst()
        .orElseThrow().code().orElseThrow();
    var fixture = cf.build(ClassDesc.of("BiomeChoice"),
        c -> c.withMethod("choose", MethodTypeDesc.ofDescriptor("(Ljava/util/Collection;)Ljava/lang/Object;"),
            ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, m -> m.transformCode(body, new CodeTransform() {
              boolean started, done;
              @Override
              public void accept(CodeBuilder b, CodeElement e) {
                if (done) return;
                if (e instanceof FieldInstruction f && f.name().equalsString("Default")) {
                  started = true;
                  b.aload(0);
                }
                if (started) b.with(e);
                if (e instanceof InvokeInstruction i && i.name().equalsString("randomOrNull")) {
                  b.areturn();
                  done = true;
                }
              }
            })));
    var choose = define(fixture).getMethod("choose", Collection.class);
    if (choose.invoke(null, List.of()) != null) throw new AssertionError("Expected null");
    var ref = SimulationRandomStream.named(SimulationRandomStream.mix(SEED), RAT + ".generateBiomes()V/choice");
    var list = List.of(1, 2, 3, 4, 5);
    for (int i = 0; i < 16; i++) {
      var other = new java.util.concurrent.FutureTask<>(() -> choose.invoke(null, list));
      new Thread(other).start();
      if (!list.contains(other.get()) || !list.get(ref.nextInt(list.size())).equals(choose.invoke(null, list)))
        throw new AssertionError("Kotlin nullable choice or inactive thread");
    }
  }

  public static List<?> shuffled;

  private void executives() throws Exception {
    String name = "second_in_command/scripts/ExecutiveOfficerSalvageSpecialGenerator";
    var cf = ClassFile.of();
    var model = cf.parse(route(name, 0, 1));
    // Supply the two settings without loading a campaign. Capture the selected
    // order before the generator creates and registers the officers themselves.
    var type = define(cf.transformClass(model,
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("generate"), (b, e) -> {
          if (e instanceof FieldInstruction f && (f.owner().asInternalName().endsWith("/SCUtils")
              || f.owner().asInternalName().endsWith("/SCSettings")))
            b.aconst_null();
          else if (e instanceof InvokeInstruction i && i.name().equalsString("isAssociatesBackgroundActive"))
            b.pop().iconst_0();
          else if (e instanceof InvokeInstruction i && i.name().equalsString("getDerelictRarity")) {
            var rarity = i.typeSymbol().returnType();
            b.pop().getstatic(rarity, "Rare", rarity);
          } else if (e instanceof InvokeInstruction i && i.name().equalsString("shuffled")) {
            var list = ClassDesc.of("java.util.List");
            b.with(e).putstatic(ClassDesc.of("KotlinWorldCheck"), "shuffled", list).invokestatic(list, "of",
                MethodTypeDesc.of(list), true);
          } else b.with(e);
        })));
    var all = new ArrayList<Object>();
    var expected = new ArrayList<Object>();
    for (int id = 0; id < 24; id++) {
      Object existing = id % 4 == 0 ? new Object() : null;
      var memory = WorldCheck.stub(MemoryAPI.class, (p, m, a) -> existing);
      var entity = WorldCheck.stub(com.fs.starfarer.api.campaign.CustomCampaignEntityAPI.class,
          (p, m, a) -> switch (m.getName()) {
            case "getMemoryWithoutUpdate" -> memory;
            case "getCustomPlugin" -> null;
            case "getCustomEntityType" -> "wreck";
            case "equals" -> p == a[0];
            default -> throw new AssertionError(m);
          });
      all.add(entity);
      if (existing == null) expected.add(entity);
    }
    var star = WorldCheck.stub(StarSystemAPI.class, (p, m, a) -> all);
    var old = Global.getSector();
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> List.of(star)));
    try {
      type.getMethod("generate").invoke(type.getConstructor().newInstance());
      Collections.shuffle(expected,
          SimulationRandomStream.named(SimulationRandomStream.mix(SEED), name + ".generate()V/shuffled"));
      if (!expected.equals(shuffled)) throw new AssertionError("Executive officer salvage");
    } finally {
      Global.setSector(old);
      shuffled = null;
    }
  }

  private void beacons() throws Exception {
    var name = "assortment_of_things/misc/RATExtensionsKt";
    var pick = define(route(name, 1, 0)).getMethod("randomAndRemove", Collection.class);
    var key = name + ".randomAndRemove(Ljava/util/Collection;)Ljava/lang/Object;/choice";
    var expected = SimulationRandomStream.named(SimulationRandomStream.mix(SEED), key);
    var systems = new ArrayList<Integer>();
    for (int i = 0; i < 83; i++) systems.add(i);
    var remaining = new ArrayList<>(systems);
    while (!systems.isEmpty()) {
      var chosen = remaining.remove(expected.nextInt(remaining.size()));
      if (!chosen.equals(pick.invoke(null, systems)) || !systems.equals(remaining))
        throw new AssertionError("Beacon system or removal order");
    }
    try {
      pick.invoke(null, systems);
      throw new AssertionError("Empty system list");
    } catch (InvocationTargetException e) {
      if (!(e.getCause() instanceof NoSuchElementException)) throw e;
    }
    for (boolean reload : List.of(true, false)) {
      if (reload) CampaignRandom.enterReload();
      else CampaignRandom.enterSimulation();
      systems.addAll(List.of(1, 2, 3));
      pick.invoke(null, systems);
      if (systems.size() != 2 || ((SimulationRandomStream) CampaignRandom.collectionSource(key)).calls() != 0)
        throw new AssertionError("Beacon source outside generation");
      systems.clear();
    }
  }

  static void check() throws Exception {
    var loader = new KotlinWorldCheck();
    CampaignRandom.start(SEED);
    try {
      loader.mpc();
      loader.rat();
      loader.executives();
      loader.beacons();
    } finally {
      CampaignRandom.finish(null);
    }
    System.out.println("PASS: real MPC shuffle, RAT cell selection and claims, empty and bounded collections");
  }
}
