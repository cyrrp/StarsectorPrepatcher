import com.starsector.prepatcher.headless.core.CampaignCreation;
import com.starsector.prepatcher.headless.core.CampaignDevice;
import com.starsector.prepatcher.headless.compat.CampaignModDevices;
import com.fs.starfarer.api.characters.CharacterCreationData;
import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.*;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Verify RC10 preparation without running a sector. */
public final class CampaignBootCheck {
  // The command fixtures must see the real field names after the worker's Java 27 repair.
  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new CampaignGuards());
    inst.addTransformer(new ClassFileTransformer() {
      public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] raw) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        return com.starsector.prepatcher.agent.RepairFixture.apply(name, raw);
      }
    });
  }

  private static final String MANAGER = "com/fs/starfarer/campaign/save/CampaignGameManager";
  private static final String CREATE =
      "(Lcom/fs/starfarer/campaign/save/OOoO;" + "Lcom/fs/starfarer/campaign/CampaignState;)Ljava/lang/String;";
  private static final String SAVE =
      MANAGER + ".o00000(Lcom/fs/starfarer/campaign/CampaignEngine$o;)Ljava/lang/String;";
  private static final boolean WRITE = Boolean.getBoolean("campaignSave");
  private static final boolean ACTIVE = Integer.getInteger("saveAt", 0) > 0;
  private static final boolean RELOAD = Boolean.getBoolean("campaignReload");
  private static final String LOAD = "(Ljava/lang/String;Lcom/fs/starfarer/campaign/G;"
      + "Lcom/fs/starfarer/campaign/CampaignEngine$o;ZZ)Ljava/lang/String;";

  private static String target(InvokeInstruction i) {
    return i.owner().asInternalName() + "." + i.name() + i.type();
  }

  private static List<String> creation(CodeAttribute code, boolean original, boolean observe) {
    var calls = new ArrayList<String>();
    var flags = new ArrayList<Opcode>();
    var ops = code.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    var records = new ArrayList<String>();
    int pc = 0, saves = 0;
    for (int at = 0; at < ops.size(); at++) {
      var op = ops.get(at);
      if (op instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
          && f.owner().asInternalName().equals(MANAGER) && f.name().equalsString("ø00000")
          && f.type().equalsString("Z"))
        flags.add(ops.get(at - 1).opcode());
      if (op instanceof InvokeInstruction i) {
        String name = target(i);
        if (SAVE.equals(name)) {
          if ((original && pc != 1590) || i.opcode() != Opcode.INVOKESTATIC)
            throw new AssertionError("Unexpected save " + pc);
          saves++;
        } else if (name.equals("CampaignGenerators.record(Ljava/lang/Object;Ljava/lang/String;)V")) {
          var stage = (String) ((ConstantInstruction) ops.get(at - 1)).constantValue();
          int source = ops.get(at - 2).opcode() == Opcode.POP ? at - 3 : at - 2;
          if (!(ops.get(source) instanceof InvokeInstruction callback) || callback.opcode() != Opcode.INVOKEINTERFACE
              || !callback.name().equalsString(stage.equals("procgen") ? "generate" : stage))
            throw new AssertionError("Misplaced callback observer " + stage);
          records.add(stage);
        } else calls.add(i.opcode() + " " + name);
      }
      pc += op.sizeInBytes();
    }
    if (saves != (original || WRITE ? 1 : 0)
        || !records.equals(!observe ? List.of()
            : List.of("prepare", "generate", "generate", "onNewGame", "procgen", "onNewGameAfterProcGen",
                "onNewGameAfterEconomyLoad", "onNewGameAfterTimePass", "onGameLoad"))
        || !flags.equals(List.of(Opcode.ICONST_1, Opcode.ICONST_0)))
      throw new AssertionError("Unexpected generation boundary " + saves + " " + records + " " + flags);
    if (!original) {
      // Return success through the real epilogue, including the music reset and generation flag.
      int end = ops.size() - 6;
      var call = ops.subList(end - (WRITE ? 2 : 3), end);
      if (call.getFirst().opcode() != Opcode.ALOAD_1
          || (WRITE ? !SAVE.equals(target((InvokeInstruction) call.getLast()))
              : call.get(1).opcode() != Opcode.POP || call.getLast().opcode() != Opcode.ACONST_NULL))
        throw new AssertionError("Unexpected initial save");
      var tail = ops.subList(end, ops.size());
      if (!tail.stream().map(Instruction::opcode).toList().equals(
          List.of(Opcode.ASTORE, Opcode.INVOKESTATIC, Opcode.ICONST_0, Opcode.PUTSTATIC, Opcode.ALOAD, Opcode.ARETURN))
          || !target((InvokeInstruction) tail.get(1)).equals("com/fs/starfarer/String/F.return()V")
          || !((FieldInstruction) tail.get(3)).name().equalsString("ø00000")
          || ((StoreInstruction) tail.get(0)).slot() != ((LoadInstruction) tail.get(4)).slot())
        throw new AssertionError("Generation exit did not complete");
    }
    return calls;
  }

  private static void checkVsync(CodeAttribute original, CodeAttribute actual, List<Integer> expectedSites,
      boolean standalone) {
    int pc = 0;
    var sites = new ArrayList<Integer>();
    byte[] expected = original.codeArray();
    for (var element : original) if (element instanceof Instruction op) {
      if (op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
          && target(i).equals("org/lwjgl/opengl/Display.setVSyncEnabled(Z)V")) {
        sites.add(pc);
        expected[pc] = (byte) Opcode.POP.bytecode();
        expected[pc + 1] = expected[pc + 2] = (byte) Opcode.NOP.bytecode();
      }
      pc += op.sizeInBytes();
    }
    if ((standalone || ACTIVE || Boolean.getBoolean("traceCallers") || Boolean.getBoolean("observeReload"))
        && expectedSites.equals(List.of(652, 853))) {
      checkLoadObserver(original, 1865, Opcode.INVOKEINTERFACE, "com/fs/starfarer/api/ModPlugin.onGameLoad(Z)V");
      checkLoadObserver(actual, 1865, Opcode.INVOKESTATIC,
          (standalone ? "com/starsector/prepatcher/headless/core/CampaignCheckpoint" : "CampaignGenerators")
              + ".onGameLoad(Lcom/fs/starfarer/api/ModPlugin;Z)V");
      expected[1865] = (byte) Opcode.INVOKESTATIC.bytecode();
      expected[1866] = actual.codeArray()[1866];
      expected[1867] = actual.codeArray()[1867];
      expected[1868] = expected[1869] = (byte) Opcode.NOP.bytecode();
    }
    if (!sites.equals(expectedSites) || !Arrays.equals(expected, actual.codeArray()))
      throw new AssertionError("Body changed outside VSync " + sites);
  }

  private static void checkLoadObserver(CodeAttribute body, int at, Opcode opcode, String target) {
    int pc = 0;
    for (var element : body) if (element instanceof Instruction op) {
      if (pc == at && op instanceof InvokeInstruction i && op.opcode() == opcode && target(i).equals(target)) return;
      pc += op.sizeInBytes();
    }
    throw new AssertionError("Missing callback at " + at + " " + target);
  }

  private static void gameManager(String config) throws Exception {
    try (var in = CampaignBootCheck.class.getResourceAsStream("/" + MANAGER + ".class")) {
      var loader = new ClassLoader(CampaignBootCheck.class.getClassLoader()) {
        Class<?> define(byte[] game) {
          byte[] repaired = com.starsector.prepatcher.agent.RepairFixture.apply(MANAGER, game);
          return defineClass(null, repaired, 0, repaired.length);
        }
      };
      byte[] raw = in.readAllBytes();
      byte[] out = new CampaignGenerators().transform(loader, MANAGER, null, null, raw);
      var cf = ClassFile.of();
      var before = cf.parse(raw).methods();
      var after = cf.parse(out).methods();
      boolean checkpoint = ACTIVE && RELOAD;
      byte[] created = new CampaignCreation(checkpoint).transform(loader, MANAGER, null, null, raw);
      var core = cf.parse(created).methods();
      try {
        CampaignCreation.require(CampaignBootCheck.class);
        throw new AssertionError("Unrelated class passed the campaign manager check");
      } catch (IllegalStateException expected) {}
      CampaignCreation.require(loader.define(created));
      if (before.size() != core.size()) throw new AssertionError("Unexpected core manager methods");
      if (before.size() != after.size()) throw new AssertionError("Manager methods changed");
      int creates = 0, writes = 0, loads = 0;
      for (int i = 0; i < before.size(); i++) {
        var method = before.get(i);
        var a = (CodeAttribute) method.code().orElseThrow();
        var b = (CodeAttribute) after.get(i).code().orElseThrow();
        if (method.methodName().equalsString("o00000") && method.methodType().equalsString(CREATE)) {
          creates++;
          var expected = creation(a, true, false);
          if (!expected.equals(creation(b, false, true))) throw new AssertionError("Creation calls changed");
          if (!WRITE && !expected.equals(creation((CodeAttribute) core.get(i).code().orElseThrow(), false, false)))
            throw new AssertionError("Headless generation changed callbacks");
        } else if ((WRITE || ACTIVE) && method.methodName().equalsString("o00000")
            && method.methodType().equalsString("(Lcom/fs/starfarer/campaign/CampaignEngine$o;JZ)Ljava/lang/String;")) {
              writes++;
              checkVsync(a, b, List.of(894, 1060), false);
              if (checkpoint) checkVsync(a, (CodeAttribute) core.get(i).code().orElseThrow(), List.of(894, 1060), true);
            } else
          if (RELOAD && method.methodName().equalsString("o00000") && method.methodType().equalsString(LOAD)) {
            loads++;
            checkVsync(a, b, List.of(652, 853), false);
            if (checkpoint) checkVsync(a, (CodeAttribute) core.get(i).code().orElseThrow(), List.of(652, 853), true);
          } else if (!Arrays.equals(a.codeArray(), b.codeArray())) {
            throw new AssertionError("Changed sibling " + method.methodName() + method.methodType());
          }
      }
      if (creates != 1 || writes != (WRITE || ACTIVE ? 1 : 0) || loads != (RELOAD ? 1 : 0))
        throw new AssertionError("Missing sector creation, save or load");
      if (config != null) {
        if (checkpoint) verifyPipeline(loader, created, config);
        verifyPipeline(loader, out, config);
      }
    }
  }

  private static void verifyPipeline(ClassLoader loader, byte[] out, String config) throws Exception {
    var cf = ClassFile.of();
    var patched =
        com.starsector.prepatcher.agent.CampaignPipelineCheck.verify(MANAGER, out, java.nio.file.Path.of(config));
    var body = cf.parse(patched).methods().stream()
        .filter(m -> m.methodName().equalsString("o00000")
            && m.methodType().equalsString("(Lcom/fs/starfarer/campaign/CampaignEngine$o;JZ)Ljava/lang/String;"))
        .findFirst().orElseThrow().code().orElseThrow();
    var hooks = body.elementStream().filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
        .filter(i -> switch (i.owner().asInternalName()) {
          case "com/fs/starfarer/api/StarsectorPrepatcherHooks", "com/fs/starfarer/api/StarsectorPrepatcherSaveStreams",
              "com/fs/starfarer/api/ModPlugin", "java/io/BufferedOutputStream" ->
            true;
          default -> i.name().equalsString("setVSyncEnabled");
        }).map(i -> i.name().stringValue()).toList();
    if (!hooks.equals(List.of("runCacheMaintenance", "flushMarketSchedulerBeforeSave", "beforeGameSave", "write",
        "onGameSaveFailed", "onGameSaveFailed", "afterGameSave")))
      throw new AssertionError("Unexpected save hooks " + hooks);
    var routed = CampaignRandomCalls.apply(loader, MANAGER, patched);
    if (routed == null) throw new AssertionError("Missing world stream routing");
    var errors = cf.verify(routed);
    if (!errors.isEmpty()) throw errors.getFirst();
    if (RELOAD) {
      var load = cf.parse(routed).methods().stream()
          .filter(m -> m.methodName().equalsString("o00000") && m.methodType().equalsString(LOAD)).findFirst()
          .orElseThrow().code().orElseThrow();
      var expected = List.of("read", "verify", "setListener", "setCampaignUI", "setEngine", "econPostSaveRestore",
          "tripleStep", "updateAllPrices", "onGameLoad", "econPostSaveRestore", "tripleStep", "updateAllPrices",
          "advance", "advanceEvenIfPaused", "doubleStep");
      var events = load.elementStream().filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
          .map(i -> i.name().stringValue()).filter(n -> n.equals("setVSyncEnabled") || expected.contains(n)).toList();
      if (!events.equals(expected)) throw new AssertionError("Unexpected load sequence " + events);
    }
    System.out.println("PASS campaign save through Prepatcher active=" + ACTIVE + " reload=" + RELOAD);
  }

  private static void seed() {
    var stored = new Object[2];
    var cc = (CharacterCreationData) Proxy.newProxyInstance(CampaignBootCheck.class.getClassLoader(),
        new Class<?>[]{CharacterCreationData.class}, (obj, method, args) -> switch (method.getName()) {
          case "getSeed" -> stored[0];
          case "getSeedString" -> stored[1];
          case "setSeed" -> stored[0] = args[0];
          case "setSeedString" -> stored[1] = args[0];
          default -> throw new AssertionError(method);
        });
    for (long value : new long[]{1, 42, 123456, Long.MAX_VALUE}) {
      new CampaignSeed(value).configure(cc);
      if (cc.getSeed() != value || !("MN-" + value).equals(cc.getSeedString())) throw new AssertionError();
      var measured = new Random(value);
      var control = new Random(value);
      String initial = CampaignSeed.fingerprint(measured);
      if (!initial.equals(CampaignSeed.fingerprint(control)) || measured.nextLong() != control.nextLong()
          || initial.equals(CampaignSeed.fingerprint(measured)))
        throw new AssertionError();
    }
    for (long invalid : new long[]{0, -1, Long.MIN_VALUE}) {
      try {
        new CampaignSeed(invalid);
        throw new AssertionError("Invalid campaign seed accepted");
      } catch (IllegalArgumentException expected) {
        // The installed generators leave their streams unseeded for these inputs.
      }
    }
  }

  private static void guard(String name) throws Exception {
    try (var in = CampaignBootCheck.class.getResourceAsStream("/" + name + ".class")) {
      ClassLoader loader = CampaignBootCheck.class.getClassLoader();
      byte[] before = in.readAllBytes();
      byte[] out = new CampaignGuards().transform(loader, name, null, null, before);
      if (name.equals(CampaignDevice.STATE)) {
        var manual = ClassFile.of().parse(out).methods().stream()
            .filter(m -> m.code().stream().flatMap(CodeModel::elementStream)
                .anyMatch(e -> e instanceof InvokeInstruction i && SAVE.equals(target(i))))
            .map(m -> m.methodName().stringValue()).toList();
        if (!manual.equals(List.of("processInput", "cmdSave", "cmdSaveAndExit")))
          throw new AssertionError("Unexpected save callers " + manual);
        if (new CampaignGenerators().transform(loader, name, null, null, out) != null)
          throw new AssertionError("Manager transformer changed CampaignState");
      }
      if (name.equals(CampaignModDevices.CLOCK) && (!calls(before).contains(name + ".openGL11ForText")
          || !calls(before).contains("java/util/Calendar.getInstance") || !calls(out).isEmpty()))
        throw new AssertionError("Unexpected HUD clock behavior");
      if (name.equals(CampaignModDevices.TRUCK)) {
        String hook = "com/starsector/prepatcher/headless/compat/CampaignDialogs.truckingForm"
            + "(Lcom/fs/starfarer/api/campaign/InteractionDialogAPI;Lcom/fs/starfarer/api/campaign/CustomUIPanelPlugin;"
            + "Lcom/fs/starfarer/api/ui/ButtonAPI;)V";
        long hits = ClassFile.of().parse(out).methods().stream().filter(m -> m.methodName().equalsString("init"))
            .flatMap(m -> m.code().orElseThrow().elementStream())
            .filter(e -> e instanceof InvokeInstruction i && hook.equals(target(i))).count();
        if (hits != 1) throw new AssertionError("Campaign form callback");
      }
      if (name.equals(CampaignModDevices.SENSORS)) {
        var previous = calls(before);
        var observed = calls(out);
        if (!previous.removeLast().equals(name + ".render") || !previous.equals(observed)
            || observed.stream().noneMatch(n -> n.endsWith(".addCustomEntity"))
            || observed.stream().noneMatch(n -> n.endsWith(".put")))
          throw new AssertionError("Unexpected change to contact tracking");
      }
      // The RC10 classes still have dotted identifiers here. The real
      // launch applies the PP compatibility pass after this transformer.
      if (name.startsWith("com/fs/")) {
        if (!ClassFile.of().parse(out).thisClass().asInternalName().equals(name)) { throw new AssertionError(name); }
        return;
      }
      new ClassLoader(loader) {
        void verify() {
          resolveClass(defineClass(name.replace('/', '.'), out, 0, out.length));
        }
      }.verify();
    }
  }

  private static ArrayList<String> calls(byte[] code) {
    var result = new ArrayList<String>();
    var type = ClassFile.of().parse(code);
    for (var m : type.methods()) {
      if (!m.methodName().equalsString("advance")) continue;
      for (var e : m.code().orElseThrow())
        if (e instanceof InvokeInstruction i) result.add(i.owner().asInternalName() + "." + i.name().stringValue());
    }
    return result;
  }

  private static void progressClock(String owner, String config) throws Exception {
    var cf = ClassFile.of();
    try (var in = CampaignBootCheck.class.getResourceAsStream("/" + owner + ".class")) {
      var raw = in.readAllBytes();
      byte[] updated = CampaignDevice.apply(CampaignBootCheck.class.getClassLoader(), owner, raw);
      try {
        CampaignDevice.apply(CampaignBootCheck.class.getClassLoader(), owner, updated);
        throw new AssertionError("Missing clock accepted");
      } catch (IllegalStateException expected) {
        if (!expected.getMessage().contains("clock changed")) throw expected;
      }
      if (config != null) updated =
          com.starsector.prepatcher.agent.CampaignPipelineCheck.verify(owner, updated, java.nio.file.Path.of(config));
      int clocks = 0, hooks = 0;
      for (var method : cf.parse(updated).methods()) {
        for (var op : method.code().orElseThrow()) if (op instanceof InvokeInstruction i) {
          if (target(i).equals("java/lang/System.nanoTime()J")) clocks++;
          if (target(i).equals("com/fs/graphics/util/B.Ô00000()J"))
            throw new AssertionError("Legacy timer still active");
          if (i.name().equalsString("saveLoadProgressMinIntervalSeconds")) hooks++;
        }
      }
      if (clocks != 2 || hooks != (config == null ? 0 : 1))
        throw new AssertionError("Timer or Prepatcher interval hook changed");
    }
  }

  public static void main(String[] args) throws Exception {
    seed();
    for (String stream : List.of(CampaignDevice.SAVE_PROGRESS, CampaignDevice.LOAD_PROGRESS))
      progressClock(stream, args.length > 0 ? args[0] : null);
    gameManager(args.length > 0 ? args[0] : null);
    guard(CampaignDevice.STATE);
    guard(CampaignDevice.PROGRESS);
    guard(CampaignModDevices.SHADER);
    guard(CampaignModDevices.SENSORS);
    guard(CampaignModDevices.CLOCK);
    guard(CampaignModDevices.TRUCK);
    for (String name : CampaignModDevices.BUFFERS.keySet()) guard(name);
  }
}
