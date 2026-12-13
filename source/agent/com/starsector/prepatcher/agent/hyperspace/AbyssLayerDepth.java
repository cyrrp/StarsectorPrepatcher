package com.starsector.prepatcher.agent.hyperspace;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.hasPatchMarker;
import static com.starsector.prepatcher.agent.bytecode.Mutations.*;
import static com.starsector.prepatcher.agent.bytecode.Names.ENTITY_TOKEN_DESC;
import static com.starsector.prepatcher.agent.bytecode.OwnedTemplates.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.hyperspace.HyperspacePatches.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.campaign.CampaignEngineLayers;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.*;

/** Share the player's abyss tint input only among quads of one render invocation. */
public final class AbyssLayerDepth implements StructuredPatch<AbyssLayerDepth.Plan> {
  private static final String ID = "abyssLayerDepth";
  private static final String API = "com/fs/starfarer/api/";
  private static final String LAYER = "L" + API + "campaign/CampaignEngineLayers;";
  private static final String RENDER = "(" + LAYER + "L" + API + "combat/ViewportAPI;)V";
  private static final String DEPTH = "(" + ENTITY_TOKEN_DESC + ")F";
  private static final String ORIGINAL = "smo$renderAbyssLayer";
  private static final String READ = "smo$readLayerDepth";
  private static final String GET = "getAbyssalDepth";
  private static final Set<String> CACHE = Set.of("smo$abyssActive", "smo$abyssPlayer", "smo$abyssDepth");
  private static final int PRIVATE = ACC_PRIVATE | ACC_SYNTHETIC;

  record Plan(ClassNode node, MethodNode render, MethodInsnNode site, List<FieldNode> fields,
      MethodNode wrapper, MethodNode reader) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!HYPER_TERRAIN.equals(node.name) || !BASE_TILED.equals(node.superName)
        || requireField(node, "currLayer", LAYER).access != (ACC_PRIVATE | ACC_TRANSIENT)
        || requireMethod(node, GET, DEPTH).access != ACC_PUBLIC)
      throw mismatch("expected hyperspace layer and virtual abyss depth");

    var render = requireMethod(node, "render", RENDER);
    var original = optionalMethod(node, ORIGINAL, RENDER);
    boolean installed = original != null;
    if (!installed && hasPatchMarker(node, ID)) throw mismatch("missing original abyss render");
    checkRender(installed ? original : render, installed);
    var site = playerRead(requireMethod(node, "renderQuad", "(IIFFFFFFFFF)V"), installed);
    var reader = optionalMethod(node, READ, DEPTH);
    if ((reader != null) != installed) throw mismatch("partial layer depth reader");

    String owner = Layer.class.getName().replace('.', '/');
    var template = loadOwnedTemplate(owner, "/" + owner + ".class", ID);
    var wrapper = cloneAndRemapOwnedTemplateMethod(requireMethod(template, "render", RENDER), owner, node.name, ID);
    var helper = cloneAndRemapOwnedTemplateMethod(requireMethod(template, READ, DEPTH), owner, node.name, ID);
    makePrivateSynthetic(helper);
    for (var field : template.fields) {
      field.access |= ACC_SYNTHETIC;
      var current = uniqueField(node, field.name);
      if (installed) requirePrivateSyntheticField(current, field.name, field.desc, PRIVATE | ACC_TRANSIENT);
      else if (current != null) throw mismatch("layer cache field collision " + field.name);
    }
    for (var m : node.methods) {
      if ((m.name.equals(ORIGINAL) && m != original) || (m.name.equals(READ) && m != reader))
        throw mismatch("layer depth method collision " + m.name);
      if (installed && (m == render || m == reader)) continue;
      for (var insn : m.instructions) {
        if (insn instanceof FieldInsnNode f && f.owner.equals(node.name) && CACHE.contains(f.name)
            || insn instanceof MethodInsnNode c && c.owner.equals(node.name) && c != site
                && (c.name.equals(READ) || c.name.equals(ORIGINAL)))
          throw mismatch("unexpected layer cache use in " + m.name);
      }
    }
    if (!installed) return Match.plan(new Plan(node, render, site, template.fields, wrapper, helper));
    if (render.access != ACC_PUBLIC || reader.access != PRIVATE
        || !templateBody(render).equals(templateBody(wrapper)) || !templateBody(reader).equals(templateBody(helper)))
      throw mismatch("changed layer scope or depth reader");
    return Match.alreadyApplied("layer scope, restoration and player depth read verified");
  }

  private static void checkRender(MethodNode method, boolean installed) {
    if (method.access != (installed ? PRIVATE : ACC_PUBLIC) || !method.tryCatchBlocks.isEmpty())
      throw mismatch("unexpected layer render flags or handlers");
    var code = meaningfulInstructions(method);
    requireCount("layer render instructions", code.size(), 8);
    requireVar(code.get(0), ALOAD, 0, ID);
    requireVar(code.get(1), ALOAD, 1, ID);
    requireField(code.get(2), PUTFIELD, HYPER_TERRAIN, "currLayer", LAYER, ID);
    for (int i = 0; i < 3; i++) requireVar(code.get(3 + i), ALOAD, i, ID);
    var call = asMethod(code.get(6), ID);
    requireCall(call, INVOKESPECIAL, BASE_TILED, "render", RENDER, ID);
    if (call.itf || code.get(7).getOpcode() != RETURN) throw mismatch("changed layer render delegation");
  }

  private static MethodInsnNode playerRead(MethodNode quad, boolean installed) {
    if (quad.access != ACC_PROTECTED) throw mismatch("unexpected renderQuad flags");
    var read = only(calls(quad, -1, HYPER_TERRAIN, installed ? READ : GET, DEPTH), ID);
    var player = requireVar(previousMeaningful(read), ALOAD, ID);
    var self = previousMeaningful(player);
    requireVar(self, ALOAD, 0, ID);
    var guard = requireJump(previousMeaningful(self), IFNULL, ID);
    var test = previousMeaningful(guard);
    requireVar(test, ALOAD, player.var, ID);
    var store = previousMeaningful(test);
    requireVar(store, ASTORE, player.var, ID);
    var fleet = asMethod(previousMeaningful(store), ID);
    requireCall(fleet, INVOKEINTERFACE, API + "campaign/SectorAPI", "getPlayerFleet",
        "()L" + API + "campaign/CampaignFleetAPI;", ID);
    var sector = asMethod(previousMeaningful(fleet), ID);
    requireCall(sector, INVOKESTATIC, API + "Global", "getSector", "()L" + API + "campaign/SectorAPI;", ID);
    var result = requireVar(nextMeaningful(read), FSTORE, ID);
    var load = nextMeaningful(result);
    requireVar(load, FLOAD, result.var, ID);
    var zero = nextMeaningful(load);
    var compare = nextMeaningful(zero);
    var skipTint = requireJump(nextMeaningful(compare), IFLE, ID);
    if (sector.itf || !fleet.itf || player.var == 0 || read.itf || read.getOpcode() != INVOKEVIRTUAL
        || zero.getOpcode() != FCONST_0 || compare.getOpcode() != FCMPL || guard.label != skipTint.label
        || quad.instructions.indexOf(guard.label) <= quad.instructions.indexOf(skipTint)
        || hasExternalControlFlowEntry(quad, sector, skipTint)
        || (installed && countCalls(quad, -1, HYPER_TERRAIN, GET, DEPTH) != 0))
      throw mismatch("changed guarded player depth read");
    return read;
  }

  @Override
  public PatchReport mutate(Plan plan) {
    var wrapper = renameForPrivateOriginal(plan.node, plan.render, ORIGINAL);
    plan.wrapper.accept(wrapper);
    plan.node.fields.addAll(plan.fields);
    plan.node.methods.add(plan.reader);
    plan.site.name = READ;
    var report = new PatchReport();
    report.add("layer depth", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch("missing layer depth cache");
  }

  // Copied into the terrain class. Keep the mod-overridable lookup virtual on every miss.
  private abstract static class Layer {
    private transient boolean smo$abyssActive;
    private transient SectorEntityToken smo$abyssPlayer;
    private transient float smo$abyssDepth;

    public abstract float getAbyssalDepth(SectorEntityToken player);
    private void smo$renderAbyssLayer(CampaignEngineLayers layer, ViewportAPI viewport) { throw new AssertionError(); }

    public void render(CampaignEngineLayers layer, ViewportAPI viewport) {
      boolean active = smo$abyssActive;
      SectorEntityToken player = smo$abyssPlayer;
      float depth = smo$abyssDepth;
      smo$abyssActive = layer != null;
      smo$abyssPlayer = null;
      try {
        smo$renderAbyssLayer(layer, viewport);
      } finally {
        smo$abyssPlayer = player;
        smo$abyssDepth = depth;
        smo$abyssActive = active;
      }
    }

    private float smo$readLayerDepth(SectorEntityToken player) {
      if (!smo$abyssActive || player == null) return getAbyssalDepth(player);
      if (player == smo$abyssPlayer) return smo$abyssDepth;
      float depth = getAbyssalDepth(player);
      smo$abyssDepth = depth;
      smo$abyssPlayer = player;
      return depth;
    }
  }
}
