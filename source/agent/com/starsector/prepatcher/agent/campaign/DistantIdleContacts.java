package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.readClass;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.io.IOException;
import java.util.List;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Guard only the four consecutive visual calls. The memory and script paths stay reachable. */
public final class DistantIdleContacts implements StructuredPatch<DistantIdleContacts.Plan> {
  private static final String ENTITY = "com/fs/starfarer/campaign/BaseCampaignEntity";
  private static final String MANAGER = StaticSensorContacts.TARGET;
  private static final String FADER = "com/fs/graphics/util/Fader";
  private static final String PRESENT = "com/fs/starfarer/api/StarsectorPrepatcherPresentationHooks";
  private static final String HOOK = "advanceDistantContact";
  private static final String HOOKS = "com/fs/starfarer/api/StarsectorPrepatcherDistantContacts";
  private static final String DESC = "(L" + ENTITY + ";FL" + MANAGER + ";L" + FADER + ";L" + FADER + ";Ljava/lang/Object;)Z";
  private static final String LABEL = "distant idle contacts";
  private final ClassLoader resources;

  public DistantIdleContacts(ClassLoader loader) {
    resources = loader != null ? loader : ClassLoader.getSystemClassLoader();
  }

  record Plan(MethodNode method, AbstractInsnNode first, AbstractInsnNode last, String selection) {}

  private ClassNode resource(String owner) {
    try (var stream = resources.getResourceAsStream(owner + ".class")) {
      if (stream == null) throw mismatch("missing " + owner);
      return readClass(stream.readAllBytes());
    } catch (IOException e) {
      throw mismatch("unreadable " + owner);
    }
  }

  private void dependencies() {
    // Use the same timer, discovery and full-detail contract as the manager patch.
    new StaticSensorContacts().match(resource(MANAGER));
    // Class resources still use the native selection class name.
    var field = uniqueField(resource(ENTITY), "selectionIndicator");
    if (field == null) throw mismatch("missing selection indicator");
    var view = resource(Type.getType(field.desc).getInternalName());
    requireCount("selection fader", (int) view.fields.stream()
        .filter(f -> (f.access & ACC_STATIC) == 0 && f.desc.equals("L" + FADER + ";")).count(), 1);
  }

  private static List<String> fields() {
    return List.of("scim", "sensorFader", "sensorContactFader", "selectionIndicator");
  }

  private static String descriptor(String field, String view) {
    return switch (field) {
      case "scim" -> "L" + MANAGER + ";";
      case "selectionIndicator" -> view;
      default -> "L" + FADER + ";";
    };
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    var m = requireMethod(node, "advance", "(F)V");
    var view = uniqueField(node, "selectionIndicator");
    if (!node.name.equals(ENTITY) || m.access != ACC_PUBLIC || view == null ||
        !view.desc.startsWith("Lcom/fs/starfarer/campaign/ui/")) throw mismatch(LABEL);
    for (String name : fields()) {
      var field = uniqueField(node, name);
      if (field == null || (field.access & ACC_STATIC) != 0 || !field.desc.equals(descriptor(name, view.desc)))
        throw mismatch("changed " + name);
    }
    dependencies();
    var code = java.util.Arrays.stream(m.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
    var contact = only(calls(m, INVOKEVIRTUAL, MANAGER, "advance", "(F)V"), LABEL);
    int at = code.indexOf(contact) - 3;
    if (at < 0 || at + 17 >= code.size()) throw mismatch(LABEL);
    String[] receivers = {"getContactIndicator", "selectionIndicator", "getSensorFader", "getSensorContactFader"};
    for (int j = 0; j < 4; j++) {
      int i = at + j * 4;
      requireVar(code.get(i), ALOAD, 0, LABEL);
      requireVar(code.get(i+2), FLOAD, 1, LABEL);
      if (j == 1) requireField(code.get(i+1), GETFIELD, ENTITY, receivers[j], view.desc, LABEL);
      else requireCall(asMethod(code.get(i+1), LABEL), INVOKEVIRTUAL, ENTITY, receivers[j],
          "()L" + (j == 0 ? MANAGER : FADER) + ";", LABEL);
      if (j == 0) continue;
      var call = asMethod(code.get(i+3), LABEL);
      if (call.getOpcode() == INVOKESTATIC) {
        requireCall(call, INVOKESTATIC, PRESENT, j == 1 ? "advanceSelectionIndicator" : "advanceSensorFader",
            "(L" + (j == 1 ? "java/lang/Object" : FADER) + ";F)V", LABEL);
      } else {
        requireCall(call, INVOKEVIRTUAL, j == 1 ? Type.getType(view.desc).getInternalName() : FADER,
            j == 1 ? "new" : "advance", "(F)V", LABEL);
      }
    }
    requireVar(code.get(at+16), ALOAD, 0, LABEL);
    requireField(code.get(at+17), GETFIELD, ENTITY, "memory", "Lcom/fs/starfarer/campaign/rules/Memory;", LABEL);
    var plan = new Plan(m, code.get(at), code.get(at+15), view.desc);
    var hooks = calls(m, INVOKESTATIC, HOOKS, HOOK, DESC);
    // Both paths meet immediately before the memory load. A second frame at this
    // offset, or a frame that introduces live locals inside the block, is unsafe.
    var resume = code.get(at+16);
    if (hooks.isEmpty()) {
      checkFrames(plan.first, resume, null);
      if (hasExternalControlFlowEntry(m, plan.first, plan.last)) throw mismatch("split visual calls");
      return Match.plan(plan);
    }
    var hook = only(hooks, LABEL);
    int i = at - 12;
    if (i < 0 || code.get(at-2) != hook) throw mismatch("misplaced contact guard");
    var first = code.get(i);
    requireVar(code.get(i++), ALOAD, 0, LABEL);
    requireVar(code.get(i++), FLOAD, 1, LABEL);
    for (String name : fields()) {
      requireVar(code.get(i++), ALOAD, 0, LABEL);
      requireField(code.get(i++), GETFIELD, ENTITY, name, descriptor(name, view.desc), LABEL);
    }
    var end = requireJump(code.get(at-1), IFNE, LABEL).label;
    if (nextMeaningful(end) != resume || hasExternalControlFlowEntry(m, first, plan.last)
        || !(end.getNext() instanceof FrameNode frame) || !(frame.type == F_FULL || frame.type == F_NEW)
        || !List.of(ENTITY, FLOAT).equals(frame.local) || !frame.stack.isEmpty())
      throw mismatch("changed contact continuation");
    checkFrames(first, resume, frame);
    return Match.alreadyApplied(LABEL);
  }

  private static void checkFrames(AbstractInsnNode first, AbstractInsnNode resume, FrameNode allowed) {
    for (var n = first; n != resume; n = n.getNext()) {
      if (n instanceof FrameNode && n != allowed) throw mismatch("unexpected contact frame");
    }
  }

  @Override
  public PatchReport mutate(Plan plan) {
    var end = new LabelNode();
    var guard = new InsnList();
    guard.add(new VarInsnNode(ALOAD, 0));
    guard.add(new VarInsnNode(FLOAD, 1));
    for (String name : fields()) {
      guard.add(new VarInsnNode(ALOAD, 0));
      guard.add(new FieldInsnNode(GETFIELD, ENTITY, name, descriptor(name, plan.selection)));
    }
    guard.add(new MethodInsnNode(INVOKESTATIC, HOOKS, HOOK, DESC, false));
    guard.add(new JumpInsnNode(IFNE, end));
    var m = plan.method;
    m.instructions.insertBefore(plan.first, guard);
    m.instructions.insert(plan.last, end);
    m.instructions.insert(end, new FrameNode(F_FULL, 2, new Object[]{ENTITY, FLOAT}, 0, null));
    m.maxStack = Math.max(m.maxStack, 6);
    var result = new PatchReport();
    result.add(LABEL, 1);
    return result;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch(LABEL);
  }
}
