package com.starsector.prepatcher.agent.economy;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.MARKET;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Mutations.removeInstructionRange;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.economy.MarketAdvance.marketAdvanceSemanticBody;
import static com.starsector.prepatcher.agent.economy.MarketPersistentSnapshots.*;
import static org.objectweb.asm.Opcodes.*;

/** Four callback loops in the semantic body, after the snapshot producers have been installed. */
final class MarketAdvanceIteration implements StructuredPatch<MarketAdvanceIteration.Plan> {
  private static final String RUNTIME = "com/fs/starfarer/api/StarsectorPrepatcherMarketIteration";
  private static final String SNAPSHOT = "(Ljava/util/Collection;)Ljava/util/ArrayList;";
  private static final String ECON = "com/fs/starfarer/api/campaign/econ/";
  private static final String ITERATOR = "java/util/Iterator";

  private record Walk(String name, String collection, String accessor, String element, String plugin) {
    String descriptor() { return "(L" + collection + ";F)V"; }
    String callback() { return plugin == null ? element : plugin; }
  }

  private static final Walk CONDITIONS = new Walk("conditions", "java/util/ArrayList", MARKET_CONDITIONS_ACCESSOR,
      ECON + "MarketConditionAPI", ECON + "MarketConditionPlugin");
  private static final Walk PEOPLE = new Walk("people", "java/util/Set", null, "com/fs/starfarer/rpg/Person", null);
  private static final List<Walk> WALKS = List.of(CONDITIONS,
      new Walk("submarkets", "java/util/List", null, "com/fs/starfarer/campaign/econ/Submarket",
          "com/fs/starfarer/api/campaign/SubmarketPlugin"),
      PEOPLE,
      new Walk("industries", "java/util/ArrayList", MARKET_INDUSTRIES_ACCESSOR, ECON + "Industry", null));

  private record Site(Walk walk, AbstractInsnNode start, AbstractInsnNode end) {}
  record Plan(MethodNode body, List<Site> sites) {}

  static void requireAbsent(ClassNode node) {
    requireCount("unowned Market iteration calls", countCalls(node, -1, RUNTIME, null, null), 0);
  }

  static void requireApplied(ClassNode node) {
    requireCount("Market iteration calls", countCalls(node, -1, RUNTIME, null, null), WALKS.size());
    inspect(node, true);
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    return Match.plan(inspect(node, false));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    MethodNode body = plan.body;
    for (Site site : plan.sites) {
      body.instructions.insertBefore(site.start, new VarInsnNode(FLOAD, 1));
      body.instructions.insertBefore(site.start,
          new MethodInsnNode(INVOKESTATIC, RUNTIME, site.walk.name, site.walk.descriptor(), false));
      removeInstructionRange(body, site.start, site.end, site.walk.name);
    }
    // Discard only debug ranges whose labels belonged to a retired loop.
    if (body.localVariables != null)
      body.localVariables.removeIf(v -> !body.instructions.contains(v.start) || !body.instructions.contains(v.end));
    PatchReport report = new PatchReport();
    report.add("Market callback loops", plan.sites.size());
    return report;
  }

  private static Plan inspect(ClassNode node, boolean applied) {
    MethodNode body = marketAdvanceSemanticBody(node);
    Frame<SourceValue>[] frames = sourceFrames(node.name, body);
    List<Site> sites = new ArrayList<>();
    int last = -1;
    for (Walk walk : WALKS) {
      String name = walk.name;
      AbstractInsnNode first, source;
      if (walk.accessor != null) {
        MethodInsnNode borrow = only(calls(body, INVOKEVIRTUAL, MARKET, walk.accessor, SNAPSHOT), name);
        if (borrow.itf) throw mismatch("Market " + name + " snapshot invocation kind changed");
        source = borrow;
        AbstractInsnNode input = previousMeaningful(source);
        if (walk == CONDITIONS) call(input, INVOKEVIRTUAL, MARKET, "getConditions", "()Ljava/util/List;");
        else requireField(input, GETFIELD, MARKET, name, "Ljava/util/List;", name);
        AbstractInsnNode receiver = previousMeaningful(input);
        requireVar(receiver, ALOAD, 0, name);
        first = previousMeaningful(receiver);
      } else {
        var reads = fields(body, GETFIELD, MARKET, name, "L" + walk.collection + ";");
        requireCount(name + " field reads", reads.size(), walk == PEOPLE ? 2 : 1);
        source = reads.get(reads.size() - 1);
        first = previousMeaningful(source);
      }
      requireVar(first, ALOAD, 0, name);
      AbstractInsnNode start = nextMeaningful(source);
      AbstractInsnNode end;
      requireCount(name + " direct callbacks", countCalls(body, -1, walk.callback(), "advance", "(F)V"),
          applied ? 0 : 1);
      if (applied) {
        requireVar(start, FLOAD, 1, name);
        end = call(nextMeaningful(start), INVOKESTATIC, RUNTIME, name, walk.descriptor());
      } else {
        end = loop(body, frames, walk, start);
      }
      if (walk == PEOPLE) {
        JumpInsnNode guard = requireJump(previousMeaningful(first), IFNULL, name);
        requireField(previousMeaningful(guard), GETFIELD, MARKET, name, "Ljava/util/Set;", name);
        first = previousMeaningful(previousMeaningful(guard));
        requireVar(first, ALOAD, 0, name);
        if (nextMeaningful(guard.label) != nextMeaningful(end)) throw mismatch("Market people null guard changed");
      }
      if (body.instructions.indexOf(first) <= last || hasExternalControlFlowEntry(body, first, end)
          || frameBefore(body, start, frames).getStackSize() != 1) {
        throw mismatch("Market " + name + " order, entry or collection stack changed");
      }
      for (var block : body.tryCatchBlocks) {
        int from = body.instructions.indexOf(start), to = body.instructions.indexOf(end);
        int begin = body.instructions.indexOf(block.start), stop = body.instructions.indexOf(block.end);
        if ((from < begin && begin < to) || (from < stop && stop < to))
          throw mismatch("Market " + name + " crosses an exception handler boundary");
      }
      sites.add(new Site(walk, start, end));
      last = body.instructions.indexOf(end);
    }
    return new Plan(body, sites);
  }

  private static AbstractInsnNode loop(MethodNode body, Frame<SourceValue>[] frames, Walk walk, AbstractInsnNode start) {
    String name = walk.name;
    call(start, walk.accessor == null ? INVOKEINTERFACE : INVOKEVIRTUAL, walk.collection, "iterator",
        "()Ljava/util/Iterator;");
    VarInsnNode iterator = requireVar(nextMeaningful(start), ASTORE, name);
    JumpInsnNode initial = requireJump(nextMeaningful(iterator), GOTO, name);
    AbstractInsnNode head = nextMeaningful(initial);
    requireVar(head, ALOAD, iterator.var, name);
    MethodInsnNode next = call(nextMeaningful(head), INVOKEINTERFACE, ITERATOR, "next", "()Ljava/lang/Object;");
    if (!(nextMeaningful(next) instanceof TypeInsnNode cast) || cast.getOpcode() != CHECKCAST
        || !cast.desc.equals(walk.element)) throw mismatch("Market " + name + " cast changed");
    VarInsnNode element = requireVar(nextMeaningful(cast), ASTORE, name);
    AbstractInsnNode target = nextMeaningful(element);
    requireVar(target, ALOAD, element.var, name);
    if (walk.plugin != null) {
      target = call(nextMeaningful(target), walk == CONDITIONS ? INVOKEINTERFACE : INVOKEVIRTUAL,
          walk.element, "getPlugin", "()L" + walk.plugin + ";");
    }
    AbstractInsnNode amount = nextMeaningful(target);
    requireVar(amount, FLOAD, 1, name);
    MethodInsnNode advance = call(nextMeaningful(amount), walk == PEOPLE ? INVOKEVIRTUAL : INVOKEINTERFACE,
        walk.callback(), "advance", "(F)V");
    AbstractInsnNode test = nextMeaningful(advance);
    requireVar(test, ALOAD, iterator.var, name);
    MethodInsnNode hasNext = call(nextMeaningful(test), INVOKEINTERFACE, ITERATOR, "hasNext", "()Z");
    JumpInsnNode back = requireJump(nextMeaningful(hasNext), IFNE, name);
    if (nextMeaningful(initial.label) != test || nextMeaningful(back.label) != head
        || iterator.var == element.var || iterator.var < 2 || element.var < 2)
      throw mismatch("Market " + name + " iterator flow changed");

    // Vanilla reuses slots between loops. A load outside this loop must never consume its stores.
    for (AbstractInsnNode insn : body.instructions) {
      if (!(insn instanceof VarInsnNode load) || load.getOpcode() != ALOAD || load == head || load == test
          || load == nextMeaningful(element) || (load.var != iterator.var && load.var != element.var)) continue;
      var sources = frameBefore(body, load, frames).getLocal(load.var).insns;
      if (sources.contains(iterator) || sources.contains(element)) throw mismatch("Market " + name + " local escapes");
    }
    return back;
  }

  private static MethodInsnNode call(AbstractInsnNode insn, int opcode, String owner, String name, String desc) {
    MethodInsnNode call = asMethod(insn, name);
    requireCall(call, opcode, owner, name, desc, name);
    if (call.itf != (opcode == INVOKEINTERFACE)) throw mismatch("Market " + name + " invocation kind changed");
    return call;
  }
}
