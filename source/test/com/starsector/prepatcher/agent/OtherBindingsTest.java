package com.starsector.prepatcher.agent;

import static org.objectweb.asm.Opcodes.*;

import java.util.Map;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** None of the candidate names are the logical spellings used by the matchers. */
public final class OtherBindingsTest {
  public static void main(String[] args) {
    icon();
    segment();
    survey();
    System.out.println("OK icon, arrow segment and survey member discovery, near matches and ambiguity");
  }

  private static void icon() {
    String token = "Lcom/fs/starfarer/api/campaign/SectorEntityToken;";
    ClassNode render = type("fixture/Renderer");
    ClassNode icon = type("fixture/Marker");
    var classes = Map.of(icon.name, icon);
    MethodNode draw = method(render, "renderStuff", "(FZ)V");
    MethodNode label = method(render, "getTextAlignmentFor", "(Lfixture/Marker;)Lcom/fs/starfarer/api/ui/Alignment;");
    MethodNode getter = method(icon, "obtain", "()" + token);
    call(draw, INVOKEVIRTUAL, icon.name, getter.name, getter.desc);
    call(label, INVOKEVIRTUAL, icon.name, getter.name, getter.desc);
    Runnable resolve = () -> OtherBindings.iconGetter(render, classes::get);
    reject("NO_MATCH", resolve);
    method(icon, "<init>", "(L" + render.name + ";" + token + ")V");
    var result = OtherBindings.iconGetter(render, classes::get);
    if (!result.owner.equals(icon.name) || !result.name.equals(getter.name)) throw new AssertionError();
    label.instructions.clear();
    resolve.run();
    method(icon, "another", getter.desc);
    call(label, INVOKEVIRTUAL, icon.name, "another", getter.desc);
    reject("AMBIGUOUS", resolve);
  }

  private static void segment() {
    ClassNode arrows = type("fixture/Arrows");
    var draw = method(arrows, "drawRoutes", "(FF)V");
    var segment = method(arrows, "stroke",
        "(Lorg/lwjgl/util/vector/Vector2f;Lorg/lwjgl/util/vector/Vector2f;FLjava/awt/Color;F)V");
    call(draw, INVOKESTATIC, arrows.name, segment.name, segment.desc);
    Runnable resolve = () -> OtherBindings.arrowSegment(arrows, draw.name);
    reject("NO_MATCH", resolve);
    segment.access |= ACC_STATIC;
    if (!OtherBindings.arrowSegment(arrows, draw.name).equals(segment.name)) throw new AssertionError();
    method(arrows, "second", segment.desc).access |= ACC_STATIC;
    call(draw, INVOKESTATIC, arrows.name, "second", segment.desc);
    reject("AMBIGUOUS", resolve);
  }

  private static void survey() {
    ClassNode panel = type(PrepatcherTransformer.PLANET_SURVEY_PANEL);
    var before = method(panel, "before", "(Ljava/lang/String;Z)V");
    surveyCall(before, FCONST_1);
    Runnable resolve = () -> OtherBindings.surveyEvent(panel);
    reject("NO_MATCH", resolve);
    var event = method(panel, "create", before.desc);
    surveyCall(event, FCONST_0);
    if (!OtherBindings.surveyEvent(panel).equals(event.name)) throw new AssertionError();
    surveyCall(method(panel, "duplicate", event.desc), FCONST_0);
    reject("AMBIGUOUS", resolve);
  }

  private static void surveyCall(MethodNode m, int amount) {
    m.instructions.add(new VarInsnNode(ALOAD, 4));
    m.instructions.add(new InsnNode(amount));
    call(m, INVOKEINTERFACE, "com/fs/starfarer/api/campaign/econ/MarketAPI", "advance", "(F)V");
  }

  private static void reject(String reason, Runnable resolve) {
    try {
      resolve.run();
      throw new AssertionError("Expected " + reason);
    } catch (IllegalStateException expected) {
      if (!expected.getMessage().startsWith(reason)) throw expected;
    }
  }

  private static ClassNode type(String name) {
    ClassNode node = new ClassNode();
    node.name = name;
    return node;
  }

  private static MethodNode method(ClassNode owner, String name, String descriptor) {
    MethodNode m = new MethodNode(ACC_PUBLIC, name, descriptor, null, null);
    owner.methods.add(m);
    return m;
  }

  private static void call(MethodNode m, int opcode, String owner, String name, String desc) {
    m.instructions.add(new MethodInsnNode(opcode, owner, name, desc, opcode == INVOKEINTERFACE));
  }
}
