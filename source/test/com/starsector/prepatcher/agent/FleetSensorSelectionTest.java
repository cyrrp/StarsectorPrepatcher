package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.requireMethod;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.campaign.FleetSensorSelection;
import com.starsector.prepatcher.agent.presentation.FastForwardPresentationTransformer;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;

public final class FleetSensorSelectionTest {
  private static final String FLEET = "com/fs/starfarer/campaign/fleet/CampaignFleet";
  private static final String UTILS = "com/fs/starfarer/prototype/Utils";
  private static final String ID = "fleetSensorSelection";
  private static final String RANK = "smo$sensorRank";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);

  public static void main(String[] args) throws Throwable {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    for (String path : args) {
      try (var jar = new JarFile(path)) {
        byte[] fleet = jar.getInputStream(jar.getJarEntry(FLEET + ".class")).readAllBytes();
        byte[] utils = jar.getInputStream(jar.getJarEntry(UTILS + ".class")).readAllBytes();
        byte[] patched = apply(fleet, "APPLIED");
        apply(patched, "ALREADY_APPLIED");
        VerifiedGameLoader.verify(FLEET, patched);
        intermediateFrames(fleet, false);
        intermediateFrames(patched, true);
        var ns = GameNamespace.from(RoleBindings.discover(Path.of(path).toAbsolutePath().getParent()));
        var presentation = new FastForwardPresentationTransformer(CONFIG);
        byte[] composed = apply(presentation.transformBytesForTest(FLEET, ns.toCanonical(fleet)), "APPLIED");
        byte[] nativeComposed = ns.toNative(composed);
        VerifiedGameLoader.verify(FLEET, nativeComposed);
        composed = ns.toCanonical(nativeComposed);
        if (presentation.transformBytesForTest(FLEET, composed) != null) throw new AssertionError("presentation");
        apply(composed, "ALREADY_APPLIED");
        damage(fleet, patched);
        parity(readClass(patched), readClass(utils));
        System.out.println("OK fleet sensor selection " + path);
      }
    }
  }

  private static void intermediateFrames(byte[] input, boolean patched) {
    for (int i = 0; i < 2; i++) {
      var node = readClass(input);
      var counts = requireMethod(node, "updateCounts", "()V");
      var site = calls(counts, INVOKESTATIC, patched ? FLEET : UTILS, patched ? RANK : null,
          patched ? "([FI)I" : "([FI)F").get(i);
      var size = previousMeaningful(previousMeaningful(previousMeaningful(site)));
      if (size.getOpcode() != ARRAYLENGTH) throw new AssertionError("sensor length");
      // RC10 locals at the two selections. The second keeps the profile threshold and count.
      Object[] locals = {FLEET, FLOAT, FLOAT, INTEGER, "[F", "[F", INTEGER, INTEGER, FLOAT, INTEGER};
      Object[] stack = {"[F", "[F"};
      counts.instructions.insertBefore(previousMeaningful(size),
          new FrameNode(F_FULL, i == 0 ? 8 : 10, locals, patched ? 2 : 1, stack));
      byte[] framed = writeClass(node);
      VerifiedGameLoader.verify(FLEET, framed);
      apply(framed, "SKIPPED_STRUCTURAL");
    }
  }

  private static byte[] apply(byte[] input, String expected) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(FLEET, input,
        PresentationStructuralContract.inspect(FLEET, input, CONFIG));
    String status = "starsector.prepatcher.patchStatus." + FLEET.replace('/', '.') + "." + ID;
    System.clearProperty(status);
    envelope.apply(state, ID, true, new FleetSensorSelection());
    if (!envelope.validateFinalComposition(state)) throw new AssertionError("composition");
    envelope.finalizeAppliedPatches(state);
    if (!expected.equals(System.getProperty(status)) || expected.equals("APPLIED") != state.changed
        || (!state.changed && state.bytes != input)) throw new AssertionError("expected " + expected);
    return state.bytes;
  }

  private static void damage(byte[] fleet, byte[] patched) {
    for (int i = 0; i < 2; i++) {
      ClassNode node = readClass(fleet);
      var counts = requireMethod(node, "updateCounts", "()V");
      calls(counts, INVOKESTATIC, UTILS, null, "([FI)F").get(i).name = "other";
      apply(writeClass(node), "SKIPPED_STRUCTURAL");
      node = readClass(patched);
      counts = requireMethod(node, "updateCounts", "()V");
      var rank = calls(counts, INVOKESTATIC, FLEET, RANK, null).get(i);
      counts.instructions.set(previousMeaningful(rank), new InsnNode(IADD));
      apply(writeClass(node), "SKIPPED_STRUCTURAL");
    }
    var node = readClass(fleet);
    var counts = requireMethod(node, "updateCounts", "()V");
    var sites = calls(counts, INVOKESTATIC, UTILS, null, "([FI)F");
    sites.forEach(call -> call.name = "renamedSelector");
    apply(writeClass(node), "APPLIED");
    sites.get(0).owner = "other/Utils";
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
    sites.get(0).owner = UTILS;
    var extra = new InsnList();
    extra.add(new InsnNode(ACONST_NULL));
    extra.add(new InsnNode(ICONST_0));
    extra.add(sites.get(0).clone(null));
    extra.add(new InsnNode(POP));
    counts.instructions.insert(sites.get(1), extra);
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
    node = readClass(patched);
    var branches = meaningfulInstructions(requireMethod(node, RANK, "([FI)I")).stream()
        .filter(n -> n.getOpcode() == IF_ICMPGE).map(JumpInsnNode.class::cast).toList();
    branches.get(0).label = branches.get(1).label;
    verifyClass(writeClass(node));
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
    node = readClass(patched);
    findField(node, "smo$patched$" + ID).value = "foreign";
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
    node.fields.remove(findField(node, "smo$patched$" + ID));
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
    node = readClass(fleet);
    node.methods.add(requireMethod(node, "updateCounts", "()V"));
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
  }

  // Load just the real selector and the serialized injected helper, without initializing the game.
  private static void parity(ClassNode fleet, ClassNode utils) throws Throwable {
    var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
    writer.visit(V17, ACC_PUBLIC, "com/starsector/prepatcher/agent/SensorProbe", null, "java/lang/Object", null);
    var selector = calls(requireMethod(fleet, "updateCounts", "()V"), INVOKESTATIC, UTILS, null, "([FI)F").get(0);
    requireMethod(utils, selector.name, selector.desc).accept(writer);
    requireMethod(fleet, RANK, "([FI)I").accept(writer);
    var lookup = MethodHandles.lookup().defineHiddenClass(writer.toByteArray(), true);
    var select = lookup.findStatic(lookup.lookupClass(), selector.name,
        MethodType.methodType(float.class, float[].class, int.class));
    var rank = lookup.findStatic(lookup.lookupClass(), RANK, MethodType.methodType(int.class, float[].class, int.class));
    if ((int) rank.invokeExact((float[]) null, 2) != 2
        || (int) rank.invokeExact(new float[]{Float.NaN, Float.NaN}, 1) != 1)
      throw new AssertionError("null or NaN rank");
    Random random = new Random(71);
    for (int n : new int[]{0, 1, 2, 5, 6, 30, 240}) {
      for (int mode = 0; mode < 10; mode++) {
        float[] values = new float[n];
        for (int i = 0; i < n; i++) values[i] = switch (mode) {
          case 0 -> 100f;
          case 1 -> -0f;
          case 2 -> Float.POSITIVE_INFINITY;
          case 3 -> i == n - 1 ? -0f : 0f;
          case 4 -> i == n - 1 ? 1f : .1f;
          case 5 -> random.nextInt(5);
          default -> Math.scalb(random.nextFloat() - .5f, random.nextInt(80));
        };
        for (int k = -1; k <= n + 1; k++) {
          int adjusted = (int) rank.invokeExact(values, k);
          if (mode < 3 && k > 0 && k < n && adjusted != 0) throw new AssertionError("uniform rank");
          if ((mode == 3 || k < 0 || k >= n) && adjusted != k) throw new AssertionError("mixed zero or invalid rank");
          float[] a = values.clone(), b = values.clone();
          float x = (float) select.invokeExact(a, k), y = (float) select.invokeExact(b, adjusted);
          if (!Arrays.equals(a, b) || Float.floatToRawIntBits(x) != Float.floatToRawIntBits(y)
              || sum(a, x, n - k) != sum(b, y, n - k)) throw new AssertionError(n + "/" + mode + "/" + k);
        }
      }
    }
  }

  private static int sum(float[] values, float threshold, int count) {
    int above = 0;
    float total = 0;
    for (float value : values) if (value > threshold) {
      above++;
      total += value;
    }
    if (above < count) total += (count - above) * threshold;
    return Float.floatToRawIntBits(total);
  }
}
