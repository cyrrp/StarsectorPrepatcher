package com.starsector.prepatcher.runtime;

import com.fs.starfarer.api.StarsectorPrepatcherAotdContract;
import com.fs.starfarer.api.StarsectorPrepatcherRuntimeBridge;
import com.starsector.prepatcher.agent.PrepatcherConfig;

import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/** V11 negotiation, structural gate, safe profile, and diagnostic-only fork versions. */
public final class AoTDCurrentContractNegotiationTest {
  private AoTDCurrentContractNegotiationTest() {}

  public static void main(String[] args) throws Exception {
    Path configFile = Files.createTempFile("prepatcher-current-aotd-contract", ".properties");
    try {
      Files.writeString(configFile,
          "patch.campaignCargoNoGlobalEconomyStep=false\n" + "patch.lootTransferNoGlobalEconomyStep=false\n"
              + "patch.planetConditionMarketOpenNoGlobalEconomyStep=false\n"
              + "patch.vanillaMarketOpenLocalization=false\n" + "patch.uiMarketMutationRefresh=false\n"
              + "patch.aotdEconomyRestoreCoordination=true\n",
          StandardCharsets.UTF_8);
      StarsectorPrepatcherRuntimeBridge.configure(PrepatcherConfig.load(configFile), configFile.getParent());

      long unavailable = registerCurrent();
      require(unavailable == 0L, "restore capability negotiated before structural proof");
      require(
          "rejected-required-runtime-capability-unavailable"
              .equals(System.getProperty("starsector.prepatcher.aotdContract")),
          "missing structural proof did not reject the required capability");
      WeakReference<ClassLoader> rejectedLoader = registerRejectedChildLoaderContract();
      awaitCollected(rejectedLoader, "rejected pre-proof callbacks retained their child loader");
      StarsectorPrepatcherAotdContract.setAoTDEconomyRestoreCompletionContract(true, "runtime-test");
      long safeProfile = registerCurrent();
      require(safeProfile == StarsectorPrepatcherRuntimeBridge.AOTD_REQUIRED_CAPABILITIES,
          "safe profile did not negotiate exactly the required contract: 0x" + Long.toHexString(safeProfile));
      require((safeProfile & StarsectorPrepatcherRuntimeBridge.AOTD_CAPABILITY_UI_ECONOMY_DISPATCH) != 0L,
          "safe profile dropped required UI economy dispatch");
      require((safeProfile & StarsectorPrepatcherRuntimeBridge.AOTD_CAPABILITY_UI_MARKET_MUTATION_REFRESH) == 0L,
          "safe profile negotiated disabled optional mutation refresh");

      for (String version : new String[]{"2.0.1-spp1", "2.0.2-spp1", "other-build", "", null}) {
        long negotiated = register(version, StarsectorPrepatcherRuntimeBridge.AOTD_CURRENT_DECLARED_CAPABILITIES,
            ignored -> {}, () -> {});
        require(negotiated == safeProfile, "version changed negotiation on repeat registration: " + version);
        require("active".equals(System.getProperty("starsector.prepatcher.aotdContract"))
            && String.valueOf(version).equals(System.getProperty("starsector.prepatcher.aotdForkVersion"))
            && StarsectorPrepatcherAotdContract.getAoTDForkContractStatus().contains("fork=" + version + ";"),
            "registration did not publish the diagnostic version: " + version);
      }
      WeakReference<ClassLoader> conflicting = registerRejectedChildLoaderContract();
      require("conflicting-loader-registration".equals(System.getProperty("starsector.prepatcher.aotdContract")),
          "a different callback loader replaced the active contract");
      awaitCollected(conflicting, "rejected replacement callbacks retained their child loader");

      long wrongMask = register("runtime-test",
          StarsectorPrepatcherRuntimeBridge.AOTD_REQUIRED_CAPABILITIES, ignored -> {},
          () -> {});
      require(wrongMask == 0L, "partial declared mask was accepted");
      require(
          "rejected-declared-capabilities-mismatch".equals(System.getProperty("starsector.prepatcher.aotdContract")),
          "partial mask did not publish declared-mask diagnostic");

      long missingCallbacks = register("runtime-test",
          StarsectorPrepatcherRuntimeBridge.AOTD_CURRENT_DECLARED_CAPABILITIES, null, null);
      require(missingCallbacks == 0L, "current contract without callbacks was accepted");
      require("rejected-delivery-listener-missing".equals(System.getProperty("starsector.prepatcher.aotdContract")),
          "missing callback did not publish callback diagnostic");

      long missingRestoreListener = register("runtime-test",
          StarsectorPrepatcherRuntimeBridge.AOTD_CURRENT_DECLARED_CAPABILITIES, ignored -> {},
          null);
      require(missingRestoreListener == 0L, "current contract without restore listener was accepted");
      require(
          "rejected-economy-restore-listener-missing".equals(System.getProperty("starsector.prepatcher.aotdContract")),
          "missing restore listener did not publish listener diagnostic");

      Files.writeString(configFile, "patch.uiMarketMutationRefresh=true\n",
          StandardCharsets.UTF_8);
      StarsectorPrepatcherRuntimeBridge.configure(PrepatcherConfig.load(configFile), configFile.getParent());
      StarsectorPrepatcherAotdContract.setAoTDEconomyRestoreCompletionContract(true, "runtime-test");
      long fullProfile = registerCurrent();
      require(fullProfile == StarsectorPrepatcherRuntimeBridge.AOTD_CURRENT_DECLARED_CAPABILITIES,
          "enabled optional profile did not negotiate the full current mask: 0x" + Long.toHexString(fullProfile));
    } finally {
      Files.deleteIfExists(configFile);
    }
    System.out.println("OK AoTD V11 contract required=0x5ff optional=0x7ff "
        + "structural-gate/loader-gc/safe/re-registration/version diagnostics/mask/callbacks");
  }

  private static long registerCurrent() {
    return register("runtime-test",
        StarsectorPrepatcherRuntimeBridge.AOTD_CURRENT_DECLARED_CAPABILITIES, ignored -> {},
        () -> {});
  }

  private static long register(String forkVersion, long declaredCapabilities,
      Consumer<Object> deliveryListener, Runnable economyRestoreListener) {
    return StarsectorPrepatcherAotdContract.registerAoTDForkContract("aotd_theory_of_toolbox", forkVersion,
        declaredCapabilities, deliveryListener, economyRestoreListener);
  }

  @SuppressWarnings("unchecked")
  private static WeakReference<ClassLoader> registerRejectedChildLoaderContract() {
    ClassLoader loader = new ClassLoader(ClassLoader.getSystemClassLoader()) {};
    Object callbacks = Proxy.newProxyInstance(loader, new Class<?>[]{Consumer.class, Runnable.class},
        (proxy, method, args) -> null);
    long rejected = register("runtime-test",
        StarsectorPrepatcherRuntimeBridge.AOTD_CURRENT_DECLARED_CAPABILITIES, (Consumer<Object>) callbacks,
        (Runnable) callbacks);
    require(rejected == 0L, "child-loader contract unexpectedly accepted");
    return new WeakReference<>(loader);
  }

  private static void awaitCollected(WeakReference<ClassLoader> reference, String message) throws InterruptedException {
    for (int attempt = 0; attempt < 80 && reference.get() != null; attempt++) {
      System.gc();
      System.runFinalization();
      byte[] pressure = new byte[256 * 1024];
      pressure[0] = (byte) attempt;
      Thread.sleep(5L);
    }
    require(reference.get() == null, message);
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }
}
