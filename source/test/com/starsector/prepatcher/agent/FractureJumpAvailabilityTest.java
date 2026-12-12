package com.starsector.prepatcher.agent;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.NascentGravityWellAPI;
import com.fs.starfarer.api.impl.campaign.abilities.BaseAbilityPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.abilities.FractureJumpAbility;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import com.starsector.prepatcher.agent.campaign.FractureJumpAvailability;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.tree.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.campaign.FractureJumpAvailability.TARGET;
import static org.objectweb.asm.Opcodes.*;

/** Run with each RC10 API jar first on the game classpath. */
public final class FractureJumpAvailabilityTest {
  private static final String ID = "fractureJumpAvailability";
  private static final String STATUS = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;

  private static byte[] transform(byte[] input, String expected) {
    var envelope = new StructuralPatchEnvelope(null);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, null));
    System.clearProperty(STATUS);
    envelope.apply(state, ID, true, new FractureJumpAvailability());
    if (!envelope.validateFinalComposition(state)) throw new AssertionError("composition");
    envelope.finalizeAppliedPatches(state);
    if (!expected.equals(System.getProperty(STATUS)) || state.changed != expected.equals("APPLIED")
        || (!state.changed && state.bytes != input)) throw new AssertionError("expected " + expected);
    return state.bytes;
  }

  private static void reject(byte[] bytes, String name, Consumer<MethodNode> damage) {
    var node = readClass(bytes);
    damage.accept(node.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow());
    transform(writeClass(node), "SKIPPED_STRUCTURAL");
  }

  private static JumpInsnNode branch(MethodNode method, int opcode) {
    return (JumpInsnNode) meaningfulInstructions(method).stream()
        .filter(i -> i.getOpcode() == opcode).findFirst().orElseThrow();
  }

  private static <T> T mock(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  public static final class OverrideAbility extends FractureJumpAbility {
    public boolean called;
    @Override public NascentGravityWellAPI getNearestWell(float limit) {
      if (limit != 50 || called) throw new AssertionError("override arguments or cadence");
      called = true;
      return null;
    }
  }

  private static byte[] resource(String name) throws Exception {
    try (var in = FractureJumpAvailabilityTest.class.getResourceAsStream("/" + name + ".class")) {
      return in.readAllBytes();
    }
  }

  private static final class Loader extends ClassLoader {
    Class<?> define(byte[] bytes) { return defineClass(null, bytes, 0, bytes.length); }
  }

  private static BaseAbilityPlugin ability(Class<?> type, CampaignFleetAPI fleet) throws Exception {
    var instance = (BaseAbilityPlugin) type.getConstructor().newInstance();
    var entity = BaseAbilityPlugin.class.getDeclaredField("entity");
    entity.setAccessible(true);
    entity.set(instance, fleet);
    var spec = BaseAbilityPlugin.class.getDeclaredField("spec");
    spec.setAccessible(true);
    spec.set(instance, mock(AbilitySpecAPI.class, (p, method, args) -> 0f));
    return instance;
  }

  private static final class Well {
    final Vector2f point = new Vector2f();
    float radius;
    final NascentGravityWellAPI api = mock(NascentGravityWellAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getLocation" -> point;
      case "getRadius" -> radius;
      default -> throw new AssertionError(method);
    });
  }

  private static void differential(byte[] original, byte[] patched) throws Exception {
    var wells = new ArrayList<NascentGravityWellAPI>();
    var location = mock(LocationAPI.class, (p, method, args) -> {
      if (!method.getName().equals("getEntities") || args[0] != NascentGravityWellAPI.class)
        throw new AssertionError(method);
      return wells;
    });
    Vector2f player = new Vector2f();
    int[] reads = new int[2];
    var fleet = mock(CampaignFleetAPI.class, (p, method, args) -> switch (method.getName()) {
      case "isInHyperspace" -> true;
      case "isInHyperspaceTransition" -> false;
      case "getContainingLocation" -> location;
      case "getLocation" -> { reads[0]++; yield player; }
      case "getRadius" -> { reads[1]++; yield 42f; }
      default -> throw new AssertionError(method);
    });
    var before = ability(new Loader().define(original), fleet);
    var loader = new Loader();
    Class<?> type = loader.define(patched);
    var after = ability(type, fleet);
    var limitField = type.getField("NASCENT_JUMP_DIST");
    if (after.isUsable()) throw new AssertionError("empty");
    Well a = new Well(), b = new Well();
    a.radius = 45;
    b.radius = 46;
    a.point.set(137, 0.04f);
    b.point.x = -138;
    wells.addAll(List.of(a.api, b.api));
    if (!after.isUsable() || reads[0] != 1 || reads[1] != 1) throw new AssertionError("rounded first hit");
    var sub = ability(loader.define(resource(OverrideAbility.class.getName().replace('.', '/'))), fleet);
    if (sub.isUsable() || !sub.getClass().getField("called").getBoolean(sub)) throw new AssertionError("dispatch");
    limitField.setFloat(null, Math.nextDown(50f));
    if (after.isUsable() || reads[0] != 3 || reads[1] != 3) throw new AssertionError("miss");
    player.x = -1;
    if (!after.isUsable()) throw new AssertionError("fleet moved");
    b.point.x = 80000;
    if (after.isUsable()) throw new AssertionError("well moved");
    b.point.x = 0;
    limitField.setFloat(null, 100);
    if (!after.isUsable() || type.getMethod("getNearestWell", float.class).invoke(after, 100f) != b.api)
      throw new AssertionError("public search must still return closest");
    a.radius = -Float.MAX_VALUE;
    b.radius = Float.NaN;
    limitField.setFloat(null, Float.NaN);
    if (after.isUsable()) throw new AssertionError("MAX_VALUE and NaN cannot win");

    Random random = new Random(71);
    for (int i = 0; i < 20000; i++) {
      a.point.set(random.nextFloat() * 300, random.nextFloat() * 300);
      a.radius = random.nextFloat() * 120;
      b.point.set(Float.intBitsToFloat(random.nextInt()), Float.intBitsToFloat(random.nextInt()));
      b.radius = Float.intBitsToFloat(random.nextInt());
      float edge = Misc.getDistance(a.point, player) - (a.radius + 42f);
      float limit = switch (i % 6) {
        case 0 -> edge;
        case 1 -> Math.nextDown(edge);
        case 2 -> Math.nextUp(edge);
        case 3 -> Float.NaN;
        case 4 -> Float.POSITIVE_INFINITY;
        default -> Float.intBitsToFloat(random.nextInt());
      };
      limitField.setFloat(null, limit);
      before.getClass().getField("NASCENT_JUMP_DIST").setFloat(null, limit);
      if (before.isUsable() != after.isUsable()) throw new AssertionError("availability mismatch " + i);
    }
  }

  public static void main(String[] args) throws Exception {
    byte[] original = resource(TARGET);
    byte[] patched = transform(original, "APPLIED");
    verifyClass(patched);
    transform(patched, "ALREADY_APPLIED");
    var node = readClass(patched);
    var marker = findField(node, "smo$patched$" + ID);
    marker.value = "foreign";
    transform(writeClass(node), "SKIPPED_STRUCTURAL");
    node.fields.remove(marker);
    transform(writeClass(node), "SKIPPED_STRUCTURAL");
    var unrelated = readClass(original);
    unrelated.methods.stream().filter(m -> m.name.equals("isUsable")).findFirst().orElseThrow()
        .instructions.insert(new InsnNode(NOP));
    transform(writeClass(unrelated), "APPLIED");
    String first = "smo$firstAvailableWell";
    reject(original, "getNearestWell", m -> branch(m, IFGE).setOpcode(IFGT));
    reject(original, "isUsable", m -> ((FieldInsnNode) previousMeaningful(
        calls(m, INVOKEVIRTUAL, TARGET, "getNearestWell", null).get(0))).name = "FUEL_USE_MULT");
    reject(original, "isUsable", m -> {
      var receiver = previousMeaningful(previousMeaningful(calls(m, INVOKEVIRTUAL, TARGET, "getNearestWell", null).get(0)));
      var entry = new LabelNode();
      m.instructions.insertBefore(receiver, entry);
      branch(m, IFNE).label = entry;
    });
    reject(patched, "isUsable", m -> branch(m, IFNULL).setOpcode(IFNONNULL));
    reject(patched, first, m -> branch(m, IF_ACMPEQ).setOpcode(IF_ACMPNE));
    reject(patched, first, m -> branch(m, IFGT).label = branch(m, IFLE).label);
    reject(patched, first, m -> m.instructions.remove(calls(m, INVOKESTATIC, null, "sqrt", null).get(0)));
    reject(patched, first, m -> {
      var sqrt = calls(m, INVOKESTATIC, null, "sqrt", null).get(0);
      m.instructions.insert(sqrt, sqrt.clone(null));
    });
    for (String name : List.of("getNearestWell", first, "isUsable")) {
      reject(patched, name, m -> {
        var site = name.equals("isUsable") ? calls(m, INVOKESPECIAL, TARGET, first, null).get(0)
            : calls(m, INVOKEVIRTUAL, TARGET, "getFleet", null).get(0);
        m.instructions.insertBefore(site, new FrameNode(F_SAME, 0, null, 0, null));
      });
    }
    var sector = Global.getSector();
    var memory = mock(MemoryAPI.class, (p, method, arguments) -> false);
    Global.setSector(mock(SectorAPI.class, (p, method, arguments) -> memory));
    SettingsAPI previous = Global.getSettings();
    Global.setSettings(mock(SettingsAPI.class, (p, method, arguments) -> switch (method.getName()) {
      case "getBoolean" -> false;
      case "getColor" -> java.awt.Color.WHITE;
      case "getInt" -> 1;
      case "getFloat" -> 1f;
      default -> throw new AssertionError(method);
    }));
    try {
      differential(original, patched);
    } finally {
      Global.setSettings(previous);
      Global.setSector(sector);
    }
    System.out.println("OK fracture jump availability structural, repeat, frames, dispatch, live positions, 20000 differential");
  }
}
