import static com.starsector.prepatcher.headless.client.MissionProtocol.CAMPAIGN_INPUT;
import static com.starsector.prepatcher.headless.client.MissionProtocol.WINDOW;

import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.campaign.save.OOoO;
import com.fs.starfarer.launcher.C;
import com.starsector.prepatcher.headless.core.CampaignInput;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.PilotControls;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import com.starsector.prepatcher.headless.core.TitleClipboard;
import com.starsector.prepatcher.headless.core.TitleOwner;
import java.io.BufferedReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.TreeMap;

/** Recreate mod callbacks by repeating only the accepted New Game dialog. */
final class CreationJournal {
  private final long titleSeed;
  private final StringBuilder commands = new StringBuilder();
  private String window, start;
  private int frame;

  CreationJournal(long titleSeed) { this.titleSeed = titleSeed; }

  void begin() {
    window = Play.windowRecord();
    start = "N4\t" + titleSeed + "\t" + PilotControls.x() + "\t" + PilotControls.y() + "\t"
        + PilotControls.activeWindow() + "\t" + C.Ó00000().ÔO0000().getBoolean("canSkipTutorial", false);
    frame = 0;
    commands.setLength(0);
  }

  void input(ByteBuffer command) {
    if (start == null) return;
    if (command != null) commands.append(Play.journal(frame, "T", command));
    ++frame;
  }

  private static String text(String value) {
    return value == null ? "-" : Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }

  private static String decode(String encoded) {
    return encoded.equals("-") ? null : new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
  }

  private static String setup(OOoO cc) {
    // Check the accepted character before sector generation or mod scripts can change it.
    return cc.getStartingShip() + "\t" + cc.getStartingShips() + "\t" + cc.getDifficulty() + "\t"
        + cc.isIronMode() + "\t" + cc.isExtMode() + "\t" + cc.isCampaignHelpEnabled() + "\t"
        + cc.getSectorSize() + "\t" + cc.getSectorAge() + "\t" + cc.getStartingLocationName() + "\t"
        + cc.getScriptsBeforeTimePass().size() + "\t" + cc.getScripts().size();
  }

  private static String skills(OOoO cc) {
    var stats = cc.getCharacterData().getPerson().getStats();
    var skills = new TreeMap<String, Float>();
    for (var skill : stats.getSkillsCopy())
      if (skill.getLevel() > 0) skills.put(skill.getSkill().getId(), skill.getLevel());
    return "\t" + stats.getPoints() + "\t" + skills;
  }

  // Random names, portraits, person IDs and seeds can differ even with the same menu input.
  String accept(String removed, OOoO cc) {
    if (start == null) throw new IllegalStateException("New Game dialog not observed");
    var player = cc.getCharacterData();
    var person = player.getPerson();
    return window + removed + start + "\t" + cc.getSeed() + "\t" + text(cc.getSeedString()) + "\t"
        + text(player.getName()) + "\t" + person.getGender() + "\t" + text(person.getId()) + "\t"
        + text(player.getPortraitName()) + "\t" + text(player.getHonorific()) + "\t" + text(setup(cc) + skills(cc))
        + "\n" + commands + frame + "\tA\n";
  }

  static void controls(CampaignInput input, TitleOwner menu, ByteBuffer command) throws Exception {
    if (command.getInt(0) == WINDOW) menu.resize(command.getInt(4), command.getInt(8));
    else CampaignPlay.controls(input, command, CAMPAIGN_INPUT);
  }

  @SuppressWarnings("try")
  static TitleOwner.NewGame replay(String[] header, BufferedReader rows) throws Exception {
    if (header.length != 14) throw new IllegalArgumentException("Invalid New Game record");
    TitleOwner.restore("", Boolean.parseBoolean(header[5]));
    String seedString = decode(header[7]), name = decode(header[8]);
    try (var input = new CampaignInput(); var scope = StandaloneBattle.open()) {
      input.pointer(Integer.parseInt(header[2]), Integer.parseInt(header[3]), false, Boolean.parseBoolean(header[4]));
      input.bind();
      var scene = scope.title(Long.parseLong(header[1]));
      var menu = new TitleOwner(new PanelCommands(), null);
      scene.attach(menu);
      TitleOwner.Choice result = null;
      try {
        menu.newGame();
        // Live play opens the dialog during input and advances it before recording frame zero.
        scene.step(menu, java.util.List.of(), 1f / CombatSession.TICKS_PER_SECOND);
        String[] next = rows.readLine().split("\t");
        int frame = Integer.parseInt(next[0]);
        for (int tick = 0; result == null; ++tick) {
          if (tick >= frame) {
            if (tick != frame || next.length != 3 || !next[1].equals("T"))
              throw new AssertionError("Unexpected New Game input at frame " + tick);
            controls(input, menu, ByteBuffer.wrap(Base64.getDecoder().decode(next[2])).order(ByteOrder.LITTLE_ENDIAN));
            next = rows.readLine().split("\t");
            frame = Integer.parseInt(next[0]);
            if (frame <= tick) throw new AssertionError("Out of order New Game input at frame " + frame);
          }
          menu.draw();
          scene.snapshot();
          var events = input.poll();
          // A paste gesture can use only the accepted field. Never read or log the system clipboard here.
          try (var paste = new TitleClipboard(events,
              () -> events.stream().anyMatch(e -> e.isKeyDownEvent() && e.isCtrlDown()) ? name : seedString)) {
            result = scene.step(menu, events, 1f / CombatSession.TICKS_PER_SECOND);
          }
          if (result != null && (next.length != 2 || !next[1].equals("A") || tick + 1 != frame))
            throw new AssertionError("New Game acceptance diverged at frame " + (tick + 1));
        }
        if (!(result instanceof TitleOwner.NewGame game)) throw new AssertionError("Expected New Game");
        var cc = game.character();
        String choices = setup(cc);
        String actual = text(choices + skills(cc));
        // N3 was also written before the skill fields were added. Only accept that exact older payload.
        if (!actual.equals(header[13]) && !(header[0].equals("N3") && text(choices).equals(header[13])))
          throw new AssertionError("New Game choices diverged\nrecorded " + decode(header[13]) + "\nreplayed " + decode(actual));
        cc.setSeed(Long.parseLong(header[6]));
        cc.setSeedString(seedString);
        var player = cc.getCharacterData();
        player.setName(name, FullName.Gender.valueOf(header[9]));
        player.getPerson().setId(decode(header[10]));
        player.setPortraitName(decode(header[11]));
        player.setHonorific(decode(header[12]));
        return game;
      } finally {
        menu.clearMenu(true);
      }
    }
  }
}
