import com.starsector.prepatcher.headless.core.CampaignDevice;
import com.starsector.prepatcher.headless.core.PluginOrder;
import com.starsector.prepatcher.headless.core.StartupDevice;
import com.starsector.prepatcher.agent.CampaignPipelineCheck;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Exercise the actual encounter sites without traversing or initializing the game. */
public final class CampaignEncounterCheck {
  private static final ClassLoader LOADER = CampaignEncounterCheck.class.getClassLoader();
  private static final ClassFile CF = ClassFile.of();

  private static byte[] read(String name) throws Exception {
    try (var in = LOADER.getResourceAsStream(name + ".class")) {
      return in.readAllBytes();
    }
  }

  private static List<Instruction> instructions(byte[] bytes, String method) {
    return CF.parse(bytes).methods().stream().filter(m -> m.methodName().equalsString(method)).findFirst().orElseThrow()
        .code().orElseThrow().elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast)
        .toList();
  }

  private static List<String> operations(byte[] bytes, String method) {
    var result = new ArrayList<String>();
    for (var op : instructions(bytes, method)) {
      if (op instanceof InvokeInstruction i) result.add(i.owner().asInternalName() + "." + i.name() + i.type());
      else if (op instanceof FieldInstruction f)
        result.add(f.opcode() + " " + f.owner().asInternalName() + "." + f.name());
      else if (op instanceof ConstantInstruction k) result.add("constant " + k.constantValue());
      else result.add(op.opcode().name());
    }
    return result;
  }

  private static void prepare(byte[] data) {
    var body = operations(data, "prepare");
    var calls = body.stream().filter(s -> s.contains("Mouse.") || s.contains("backFromEngagement(")
        || s.contains("F/B.o00000(") || s.contains("setLastPlayerBattle")).toList();
    String cursor = "com/fs/starfarer/F/B.o00000(Lcom/fs/starfarer/F/B$o;)V";
    if (!calls.equals(List.of(
        "com/fs/starfarer/api/campaign/InteractionDialogPlugin.backFromEngagement(Lcom/fs/starfarer/api/combat/EngagementResultAPI;)V",
        "com/fs/starfarer/campaign/CampaignEngine.setLastPlayerBattleTimestamp(J)V",
        "com/fs/starfarer/campaign/CampaignEngine.setLastPlayerBattleWon(Z)V", "org/lwjgl/input/Mouse.setGrabbed(Z)V",
        cursor, cursor)))
      throw new AssertionError(calls);
    if (!operations(data, "advanceAutosave").equals(List.of("RETURN"))
        || !operations(data, "autosave").contains("ATHROW"))
      throw new AssertionError("Lost autosave guards");
  }

  private static void originalDevice() throws Exception {
    for (String timer : StartupDevice.TIMERS)
      if (CampaignDevice.apply(LOADER, timer, read(timer)) != null) throw new AssertionError("Duplicate timer " + timer);
    String cursor = "com/fs/starfarer/F/B";
    byte[] out = CampaignDevice.apply(LOADER, cursor, read(cursor));
    var ops = CF.parse(out).methods().stream().filter(m -> m.methodName().equalsString("o00000")
        && m.methodType().equalsString("(Lcom/fs/starfarer/F/B$o;)V")).findFirst().orElseThrow().code().orElseThrow()
        .elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    int write = 0;
    while (write < ops.size() && !(ops.get(write) instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
        && f.owner().asInternalName().equals(cursor) && f.name().equalsString("Ô00000"))) write++;
    if (write < 3 || write + 1 >= ops.size() || ops.get(write - 3).opcode() != Opcode.ICONST_1
        || ops.get(write - 2).opcode() != Opcode.IFEQ || ops.get(write - 1).opcode() != Opcode.ALOAD_0
        || ops.get(write + 1).opcode() != Opcode.RETURN) throw new AssertionError("Software cursor");
    prepare(CampaignDevice.apply(LOADER, CampaignDevice.STATE, read(CampaignDevice.STATE)));
  }

  public static void main(String[] args) throws Exception {
    String resources = StartupDevice.RESOURCES;
    byte[] original = read(resources);
    var headless = StartupDevice.apply(resources, original);
    var control = StartupDevice.omitLoadingScreen(original);
    for (byte[] input : List.of(headless, control)) {
      var ordered = PluginOrder.apply(input, true, true);
      var patched = CampaignPipelineCheck.verify(resources, ordered, Path.of(args[0]));
      var change = new Monitor().transform(LOADER, resources, null, null, patched);
      if (change != null || Monitor.failure != null || StartupDevice.omittedLoadingCalls(CF.parse(patched)) != 5)
        throw new AssertionError("Lost loading screen suppression", Monitor.failure);
      if (!CF.verify(patched).isEmpty()) throw new AssertionError("Invalid loader");
    }
    for (var name : List.of(CampaignDevice.STATE, StartupDevice.GRID)) {
      boolean grid = name.equals(StartupDevice.GRID);
      String method = grid ? "<clinit>" : "prepare";
      byte[] raw = read(name);
      byte[] out = new CampaignGuards().transform(LOADER, name, null, null, raw);
      var expected = operations(raw, method);
      if (!Boolean.getBoolean("encounter")) {
        if (grid ? out != null : !operations(out, method).equals(expected))
          throw new AssertionError("Changed a regular campaign");
        continue;
      }
      int target =
          expected.lastIndexOf(grid ? "org/lwjgl/Sys.getTimerResolution()J" : "org/lwjgl/input/Mouse.setGrabbed(Z)V");
      expected.set(target, grid ? "constant 1000" : "POP");
      if (!operations(out, method).equals(expected)) throw new AssertionError(method);
      try {
        if (grid) StartupDevice.apply(name, out);
        else CampaignDevice.apply(LOADER, name, out);
        throw new AssertionError("Accepted missing operation");
      } catch (IllegalStateException expectedFailure) {
        if (!expectedFailure.getMessage().contains(grid ? "Unexpected RC10 device" : "Unknown encounter")) throw expectedFailure;
      }
      if (grid) {
        if (!operations(raw, "getTime").equals(operations(out, "getTime"))
            || !operations(raw, "main").equals(operations(out, "main")))
          throw new AssertionError("Grid benchmark changed");
        // CampaignBootCheck.premain installs these guards before the namespace repair.
        var type = Class.forName(name.replace('/', '.'), true, LOADER);
        if (type.getField("ticksPS").getLong(null) != 1000L) throw new AssertionError("Wrong timer scale");
        CampaignGuards.require(Class.forName(CampaignDevice.STATE.replace('/', '.'), false, LOADER));
      } else {
        prepare(out);
        var patched = CampaignPipelineCheck.verify(name, out, Path.of(args[0]));
        var routed = CampaignRandomCalls.apply(LOADER, name, patched);
        var guarded = new Monitor().transform(LOADER, name, null, null, routed == null ? patched : routed);
        if (guarded == null) throw new AssertionError("Missing monitor", Monitor.failure);
        var errors = CF.verify(guarded);
        if (!errors.isEmpty()) throw errors.getFirst();
        prepare(guarded);
      }
    }
    originalDevice();
    System.out.println("PASS campaign devices encounter=" + Boolean.getBoolean("encounter"));
  }
}
