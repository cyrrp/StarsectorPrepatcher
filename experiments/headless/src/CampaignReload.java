import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.starsector.prepatcher.headless.core.CampaignCheckpoint;
import java.util.List;

/** CLI observations of the RC10 save and reload boundary. */
final class CampaignReload extends CampaignCheckpoint {
  private final CampaignSetup setup;
  private Start previous;
  private int failed;

  CampaignReload(CampaignSetup setup, boolean initial) {
    super(setup, initial, CampaignGenerators.RELOAD, CampaignGenerators.OBSERVE_RELOAD);
    this.setup = setup;
  }

  private String prefix() {
    return initial ? "[Campaign] " : "[Checkpoint] ";
  }

  @Override
  protected void saving(boolean generating) {
    System.out.println(prefix() + "beforeGameSave isGeneratingNewGame=" + generating);
  }

  @Override
  protected void written(boolean generating) {
    System.out.println(prefix() + "afterGameSave isGeneratingNewGame=" + generating);
  }

  @Override
  protected void failed() {
    System.out.println(prefix() + "onGameSaveFailed count=" + ++failed);
  }

  @Override
  protected void verified(String format, long bytes, long descriptor) {
    System.out.printf("%s%s verified before=1 after=1 failed=0 format=%s bytes=%d descriptor=%d%n", prefix(),
        initial ? "initial save" : "save", format, bytes, descriptor);
  }

  @Override
  protected void entries(List<String> names) {
    if (detail()) System.out.printf("[PrivateSaves] entries=%d common=%s%n", names.size(), names.contains("common"));
  }

  @Override
  protected boolean detail() {
    return Boolean.getBoolean("traceCallers");
  }

  @Override
  protected void trace(String stage, Start next) {
    if (!next.equals(previous) || stage.equals("afterGameSave") || stage.equals("returned")) {
      System.out.printf("[Reload] at=%s credits=%.2f systems=%d markets=%d ships=%d location=%s t=%d x=%08x y=%08x%n",
          stage, next.credits(), next.systems(), next.markets(), next.ships().size(), next.location(), next.timestamp(),
          Float.floatToRawIntBits(next.x()), Float.floatToRawIntBits(next.y()));
    }
    previous = next;
  }

  @Override
  protected void report(String stage, Start start) {
    System.out.printf("[Campaign] reload %s systems=%d markets=%d ships=%d timestamp=%d credits=%08x x=%08x y=%08x%n",
        stage, start.systems(), start.markets(), start.ships().size(), start.timestamp(),
        Float.floatToRawIntBits(start.credits()), Float.floatToRawIntBits(start.x()),
        Float.floatToRawIntBits(start.y()));
  }

  @Override
  protected void motion(Start before, Start expected, float vx, float vy) {
    System.out.printf("[ResumeMotion] before=%08x,%08x velocity=%08x,%08x module=%08x,%08x%n",
        Float.floatToRawIntBits(before.x()), Float.floatToRawIntBits(before.y()), Float.floatToRawIntBits(vx),
        Float.floatToRawIntBits(vy), Float.floatToRawIntBits(expected.x()), Float.floatToRawIntBits(expected.y()));
  }

  @Override
  protected void watch(CampaignEngine engine) {
    CampaignChanges.watch(engine);
  }

  @Override
  public void onGameLoad(boolean newGame) {
    super.onGameLoad(newGame);
    CampaignWorldIds.setup("zero");
    System.out.println("[Campaign] reload onGameLoad newGame=false loading=true");
  }

  @Override
  protected void beforeReset() {
    OrbitPlacement.Tracker.beforeReload();
  }

  @Override
  protected void afterReset() {
    System.out.println("[Campaign] reload reset hasInstance=false");
    CampaignWorldIds.setup("reload");
  }

  @Override
  protected void afterLoad() {
    OrbitPlacement.Tracker.afterReload();
  }

  void verifyInitial() throws Exception {
    verify();
  }

  void loadInitial(CampaignState state) throws Exception {
    load(state);
  }

  @Override
  protected void prepare(CampaignState state) throws Exception {
    setup.prepareReload(state);
  }
}
