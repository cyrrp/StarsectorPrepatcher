package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.tree.*;

/** Notify the current hyperspace pass of changes that cannot wait for the next projection. */
public final class PointGroupWakeups implements StructuredPatch<List<MethodNode>> {
  public static final String TOKEN = "com/fs/starfarer/campaign/BaseLocation$LocationToken";
  static final String RUNTIME = "com/fs/starfarer/api/StarsectorPrepatcherPointGroups";
  private static final String DESC = "(Ljava/lang/Object;)V";
  private static final String MOVE = "setLocation(FF)V";

  private static String hook(MethodNode method) {
    return switch (method.name) {
      case "setLocation" -> "moved";
      case "setMemory", "setOrbit" -> "rebind";
      default -> "touch";
    };
  }

  @Override
  public Match<List<MethodNode>> match(ClassNode node) {
    var signatures = switch (node.name) {
      case TOKEN -> List.of(MOVE);
      case JUMP_POINT -> List.of("open()V", "close()V");
      case MEMORY -> List.of("expire(Ljava/lang/String;F)V", "addRequired(Ljava/lang/String;Ljava/lang/String;)V");
      case BASE_CAMPAIGN_ENTITY -> List.of(MOVE, "getScripts()Ljava/util/List;",
          "addScript(Lcom/fs/starfarer/api/EveryFrameScript;)V", "setExpired(Z)V",
          "setDiscoverable(Ljava/lang/Boolean;)V", "setSensorProfile(Ljava/lang/Float;)V",
          "setSensorStrength(Ljava/lang/Float;)V", "setMemory(Lcom/fs/starfarer/api/campaign/rules/MemoryAPI;)V",
          "setMarket(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;)V", "setOrbit(Lcom/fs/starfarer/api/campaign/OrbitAPI;)V",
          "addFloatingText(Ljava/lang/String;Ljava/awt/Color;F)V", "addFloatingText(Ljava/lang/String;Ljava/awt/Color;FZ)V");
      default -> throw mismatch("unknown point wakeup source " + node.name);
    };
    int installed = countCalls(node, -1, RUNTIME, null, null);
    if (installed != 0) requireCount("point wakeups", installed, signatures.size());
    var methods = new ArrayList<MethodNode>();
    for (String sig : signatures) {
      int pos = sig.indexOf('(');
      var method = requireMethod(node, sig.substring(0, pos), sig.substring(pos));
      if ((method.access & (ACC_STATIC | ACC_NATIVE | ACC_ABSTRACT)) != 0) throw mismatch("wakeup target " + sig);
      if (installed != 0) {
        var entry = firstExecutable(method);
        requireVar(entry, ALOAD, 0, sig);
        requireCall(asMethod(nextMeaningful(entry), sig), INVOKESTATIC, RUNTIME, hook(method), DESC, sig);
      }
      methods.add(method);
    }
    return installed == 0 ? Match.plan(methods) : Match.alreadyApplied("point wakeup sources verified");
  }

  @Override
  public PatchReport mutate(List<MethodNode> methods) {
    for (var method : methods) {
      var notify = new InsnList();
      notify.add(new VarInsnNode(ALOAD, 0));
      notify.add(new MethodInsnNode(INVOKESTATIC, RUNTIME, hook(method), DESC, false));
      method.instructions.insert(notify);
    }
    var report = new PatchReport();
    report.add("hyperspace point wakeups", methods.size());
    return report;
  }
}
