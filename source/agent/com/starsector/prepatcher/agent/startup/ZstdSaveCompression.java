package com.starsector.prepatcher.agent.startup;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

public record ZstdSaveCompression(boolean write) implements StructuredPatch<ZstdSaveCompression.Plan> {
  private static final String STREAMS = "com/fs/starfarer/api/StarsectorPrepatcherSaveStreams";
  private static final String XSTREAM = "com/thoughtworks/xstream/XStream";
  private static final String ENGINE = "com/fs/starfarer/campaign/CampaignEngine";
  private static final String READ = "(Ljava/io/InputStream;)Ljava/io/InputStream;";
  private static final String WRITE = "(Ljava/io/OutputStream;)Ljava/io/OutputStream;";
  private static final String VERIFY = "(Ljava/io/InputStream;)V";

  record Site(MethodNode method, VarInsnNode stream) {}
  record Plan(Site input, MethodInsnNode fromXML, Site output) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    int hooks = countCalls(node, -1, STREAMS, null, null);
    boolean applied = hooks != 0;
    if (applied) requireCount("campaign stream hooks", hooks, write ? 3 : 2);
    Site input = null;
    MethodInsnNode fromXML = null;
    for (MethodNode method : node.methods) {
      for (MethodInsnNode call : calls(method, INVOKEVIRTUAL, XSTREAM, "fromXML", "(Ljava/io/InputStream;)Ljava/lang/Object;")) {
        AbstractInsnNode end = nextMeaningful(call);
        if (isCall(nextMeaningful(end), INVOKESTATIC, STREAMS, "verify", VERIFY))
          end = nextMeaningful(nextMeaningful(end));
        if (!(end instanceof TypeInsnNode cast) || cast.getOpcode() != CHECKCAST || !ENGINE.equals(cast.desc)) continue;
        if (input != null) return Match.incompatible("ambiguous campaign reader");
        input = site(method, call, "read", READ, applied);
        if (applied && (requireVar(nextMeaningful(call), ALOAD, "checksum input").var != input.stream.var
            || !isCall(previousMeaningful(end), INVOKESTATIC, STREAMS, "verify", VERIFY)))
          return Match.incompatible("campaign checksum verification changed");
        requireNoControlBoundary(input.stream, end, "campaign read");
        fromXML = call;
      }
    }
    if (input == null) return Match.incompatible("missing campaign reader");
    Site output = write ? writer(node, applied) : null;
    if (applied) return Match.alreadyApplied("campaign streams verified");
    return Match.plan(new Plan(input, fromXML, output));
  }

  private static Site writer(ClassNode node, boolean applied) {
    MethodNode save = requireMethod(node, "super", "(L" + ENGINE + "$o;JZ)Ljava/lang/String;");
    Site output = null;
    // Only the active campaign path registers its stream immediately before serialization.
    for (MethodInsnNode call : calls(save, INVOKEVIRTUAL, XSTREAM, "toXML", "(Ljava/lang/Object;Ljava/io/OutputStream;)V")) {
      AbstractInsnNode out = previousMeaningful(call);
      AbstractInsnNode engine = previousMeaningful(out);
      if (!isCall(engine, INVOKESTATIC, ENGINE, "getInstance", "()L" + ENGINE + ";")) continue;
      AbstractInsnNode pop = previousMeaningful(previousMeaningful(engine));
      AbstractInsnNode add = previousMeaningful(pop);
      if (!isCall(add, INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z") || pop.getOpcode() != POP)
        continue;
      requireVar(previousMeaningful(engine), ALOAD, "campaign serializer");
      if (output != null) throw mismatch("ambiguous campaign writer");
      output = site(save, add, "write", WRITE, applied);
      if (requireVar(out, ALOAD, "campaign output").var != output.stream.var)
        throw mismatch("campaign output differs from registered stream");
      requireNoControlBoundary(output.stream, call, "campaign write");
    }
    if (output == null) throw mismatch("missing registered campaign writer");
    return output;
  }

  private static boolean isCall(AbstractInsnNode insn, int opcode, String owner, String name, String desc) {
    return insn instanceof MethodInsnNode call && callMatches(call, opcode, owner, name, desc);
  }

  private static Site site(MethodNode method, AbstractInsnNode target, String name, String desc, boolean applied) {
    AbstractInsnNode load = previousMeaningful(target);
    if (!applied) return new Site(method, requireVar(load, ALOAD, name));
    VarInsnNode store = requireVar(load, ASTORE, name);
    AbstractInsnNode dup = previousMeaningful(store);
    AbstractInsnNode hook = previousMeaningful(dup);
    if (!isCall(hook, INVOKESTATIC, STREAMS, name, desc) || dup.getOpcode() != DUP)
      throw mismatch("invalid stream wrapper " + name);
    VarInsnNode source = requireVar(previousMeaningful(hook), ALOAD, name);
    if (source.var != store.var) throw mismatch("stream cleanup local changed for " + name);
    return new Site(method, source);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    wrap(plan.input, "read", READ);
    InsnList check = new InsnList();
    check.add(new VarInsnNode(ALOAD, plan.input.stream.var));
    check.add(new MethodInsnNode(INVOKESTATIC, STREAMS, "verify", VERIFY, false));
    plan.input.method.instructions.insert(plan.fromXML, check);
    if (write) wrap(plan.output, "write", WRITE);
    PatchReport report = new PatchReport();
    report.add("reader", 1);
    if (write) report.add("writer", 1);
    return report;
  }

  private static void wrap(Site site, String name, String desc) {
    InsnList code = new InsnList();
    code.add(new MethodInsnNode(INVOKESTATIC, STREAMS, name, desc, false));
    code.add(new InsnNode(DUP));
    code.add(new VarInsnNode(ASTORE, site.stream.var));
    site.method.instructions.insert(site.stream, code);
  }
}
