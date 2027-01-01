import static com.starsector.prepatcher.headless.client.MissionProtocol.*;

import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.campaign.save.LoadGameDialog;
import com.fs.starfarer.campaign.save.OOoO;
import com.fs.starfarer.launcher.C;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.starfarer.title.ooOO;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** RC10 owns the title and slot selection. Only the owner JVM creates or loads a sector. */
class NewGameTitle extends TitleScreenState {
  private ByteBuffer pending;

  final ByteBuffer takeRequest() {
    var result = pending;
    pending = null;
    return result;
  }

  static void restore(String slot, boolean canSkipTutorial) {
    var prefs = C.Ó00000().ÔO0000();
    var saves = Path.of(StarfarerSettings.oÓ0000()).toAbsolutePath().normalize();
    // A fresh in-memory owner can return without saving or loading in this session.
    String previous = prefs.get("continue", null);
    if (slot.isEmpty() && previous != null) slot = Path.of(previous).getFileName().toString();
    var path = saves.resolve(slot).normalize();
    if (saves.equals(path.getParent()) && slot.equals(path.getFileName().toString())
        && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) prefs.put("continue", path.toString());
    else prefs.remove("continue");
    if (canSkipTutorial) prefs.putBoolean("canSkipTutorial", true);
  }

  final void loadError(String message) throws ReflectiveOperationException {
    var show = TitleScreenState.class.getDeclaredMethod("showMessageDialog", String.class);
    show.setAccessible(true);
    show.invoke(this, "Error loading saved game:\n" + message);
  }

  private void load(String slot) {
    pending = text(LOAD_GAME, slot, 0).flip();
  }

  @Override
  public void menuItemSelected(ooOO.o.o item) {
    if (pending != null) return;
    if (item != ooOO.o.o.OO0000) {
      super.menuItemSelected(item);
      return;
    }
    // Continue. The original handler would immediately deserialize the sector here.
    var directory = C.Ó00000().ÔO0000().get("continue", null);
    if (directory != null) load(Path.of(directory).getFileName().toString());
  }

  @Override
  public void dialogDismissed(com.fs.starfarer.ui.oo0OOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOO dialog, int result) {
    if (pending != null) return;
    if (result == 0 && dialog instanceof LoadGameDialog load) {
      var selected = load.getSelectedData();
      if (selected != null) load(selected.getSaveDir().getName());
      else super.dialogDismissed(dialog, 1);
      return;
    }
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
      byte[] character = xml.getBytes(StandardCharsets.UTF_8);
      pending = packet(NEW_GAME, 8 + character.length).putLong(cc.getSeed()).put(character).flip();
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Could not accept RC10 character", e);
    }
  }
}
