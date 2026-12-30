import com.fs.starfarer.api.StarsectorPrepatcherSaveStreams;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Synthetic slots in the test runner's temporary directory. No engine instance or serialization. */
public final class CampaignSaveCheck {
  private static final String NAME = "save_Test_42";
  private static final Path SAVES = Path.of("saves").toAbsolutePath();

  @FunctionalInterface
  interface Attempt {
    void run() throws IOException;
  }

  private static void reject(Attempt attempt) {
    try {
      attempt.run();
    } catch (AssertionError | IllegalStateException | IOException expected) {
      return;
    }
    throw new AssertionError("Invalid initial save accepted");
  }

  private static void zip(Path target, String entry, String content) throws IOException {
    try (var archive = new ZipOutputStream(Files.newOutputStream(target))) {
      archive.putNextEntry(new ZipEntry(entry));
      archive.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
  }

  public static void main(String[] args) throws Exception {
    Files.createDirectory(SAVES);
    Files.createDirectory(SAVES.resolve("common"));
    reject(() -> new CampaignSave().before(SAVES, "../" + NAME, true));
    reject(() -> new CampaignSave().before(SAVES, NAME, false));
    reject(() -> new CampaignSave().after(true));
    reject(() -> new CampaignSave(false).after(false));
    reject(() -> new CampaignSave(false).before(SAVES, NAME, true));
    var mid = new CampaignSave(false);
    mid.before(SAVES, NAME, false);
    reject(() -> mid.after(true));
    var active = new CampaignSave(false);
    active.before(SAVES, NAME, false);
    active.after(false);
    reject(() -> active.verify(SAVES, NAME));
    var repeat = new CampaignSave();
    repeat.before(SAVES, NAME, true);
    reject(() -> repeat.before(SAVES, NAME, true));
    var late = new CampaignSave();
    late.before(SAVES, NAME, true);
    reject(() -> late.after(false));
    var failed = new CampaignSave();
    failed.before(SAVES, NAME, true);
    failed.failed();
    reject(() -> failed.after(true));

    var save = new CampaignSave();
    save.before(SAVES, NAME, true);
    var slot = Files.createDirectory(SAVES.resolve(NAME));
    reject(() -> new CampaignSave().before(SAVES, NAME, true));
    var xml = Files.writeString(slot.resolve("campaign.xml"), "<sector/>");
    var descriptor = Files.writeString(slot.resolve("descriptor.xml"), "<descriptor/>");
    Attempt verify = () -> save.verify(SAVES, NAME);
    reject(verify);
    reject(() -> save.takeSlot(SAVES));
    save.after(true);
    verify.run();
    active.verify(SAVES, NAME);
    reject(() -> save.takeSlot(SAVES.resolve("common")));
    if (!slot.equals(save.takeSlot(SAVES))) throw new AssertionError("Unexpected reload slot");
    reject(() -> save.takeSlot(SAVES));
    reject(() -> save.verify(SAVES, "save_Test_43"));
    Files.writeString(descriptor, "");
    reject(verify);
    Files.writeString(descriptor, "<descriptor/>");
    Files.writeString(xml, "garbage");
    reject(verify);
    try (var stream = StarsectorPrepatcherSaveStreams.write(Files.newOutputStream(xml))) {
      stream.write("<sector/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    verify.run();
    Files.delete(xml);
    reject(verify);
    Files.createSymbolicLink(xml, descriptor.getFileName());
    reject(verify);
    Files.delete(xml);
    var archive = slot.resolve("campaign.zip");
    zip(archive, "other.xml", "<sector/>");
    reject(verify);
    zip(archive, "campaign.xml", "");
    reject(verify);
    zip(archive, "campaign.xml", "<sector/>");
    verify.run();
    var backup = Files.writeString(slot.resolve("descriptor.xml.bak"), "<descriptor/>");
    reject(() -> save.takeSlot(SAVES));
    Files.delete(backup);
    Files.writeString(xml, "<sector/>");
    reject(verify);
    Files.move(xml, slot.resolve("campaign.xml.inprogress"));
    reject(verify);
    reject(() -> save.after(true));
    System.out.println("PASS initial campaign save callbacks and file checks");
  }
}
