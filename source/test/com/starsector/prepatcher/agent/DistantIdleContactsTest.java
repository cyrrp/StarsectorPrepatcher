package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.StarsectorPrepatcherDistantContacts;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.campaign.SensorContactIndicatorManager;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.starsector.prepatcher.agent.campaign.DistantIdleContacts;
import com.starsector.prepatcher.agent.presentation.FastForwardPresentationTransformer;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.tree.*;

public final class DistantIdleContactsTest {
  private static final String TARGET = PrepatcherTransformer.BASE_CAMPAIGN_ENTITY;
  private static final String ID = "distantIdleContacts";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);

  private static void check(boolean ok, String label) {
    if (!ok) throw new AssertionError(label);
  }

  private static byte[] apply(byte[] input, String expected) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, CONFIG));
    String status = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;
    System.clearProperty(status);
    envelope.apply(state, ID, true, new DistantIdleContacts(null));
    check(envelope.validateFinalComposition(state), "composition");
    envelope.finalizeAppliedPatches(state);
    check(expected.equals(System.getProperty(status)) && expected.equals("APPLIED") == state.changed,
        "expected " + expected + ", got " + System.getProperty(status));
    return state.bytes;
  }

  public static void main(String[] args) throws Exception {
    var ns = GameNamespace.current();
    try (var stream = ClassLoader.getSystemResourceAsStream(TARGET + ".class")) {
      var raw = ns.toCanonical(stream.readAllBytes());
      for (boolean wrapped : new boolean[]{false,true}) {
        var pre = new FastForwardPresentationTransformer(CONFIG);
        var input = wrapped ? pre.transformBytesForTest(TARGET, raw) : raw;
        var patched = apply(input, "APPLIED");
        apply(patched, "ALREADY_APPLIED");
        verifyClass(patched);
        VerifiedGameLoader.verify(TARGET, ns.toNative(patched));
        if (wrapped) check(pre.transformBytesForTest(TARGET, patched) == null, "presentation repeat");
        var extra = readClass(input);
        var method = requireMethod(extra, "advance", "(F)V");
        var contact = only(calls(method, INVOKEVIRTUAL, TARGET, "getSensorContactFader", null), ID);
        var resume = nextMeaningful(nextMeaningful(nextMeaningful(contact)));
        method.instructions.insertBefore(resume, new FrameNode(F_FULL, 2, new Object[]{TARGET, FLOAT}, 0, null));
        var framed = writeClass(extra);
        VerifiedGameLoader.verify(TARGET, ns.toNative(framed));
        apply(framed, "SKIPPED_STRUCTURAL");
        var node = readClass(patched);
        var advance = requireMethod(node, "advance", "(F)V");
        var hook = only(calls(advance, INVOKESTATIC, null, "advanceDistantContact", null), ID);
        var jump = (JumpInsnNode) nextMeaningful(hook);
        jump.setOpcode(IFEQ);
        apply(writeClass(node), "SKIPPED_STRUCTURAL");
        for (var bytes : List.of(input, patched)) {
          var damaged = readClass(bytes);
          var m = requireMethod(damaged, "advance", "(F)V");
          var getter = only(calls(m, INVOKEVIRTUAL, TARGET, "getContactIndicator", null), ID);
          ((VarInsnNode) nextMeaningful(getter)).var = 2;
          apply(writeClass(damaged), "SKIPPED_STRUCTURAL");
        }
      }
    }
    behavior();
    System.out.println("OK distant idle contact timers, active paths, presentation and rejection");
  }

  private static <T> T allocate(Class<T> type) throws Exception {
    var f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
    f.setAccessible(true);
    return type.cast(f.getType().getMethod("allocateInstance", Class.class).invoke(f.get(null), type));
  }

  private static void set(Class<?> owner, Object instance, String name, Object value) throws Exception {
    var field = owner.getDeclaredField(name);
    field.setAccessible(true);
    field.set(instance, value);
  }

  private static void behavior() throws Exception {
    var engine = allocate(CampaignEngine.class);
    var hyper = allocate(Hyperspace.class);
    var player = allocate(CampaignFleet.class);
    var base = BaseCampaignEntity.class;
    set(CampaignEngine.class, null, "instance", null);
    check(!StarsectorPrepatcherDistantContacts.advanceDistantContact(
        allocate(JumpPoint.class), .125f, null, null, null, null)
        && !CampaignEngine.hasInstance(), "detached point initialized campaign");
    set(CampaignEngine.class, null, "instance", engine);
    set(CampaignEngine.class, engine, "hyperspace", hyper);
    set(CampaignEngine.class, engine, "playerFleet", player);
    set(base, player, "containingLocation", hyper);
    set(base, player, "loc", new Vector2f());
    for (BaseCampaignEntity e : List.of(allocate(JumpPoint.class), allocate(NascentGravityWell.class))) {
      set(base, e, "containingLocation", hyper);
      var p = new Vector2f(6001f, 0f);
      set(base, e, "loc", p);
      var selection = allocate(base.getDeclaredField("selectionIndicator").getType());
      var fade = new Fader(0f, .1f, .1f);
      for (var f : selection.getClass().getDeclaredFields()) {
        if (f.getType() == Fader.class) set(selection.getClass(), selection, f.getName(), fade);
      }
      var m = new SensorContactIndicatorManager(e);
      var sensor = new Fader(1f, .1f, .1f);
      var contact = new Fader(1f, .1f, .1f);
      for (int i = 0; i <= 10; i++) {
        p.x = i == 1 ? 6000f : i == 2 ? Float.NaN : 6001f;
        set(base, e, "sensorProfile", i == 3 ? 1f : null);
        set(base, e, "discoverable", i == 4 ? Boolean.TRUE : null);
        set(m.getClass(), m, "sensorInds", i == 5 ? List.of() : null);
        set(m.getClass(), m, "prevLevel", i == 6 ? SectorEntityToken.VisibilityLevel.SENSOR_CONTACT : null);
        sensor.setBounceDown(i == 7);
        sensor.forceIn();
        contact.forceIn();
        if (i == 8) contact.fadeOut();
        if (i == 9) sensor.fadeOut();
        if (i == 10) fade.fadeIn();
        check(StarsectorPrepatcherDistantContacts.advanceDistantContact(e, .125f, m, sensor, contact, selection)
            == (i == 0), "contact guard " + i);
      }
      for (String timer : List.of("sinceLastNoticedPing", "sinceLastLostSightPing")) {
        var f = m.getClass().getDeclaredField(timer);
        f.setAccessible(true);
        check(f.getFloat(m) == .125f, timer);
      }
    }
  }
}
