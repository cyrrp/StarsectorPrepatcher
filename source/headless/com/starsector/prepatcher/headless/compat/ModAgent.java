package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.launcher.ModManager;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import java.lang.constant.ClassDesc;
import java.lang.instrument.Instrumentation;
import java.security.NoSuchAlgorithmException;
import java.util.function.BiConsumer;

/** Entry point of the all JAR when used as a standalone agent. */
public class ModAgent extends HeadlessAgent.Profile {
  private boolean ripples;
  private boolean efStation;
  private boolean patchlibClasses;
  protected boolean combat = true, series = true, omitHud = true;
  protected ProjectileScan projectiles;
  protected BiConsumer<ModCallbacks, String> audit;

  protected ModAgent() {}

  public static void premain(String arguments, Instrumentation inst) {
    HeadlessAgent.install(arguments, inst, new ModAgent());
  }

  @Override
  protected boolean option(String value) {
    if (value.equals("ripples")) {
      ripples = true;
      return true;
    }
    if (value.equals("patchlib-classes")) {
      if (System.getProperty("patchlib.bytebuddy.processor") != null)
        throw new IllegalArgumentException("PatchLib processor already specified");
      patchlibClasses = true;
      return true;
    }
    if (!value.equals("projectile-scan")) return false;
    projectiles = new ProjectileScan();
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
    checkClassFiles();
    if (campaign()) CampaignTrade.check();
    if (indexedAssets) {
      ScopedLookup.check();
      if (campaign()) AutofitIndex.check();
    }
    if (projectiles != null) ProjectileScan.check();
    DamageTrackers.check();
    InputClockHooks.report();
  }

  protected final void checkClassFiles() {
    if (patchlibClasses) PatchLibClassFiles.check();
  }

  protected CampaignTrade trade() {
    return new CampaignTrade();
  }

  @Override
  protected void install(Instrumentation inst) {
    if (campaign()) {
      efStation = Boolean.getBoolean("efStationKey");
      var trade = trade();
      if (trade != null) inst.addTransformer(trade, true);
      CampaignBudget.register(inst);
    }
    if (projectiles != null) ProjectileScan.register(inst, projectiles);
    if (series) BattleStatics.register(inst);
    if (combat) InputClockHooks.register(inst);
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

  private byte[] applied(ModCallbacks kind, String name, byte[] result) {
    if (audit != null && result != null) audit.accept(kind, name);
    return result;
  }

  @Override
  protected final byte[] adapt(ClassLoader loader, String name, byte[] input) {
    if (name == null) return null;
    if (ripples && name.equals(RippleCapture.TARGET)) return RippleCapture.apply(input);
    if (patchlibClasses && name.startsWith("patchlib/bytebuddy/utility/AsmClass"))
      return PatchLibClassFiles.apply(loader, name, input);
    if (efStation && CampaignEuropa.TARGET.equals(name)) return CampaignEuropa.apply(loader, input);
    var callbacks = ModCallbacks.apply(name, input, originalDevice, audit);
    if (callbacks != null) return callbacks;
    var guarded =
        campaign() ? applied(ModCallbacks.CAMPAIGN, name, CampaignModDevices.apply(loader, name, input)) : null;
    // The QoL clock and constructor adaptations both apply to the same class.
    var current = guarded == null ? input : guarded;
    if (cpuTextures) {
      var resources = ModDevices.apply(name, current, originalDevice, recordsPanels());
      if (originalDevice && recordsPanels() && ModDevices.SHADERS.equals(name))
        GraphicsScreen.watch(loader);
      if (recordsPanels() && LazyFontBuffers.TEXT.equals(name))
        resources = LazyFontPanel.apply(resources);
      if (resources != null) return applied(ModCallbacks.DEVICE, name, resources);
    } else if (ModDevices.BOX.equals(name)) { return applied(ModCallbacks.BOX, name, NoGpuBoxUtil.apply(current)); }
    if (guarded != null) return guarded;
    var magic = MagicWeave.apply(name, input);
    if (magic != null) return applied(ModCallbacks.MAGIC, name, magic);
    if (!omitHud) return null;
    try {
      return applied(ModCallbacks.HUD, name, MagicHud.apply(name, input));
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }

  @Override
  protected Class<? extends ModCampaignRandom> menuWorldType() {
    return ModCampaignRandom.class;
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
      if (projectiles != null) ProjectileScan.start();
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
      if (projectiles != null) ProjectileScan.finish();
    }
  }
}
