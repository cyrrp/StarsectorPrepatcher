package com.starsector.prepatcher.agent;

import static org.objectweb.asm.Opcodes.*;

import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Resolve the members used by map scratch checks, Intel reconciliation and the survey barrier. */
final class OtherBindings {
  private static final String ICON = "com/fs/starfarer/coreui/oOOO/B";
  private static final String TOKEN = "Lcom/fs/starfarer/api/campaign/SectorEntityToken;";
  private static final String SEGMENT =
      "(Lorg/lwjgl/util/vector/Vector2f;Lorg/lwjgl/util/vector/Vector2f;FLjava/awt/Color;F)V";
  private static final String SURVEY = "com/fs/starfarer/campaign/ui/marketinfo/PlanetSurveyPanel";
  private static final String SURVEY_DESC = "(Ljava/lang/String;Z)V";

  private OtherBindings() {}

  static void discover(RoleBindings b) {
    b.reserveClass(ICON);
    b.reserveMethod(ICON, "õ00000", "()" + TOKEN);
    b.reserveMethod(RoleBindings.ARROWS, "o00000", SEGMENT);
    b.reserveMethod(SURVEY, "Ò00000", SURVEY_DESC);
    b.group("map.icon.entity", () -> {
      String[] render = require(b, "map.render");
      MethodInsnNode getter = iconGetter(b.node(render[0]), b::node);
      b.bindClass("map.icon", ICON, getter.owner);
      b.bindMethod("map.icon.entity", ICON, "õ00000", "()" + TOKEN, getter.name);
    });
    b.group("map.arrows.segment", () -> {
      String[] draw = require(b, "map.arrows.draw");
      b.bindMethod("map.arrows.segment", RoleBindings.ARROWS, "o00000", SEGMENT,
          arrowSegment(b.node(draw[0]), draw[1]));
    });
    b.group("market.survey", () ->
        b.bindMethod("market.survey", SURVEY, "Ò00000", SURVEY_DESC, surveyEvent(b.node(SURVEY))));
  }

  private static String[] require(RoleBindings b, String role) {
    String[] value = b.role(role);
    if (value == null) throw new IllegalStateException("DEPENDENCY " + role);
    return value;
  }

  // Both drawing and label alignment consume the icon. Repeated reads of one member
  // are the same evidence, whereas two different getters cannot identify one role.
  static MethodInsnNode iconGetter(ClassNode render, java.util.function.Function<String, ClassNode> lookup) {
    List<MethodInsnNode> getters = new ArrayList<>();
    String constructor = "(L" + render.name + ";" + TOKEN + ")V";
    for (MethodNode m : render.methods) {
      if (!m.name.equals("getTextAlignmentFor") && !m.name.equals("renderStuff")) continue;
      for (AbstractInsnNode n : m.instructions) {
        if (!(n instanceof MethodInsnNode call) || call.getOpcode() != INVOKEVIRTUAL
            || !call.desc.equals("()" + TOKEN)) continue;
        if (getters.stream().anyMatch(g -> g.owner.equals(call.owner) && g.name.equals(call.name))) continue;
        ClassNode icon = lookup.apply(call.owner);
        if (icon == null || !declares(icon, "<init>", constructor, false)
            || !declares(icon, call.name, call.desc, false)) continue;
        getters.add(call);
      }
    }
    return unique(getters);
  }

  static String arrowSegment(ClassNode arrows, String drawName) {
    List<String> segments = new ArrayList<>();
    for (MethodNode m : arrows.methods) {
      if (!m.name.equals(drawName) || !m.desc.equals("(FF)V")) continue;
      for (AbstractInsnNode n : m.instructions) {
        if (n instanceof MethodInsnNode call && call.getOpcode() == INVOKESTATIC
            && call.owner.equals(arrows.name) && call.desc.equals(SEGMENT)
            && declares(arrows, call.name, call.desc, true)) segments.add(call.name);
      }
    }
    return unique(segments);
  }

  private static boolean declares(ClassNode owner, String name, String desc, boolean isStatic) {
    return owner.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(desc)
        && ((m.access & ACC_STATIC) != 0) == isStatic).count() == 1;
  }

  static String surveyEvent(ClassNode survey) {
    List<String> events = new ArrayList<>();
    if (survey != null) for (MethodNode m : survey.methods) {
      if (!m.desc.equals(SURVEY_DESC)) continue;
      for (AbstractInsnNode n : m.instructions) {
        if (!(n instanceof MethodInsnNode call) || call.getOpcode() != INVOKEINTERFACE
            || !call.owner.equals("com/fs/starfarer/api/campaign/econ/MarketAPI")
            || !call.name.equals("advance") || !call.desc.equals("(F)V")) continue;
        AbstractInsnNode zero = previous(call);
        if (zero != null && zero.getOpcode() == FCONST_0 && previous(zero) instanceof VarInsnNode market
            && market.getOpcode() == ALOAD && market.var == 4) events.add(m.name);
      }
    }
    return unique(events);
  }

  private static AbstractInsnNode previous(AbstractInsnNode node) {
    do node = node.getPrevious(); while (node != null && node.getOpcode() < 0);
    return node;
  }

  private static <T> T unique(List<T> candidates) {
    if (candidates.isEmpty()) throw new IllegalStateException("NO_MATCH");
    if (candidates.size() > 1) throw new IllegalStateException("AMBIGUOUS " + candidates.size());
    return candidates.get(0);
  }
}
