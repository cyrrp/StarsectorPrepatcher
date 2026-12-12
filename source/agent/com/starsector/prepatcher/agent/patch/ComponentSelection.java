package com.starsector.prepatcher.agent.patch;

import static com.starsector.prepatcher.agent.bytecode.Contract.mismatch;
import static com.starsector.prepatcher.agent.bytecode.Names.HOOKS;

import com.starsector.prepatcher.agent.PrepatcherLog;
import com.starsector.prepatcher.agent.RoleBindings;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** Read-only selection before a shared mutation. Never retry a failed mutation with fewer bits. */
public final class ComponentSelection {
  private final ClassNode node;
  private final int requested;
  private final int owned;
  private final List<String> omissions = new ArrayList<>();
  private int selected;

  public ComponentSelection(ClassNode node, int requested, int owned) {
    this.node = node;
    this.requested = requested;
    this.owned = owned;
  }

  /** The dependent member is inspected against a verified prerequisite's post-state. */
  public void prerequisite(int bit) {
    if ((requested & bit) == 0) throw mismatch("Missing prerequisite bit " + bit + " in " + node.name);
    selected |= bit;
  }

  public void consider(int bit, StructuredPatch<?> patch, String... roles) {
    if ((requested & bit) == 0) return;
    for (String id : roles) {
      if (!RoleBindings.available(id)) {
        omissions.add(bit + " missing " + id);
        return;
      }
    }
    if ((owned & bit) == 0) {
      Match<?> match;
      try {
        match = patch.match(node);
      } catch (StructuralMismatchException ex) {
        omissions.add(bit + " " + ex.getMessage());
        return;
      } catch (AlreadyPatchedException ex) {
        throw mismatch("Unowned component " + bit + " in " + node.name);
      }
      if (match.alreadyApplied) throw mismatch("Unowned component " + bit + " in " + node.name);
      if (match.plan == null) {
        omissions.add(bit + " " + match.reason);
        return;
      }
    }
    selected |= bit;
  }

  public int finish(String id) {
    String detail = id + " in " + node.name + " requested=" + requested
        + " selected=" + selected + " omitted=" + omissions;
    if (selected == 0) throw mismatch(detail);
    if (selected != requested && owned == 0) PrepatcherLog.warn(detail);
    return selected;
  }

  public static void rejectHooks(ClassNode node, String... names) {
    List<String> forbidden = List.of(names);
    for (var method : node.methods) for (var insn : method.instructions) {
      if (insn instanceof MethodInsnNode call && call.owner.equals(HOOKS) && forbidden.contains(call.name))
        throw mismatch(node.name + " has an unowned " + call.name + " hook in " + method.name);
    }
  }
}
