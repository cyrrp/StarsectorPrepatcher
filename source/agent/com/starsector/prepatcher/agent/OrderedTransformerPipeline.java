package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.presentation.FastForwardPresentationTransformer;
import com.starsector.prepatcher.agent.uieconomy.IndustryMarketMutationTransformer;
import com.starsector.prepatcher.agent.uieconomy.MarketOverviewMutationTransformer;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import com.starsector.prepatcher.agent.uieconomy.TradeMarketMutationTransformer;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One explicitly ordered transformation chain. Every stage sees the bytes returned by
 * the preceding stage; a null result means "keep the current bytes".
 */
final class OrderedTransformerPipeline implements ClassFileTransformer {
  private final List<Stage> stages;
  private final boolean repairIllegalNamesInAgentPipeline;

  OrderedTransformerPipeline(List<Stage> stages, boolean repairIllegalNamesInAgentPipeline) {
    this.stages = Collections.unmodifiableList(new ArrayList<>(stages));
    this.repairIllegalNamesInAgentPipeline = repairIllegalNamesInAgentPipeline;
    System.setProperty("starsector.prepatcher.transformerOrder",
        String.join(" -> ", this.stages.stream().map(Stage::name).toList()));
  }

  @Override
  public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
      ProtectionDomain protectionDomain, byte[] original) {
    if (className == null || original == null) return null;
    // Platform ownership, not package spelling: java.xml also owns org.xml/org.w3c.
    // These bytes are never a game/mod transformation surface and may use a newer
    // classfile format than the ASM used to inspect Starsector's bytecode.
    if (loader == null || loader == ClassLoader.getPlatformClassLoader()) return null;
    byte[] current = original;
    byte[] pipelineInput = original;
    try (TransformDiagnostics.Transaction diagnostics = TransformDiagnostics.begin(className)) {
      try {
        if (repairIllegalNamesInAgentPipeline) {
          current = IllegalObfuscatedMemberNameRepair.repair(className, current);
        }
        // Java 27 compatibility normalization is a prerequisite to the patch group,
        // not one of its optional mutations. A later patch failure rolls back to
        // these loadable bytes instead of restoring an invalid obfuscated class.
        pipelineInput = current;
        GameNamespace namespace = GameNamespace.current();
        String canonicalName = namespace.canonicalName(className);
        // Only the matchers using bound game symbols need a translated view. The complete stage
        // chain, including external market observation, still sees every eligible incoming class.
        boolean bind = !canonicalName.equals(className) || usesGameBindings(canonicalName);
        if (bind) current = namespace.toCanonical(current);
        boolean stageChanged = false;
        // The complete chain is an atomic class-level group. Its input is retained
        // until every ordered member has had a chance to validate its post-state.
        for (Stage stage : stages) {
          diagnostics.beginStage();
          byte[] next =
              stage.transformer().transform(loader, canonicalName, classBeingRedefined, protectionDomain, current);
          TransformDiagnostics.StageResult result = diagnostics.finishStage(next);
          String rejection = result.rejection();
          if (rejection != null) {
            throw new IllegalStateException("stage '" + stage.name() + "' published " + rejection);
          }
          if (result.bytes() != null) {
            current = result.bytes();
            stageChanged = true;
          }
        }
        // Translation is inside the same transaction: conversion failure must not
        // publish successful patch diagnostics or return a half-translated class.
        if (stageChanged && bind)
          current = namespace.toNativeRuntime(current, repairIllegalNamesInAgentPipeline, pipelineInput);
        byte[] output = stageChanged ? current : (pipelineInput == original ? null : pipelineInput);
        diagnostics.commit();
        return output;
      } catch (Throwable failure) {
        diagnostics.rollback();
        PrepatcherLog.error("Atomic transformer pipeline rolled back " + className
            + " to its input bytes after an ordered-stage failure.", failure);
        System.setProperty("starsector.prepatcher.pipelineFailure." + className.replace('/', '.'),
            failure.getClass().getSimpleName() + ":" + String.valueOf(failure.getMessage()));
        if (pipelineInput == original) return null;
        return pipelineInput;
      }
    }
  }

  private static boolean usesGameBindings(String name) {
    return PrepatcherTransformer.FIXED_TARGET_CLASSES.contains(name)
        || FastForwardPresentationTransformer.TARGET_CLASSES.contains(name)
        || ReadOnlyUiEconomyStepTransformer.TARGET_CLASSES.contains(name)
        || IndustryMarketMutationTransformer.TARGET_CLASSES.contains(name)
        || TradeMarketMutationTransformer.TARGET.equals(name) || MarketOverviewMutationTransformer.TARGET.equals(name);
  }

  record Stage(String name, ClassFileTransformer transformer) {
    Stage {
      if (name == null || name.isBlank() || transformer == null) {
        throw new IllegalArgumentException("Pipeline stage metadata is incomplete");
      }
    }
  }
}
