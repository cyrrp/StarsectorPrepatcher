import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.campaign.save.OOoO;
import com.fs.starfarer.title.TitleScreenState;
import java.nio.charset.StandardCharsets;

/** Keep RC10's title and character creation dialogs. Only the owner generates the sector. */
class NewGameTitle extends TitleScreenState {
  record Choice(long seed, byte[] character) {}

  private Choice pending;

  final Choice takeNewGame() {
    var result = pending;
    pending = null;
    return result;
  }

  @Override
  public void dialogDismissed(com.fs.starfarer.ui.oo0OOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOO dialog, int result) {
    // When no skill points remain RC10 calls this method recursively with the same final dialog.
    if (result != 0 || !dialog.getClass().getName().equals("com.fs.starfarer.campaign.save.super")) {
      super.dialogDismissed(dialog, result);
      return;
    }
    try {
      var cc = (OOoO) dialog.getClass().getMethod("getGameData").invoke(dialog);
      var serializer = CampaignGameManager.class.getMethod("new", String.class)
          .invoke(null, CampaignGameManager.õ00000);
      String xml = (String) serializer.getClass().getMethod("toXML", Object.class).invoke(serializer, cc);
      pending = new Choice(cc.getSeed(), xml.getBytes(StandardCharsets.UTF_8));
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Could not accept RC10 character", e);
    }
  }
}
