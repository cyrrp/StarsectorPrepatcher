import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.zip.ZipFile;

/** Observe exactly one fresh RC10 slot, without retaining its contents or its name in logs. */
final class CampaignSave {
  private final boolean initial;
  private Path slot;
  private boolean verified;
  private int before, after, failed;

  CampaignSave() {
    this(true);
  }

  CampaignSave(boolean initial) {
    this.initial = initial;
  }

  private String prefix() {
    return initial ? "[Campaign] " : "[Checkpoint] ";
  }

  void before(Path saves, String name, boolean generating) {
    if (++before != 1 || after != 0 || failed != 0 || generating != initial || name == null
        || !name.matches("save_[A-Za-z0-9|^]*_-?[0-9]+"))
      throw new AssertionError("Unexpected beforeGameSave or invalid initial slot");
    slot = saves.resolve(name);
    if (!Files.notExists(slot, LinkOption.NOFOLLOW_LINKS))
      throw new AssertionError("Initial campaign slot is not fresh");
    System.out.println(prefix() + "beforeGameSave isGeneratingNewGame=" + generating);
  }

  void after(boolean generating) {
    if (++after != 1 || before != 1 || failed != 0 || generating != initial)
      throw new AssertionError("Unexpected afterGameSave");
    System.out.println(prefix() + "afterGameSave isGeneratingNewGame=" + generating);
  }

  void failed() {
    failed++;
    System.out.println(prefix() + "onGameSaveFailed count=" + failed);
  }

  private static long size(Path file) throws IOException {
    long bytes = Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) ? Files.size(file) : 0;
    if (bytes == 0) throw new IOException("Missing or empty " + file.getFileName());
    return bytes;
  }

  void verify(Path saves, String name) throws IOException {
    verified = false;
    if (before != 1 || after != 1 || failed != 0 || slot == null || !slot.equals(saves.resolve(name))
        || !Files.isDirectory(slot, LinkOption.NOFOLLOW_LINKS))
      throw new IllegalStateException(
          "Incomplete initial save before=" + before + " after=" + after + " failed=" + failed);
    try (var files = Files.list(slot)) {
      if (files.anyMatch(p -> p.getFileName().toString().endsWith(".inprogress")))
        throw new IOException("Unfinished campaign save");
    }
    long descriptor = size(slot.resolve("descriptor.xml"));
    Path xml = slot.resolve("campaign.xml");
    Path zip = slot.resolve("campaign.zip");
    boolean zipped = Files.exists(zip, LinkOption.NOFOLLOW_LINKS);
    if (zipped == Files.exists(xml, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Expected exactly one campaign payload");
    long bytes = size(zipped ? zip : xml);
    String format;
    if (zipped) {
      format = "zip";
      try (var archive = new ZipFile(zip.toFile())) {
        var entry = archive.getEntry("campaign.xml");
        if (entry == null || entry.isDirectory() || entry.getSize() <= 0)
          throw new IOException("No campaign data in save archive");
      }
    } else {
      // PP keeps the .xml filename when emitting a Zstandard frame.
      try (var input = new DataInputStream(Files.newInputStream(xml))) {
        int header = input.readInt();
        if (header == 0x28b52ffd) format = "zstd";
        else if (header >>> 24 == '<') format = "xml";
        else throw new IOException("Unexpected campaign payload header");
      }
    }
    System.out.printf("%s%s verified before=%d after=%d failed=%d format=%s bytes=%d descriptor=%d%n", prefix(),
        initial ? "initial save" : "save", before, after, failed, format, bytes, descriptor);
    verified = true;
  }

  Path takeSlot(Path saves) throws IOException {
    if (!verified || !slot.getParent().equals(saves) || !slot.toRealPath().equals(slot))
      throw new IllegalStateException("Expected a verified private save");
    verified = false;
    // RC10 retries with .bak and .inprogress after an error. Neither may mask a failed load.
    for (String file : new String[]{"descriptor.xml", "campaign.xml", "campaign.zip"}) {
      if (!Files.notExists(slot.resolve(file + ".bak"), LinkOption.NOFOLLOW_LINKS)
          || !Files.notExists(slot.resolve(file + ".inprogress"), LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Unexpected recovery file for " + file);
    }
    return slot;
  }
}
