package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Method;
import java.util.jar.JarFile;

public final class FrameCheck extends ClassLoader {
  private static final String STATE = "com/fs/starfarer/campaign/CampaignState";

  // Execute the installed CampaignState.advance through its first write to frame. Keep the
  // original local slot for amount and expose its value in place of the subsequent UI work.
  private Method reference(String jar) throws Exception {
    var cf = ClassFile.of();
    ClassModel state;
    try (var file = new JarFile(jar); var in = file.getInputStream(file.getJarEntry(STATE + ".class"))) {
      state = cf.parse(in.readAllBytes());
    }
    var descriptor = "(FLcom/fs/starfarer/util/o" + "O".repeat(255) + "/new;)V";
    var body = state.methods().stream()
        .filter(m -> m.methodName().equalsString("advance") && m.methodType().equalsString(descriptor)).findFirst()
        .orElseThrow().code().orElseThrow();
    checkFleetLoss((java.lang.classfile.attribute.CodeAttribute) body);
    byte[] code = cf.build(ClassDesc.of("OriginalFrame"), c -> c.withMethodBody("run",
        MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;F)F"), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, b -> {
          var target = b.newLabel();
          Label original = null;
          for (var element : body) {
            if (element instanceof BranchInstruction branch) {
              if (original != null) throw new AssertionError("Unexpected branch");
              original = branch.target();
              b.branch(branch.opcode(), target);
            } else if (element instanceof LabelTarget label && label.label() == original) {
              b.labelBinding(target);
            } else if (element instanceof Instruction i) {
              b.with(i);
              if (i instanceof FieldInstruction f && i.opcode() == Opcode.PUTSTATIC) {
                if (!f.owner().asInternalName().equals(STATE) || !f.name().equalsString("frame")
                    || !f.type().equalsString("J"))
                  throw new AssertionError(f);
                b.fload(1).freturn();
                return;
              }
            }
          }
          throw new AssertionError("Missing frame increment");
        }));
    return defineClass(null, code, 0, code.length).getMethod("run", Object.class, float.class);
  }

  // Execute the unmodified decision from CampaignState.advance on the same fixtures, with a
  // public stand-in for the private dialog body. Its side effects mark the chosen branch.
  private void checkFleetLoss(java.lang.classfile.attribute.CodeAttribute body) throws Exception {
    byte[] code = ClassFile.of().build(ClassDesc.of("OriginalFleetGate"), c -> c.withMethodBody("run",
        MethodTypeDesc.ofDescriptor("(L" + STATE + ";)V"), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, b -> {
          var targets = new java.util.HashMap<Integer, Label>();
          int pc = 0;
          for (var element : body) {
            if (!(element instanceof Instruction i)) continue;
            if (pc >= 1144) {
              var target = targets.remove(pc);
              if (target != null) b.labelBinding(target);
              if (pc == 1216) {
                if (!targets.isEmpty()) throw new AssertionError("Unexpected outgoing branch");
                b.return_();
                return;
              }
              if (i instanceof BranchInstruction jump) b.branch(jump.opcode(),
                  targets.computeIfAbsent(body.labelToBci(jump.target()), unused -> b.newLabel()));
              else b.with(i);
            }
            pc += i.sizeInBytes();
          }
          throw new AssertionError("Missing fleet check");
        }));
    var method = defineClass(null, code, 0, code.length).getMethod("run", CampaignState.class);
    for (int setup = 0; setup < 8; setup++) {
      String expected = fleetLoss(setup, method);
      String actual = fleetLoss(setup, null);
      if (!expected.equals(actual)) throw new AssertionError(setup + " " + expected + " != " + actual);
    }
    System.out.println("PASS RC10 fleet eligibility and shuttle dispatch, 8 combinations");
  }

  private static String fleetLoss(int setup, Method reference) throws Exception {
    var state = new CampaignState();
    var engine = state.engine = new CampaignEngine();
    var fleet = engine.getPlayerFleet();
    fleet.usable = (setup & 1) != 0;
    engine.paused = (setup & 2) != 0;
    if ((setup & 4) != 0) state.dialogType = CampaignState.o.OTHER;
    if (reference == null) new CampaignFrame(engine).resolveFleet(state);
    else reference.invoke(null, state);
    return fleet.trace + "/" + engine.paused + "/" + state.dialogType;
  }

  private static void reject(CampaignFrame frame, int next) {
    long before = CampaignState.frame;
    try {
      frame.begin(next, 1f / 60);
      throw new AssertionError("Unexpected step accepted");
    } catch (IllegalStateException expected) {
      if (CampaignState.frame != before) throw new AssertionError("Rejected frame changed the clock");
    }
  }

  public static void main(String[] args) throws Exception {
    var reference = new FrameCheck().reference(args[0]);
    CampaignState.frame = 51;
    var engine = new CampaignEngine();
    var frame = new CampaignFrame(engine);
    int tick = 0;
    for (float amount : new float[]{1f / 60, 1f / 30, 0f, 0.1f, 3f, 1f / 60}) {
      long before = CampaignState.frame;
      float expected = (float) reference.invoke(null, null, amount);
      long after = CampaignState.frame;
      CampaignState.frame = before;
      engine.paused = true;
      reject(frame, tick + 1);
      engine.paused = false;
      reject(frame, tick);
      reject(frame, tick + 2);
      if (frame.begin(++tick, amount) != expected || CampaignState.frame != after || after != before + 1)
        throw new AssertionError("Prologue mismatch");
    }
    var fresh = new CampaignFrame(new CampaignEngine());
    reject(frame, tick + 1);
    fresh.begin(1, 1f / 60);
    if (CampaignState.frame != 58) throw new AssertionError("Sector change reset the process clock");
    com.fs.starfarer.api.Global.sector = engine;
    reject(fresh, 2);
    com.fs.starfarer.api.Global.sector = CampaignEngine.getInstance();
    CampaignState.frame++;
    reject(fresh, 2);
    CampaignState.frame--;
    CampaignEngine.resetInstance();
    reject(fresh, 2);
    if (CampaignEngine.hasInstance()) throw new AssertionError("Unexpected sector after reset");
    System.out.println("PASS CampaignState prologue, pause, duplicate, skipped, stale and external frames");
  }
}
