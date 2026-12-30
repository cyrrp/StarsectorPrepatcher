package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.launcher.ModManager;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import java.lang.constant.ClassDesc;
import java.lang.instrument.Instrumentation;
import java.security.NoSuchAlgorithmException;

/** Entry point of the all JAR when used as a standalone agent. */
public final class ModAgent extends HeadlessAgent.Profile {
  private boolean projectiles, efStation;
  private ModAgent() {}

  public static void premain(String arguments, Instrumentation inst) {
    HeadlessAgent.install(arguments, inst, new ModAgent());
  }

  @Override
  protected boolean option(String value) {
    if (!value.equals("projectile-scan")) return false;
    projectiles = true;
    return true;
  }

  @Override
  protected ClassDesc lookupOwner() {
    return ScopedLookup.class.describeConstable().orElseThrow();
  }

  @Override
  protected void installLookup(Instrumentation inst) {
    ScopedLookup.register(inst, true);
    if (campaign()) inst.addTransformer(new AutofitIndex());
  }

  @Override
  protected void finishLoading() {
    ScopedLookup.finishLoading();
  }

  @Override
  protected void check(boolean indexedAssets) {
    if (campaign()) CampaignTrade.check();
    if (indexedAssets) {
      ScopedLookup.check();
      if (campaign()) AutofitIndex.check();
    }
    if (projectiles) ProjectileScan.check();
    DamageTrackers.check();
    InputClockHooks.report();
  }

  @Override
  protected void install(Instrumentation inst) {
    if (campaign()) {
      efStation = Boolean.getBoolean("efStationKey");
      inst.addTransformer(new CampaignTrade(), true);
      CampaignBudget.register(inst);
    }
    if (projectiles) ProjectileScan.register(inst);
    BattleStatics.register(inst);
    InputClockHooks.register(inst);
    DamageTrackers.register(inst);
  }

  @Override
  protected void beforeInit(CombatEngineAPI engine) {
    BattleStatics.enter(engine);
  }

  @Override
  protected void beforeDestroy() {
    BattleStatics.exit();
  }

  @Override
  protected byte[] adapt(ClassLoader loader, String name, byte[] input) {
    if (name == null) return null;
    if (efStation && CampaignEuropa.TARGET.equals(name)) return CampaignEuropa.apply(loader, input);
    var callbacks = ModCallbacks.apply(name, input, true, null);
    if (callbacks != null) return callbacks;
    var guarded = campaign() ? CampaignModDevices.apply(loader, name, input) : null;
    // The QoL clock and constructor adaptations both apply to the same class.
    var resources = ModDevices.apply(name, guarded == null ? input : guarded, true);
    if (resources != null || guarded != null) return resources != null ? resources : guarded;
    var magic = MagicWeave.apply(name, input);
    if (magic != null) return magic;
    try {
      return MagicHud.apply(name, input);
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }

  @Override
  protected ModCampaignRandom worldRandom(long seed) {
    return new ModCampaignRandom(seed);
  }

  @Override
  protected ModCampaignRandomCalls worldCalls(ClassDesc runtime) {
    return new ModCampaignRandomCalls(runtime);
  }

  @Override
  protected NexCampaign newCampaign() {
    if (efStation) CampaignEuropa.require(ModManager.getInstance().getEnabledModPlugins());
    return new NexCampaign();
  }

  @Override
  protected ModRandomCalls calls() {
    return new ModRandomCalls();
  }

  @Override
  protected void startRandom(long seed) {
    ModRandom.start(seed);
  }

  @Override
  protected CombatEffects openRegistry(long seed) {
    var effects = CombatEffects.open(new CombatSeeds(seed, 1), ModRandom::stingerDraw);
    try {
      DivisionWaves.reset();
      if (projectiles) ProjectileScan.start();
      return effects;
    } catch (RuntimeException | Error problem) {
      effects.close();
      throw problem;
    }
  }

  @Override
  protected void finishBattle() throws ReflectiveOperationException {
    try {
      DivisionWaves.finish(Global.getCombatEngine());
    } finally {
      if (projectiles) ProjectileScan.finish();
    }
  }
}
