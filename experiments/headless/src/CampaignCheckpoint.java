import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.launcher.ModManager;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.core.CampaignSession;
import java.nio.file.Files;
import java.nio.file.Path;

/** RC10 quicksave at a closed campaign boundary, in a fresh disposable slot. */
final class CampaignCheckpoint extends BaseModPlugin implements CampaignSession.Save {
  private final CampaignSave save = new CampaignSave(false);
  private Path root;
  private CampaignEngine sector;

  CampaignSave slot() {
    return save;
  }

  @Override
  public void beforeGameSave() {
    save.before(root, sector.getSaveDirName(), Global.getSettings().isGeneratingNewGame());
    CampaignReload.trace("beforeGameSave");
  }

  @Override
  public void afterGameSave() {
    save.after(Global.getSettings().isGeneratingNewGame());
    CampaignReload.trace("afterGameSave");
  }

  @Override
  public void onGameSaveFailed() {
    save.failed();
  }

  @Override
  public void write() throws Exception {
    root = CampaignSetup.checkStage();
    try (var files = Files.list(root)) {
      // A mod can write to saves/common between startup and this tick. The launcher
      // initially supplied an empty private directory, and beforeGameSave also checks
      // the actual RC10 slot. A pre-existing campaign slot must never be reused.
      var entries = files.map(p -> p.getFileName().toString()).toList();
      if (entries.stream().anyMatch(name -> name.startsWith("save_")))
        throw new IllegalStateException("Unexpected existing save slot in private stage");
      if (Boolean.getBoolean("traceCallers"))
        System.out.printf("[PrivateSaves] entries=%d common=%s%n", entries.size(), entries.contains("common"));
    }
    if (!CampaignEngine.hasInstance() || Global.LOADING_SAVE || Global.getCurrentState() != GameState.CAMPAIGN
        || Global.getSettings().isGeneratingNewGame()
        || !(AppDriver.getInstance().getCurrentState() instanceof CampaignState state))
      throw new IllegalStateException("Expected an active campaign");
    sector = CampaignEngine.getInstance();
    if (Global.getSector() != sector || sector.getCampaignUI() != state)
      throw new IllegalStateException("Mismatched campaign");
    var plugins = ModManager.getInstance().getEnabledModPlugins();
    plugins.add(this);
    try {
      // The RC10 quicksave command calls the manager after a purely visual progress frame.
      String error = CampaignGameManager.o00000(state);
      if (error != null) throw new IllegalStateException("Quicksave failed: " + error);
      save.verify(CampaignSetup.checkStage(), sector.getSaveDirName());
    } finally {
      plugins.remove(this);
    }
  }
}
