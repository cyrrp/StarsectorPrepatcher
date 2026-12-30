import com.starsector.prepatcher.headless.core.CampaignView;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Delta rows by list index. A frame's two list sizes also truncate previous lists. */
final class SectorWriter implements AutoCloseable {
  private final BufferedWriter out;
  private int sequence;
  private List<CampaignView.SystemView> systems = List.of();
  private List<CampaignView.Market> markets = List.of();

  SectorWriter(Path path) throws IOException {
    out = Files.newBufferedWriter(path);
    out.write("SECTOR\t3\t60\t144000\n");
  }

  private static String label(String s) {
    if (s == null) return "-";
    return "=" + s.replace("%", "%25").replace("\t", "%09").replace("\r", "%0D").replace("\n", "%0A");
  }

  void commit(CampaignView view, String action) throws IOException {
    var state = view.state();
    out.write("FRAME\t" + sequence + "\t" + state.tick() + "\t" + action + "\t" + state.elapsedMs() + "\t"
        + state.stop() + "\t" + state.paused() + "\t" + label(state.dialog()) + "\t" + label(state.plugin()) + "\t"
        + state.marketInputs() + "\t" + state.marketDeliveries() + "\t" + view.systems().size() + "\t"
        + view.markets().size() + "\n");
    var p = view.player();
    if (p == null) out.write("PLAYER\n");
    else {
      out.write("PLAYER\t" + label(p.system()) + "\t" + p.x() + "\t" + p.y() + "\t" + p.vx() + "\t" + p.vy() + "\t"
          + p.facing() + "\t" + p.credits() + "\t" + p.crew() + "\t" + p.members().size() + "\n");
      for (int i = 0; i < p.members().size(); i++) {
        var member = p.members().get(i);
        out.write("MEMBER\t" + i + "\t" + label(member.id()) + "\t" + label(member.spec()) + "\t"
            + label(member.variant()) + "\t" + (member.baseCR() == null ? "-" : member.baseCR()) + "\t"
            + (member.firstHullFraction() == null ? "-" : member.firstHullFraction()) + "\t" + label(member.hull())
            + "\t" + member.permanentMods().size());
        for (String id : member.permanentMods()) out.write("\t" + label(id));
        out.write("\n");
      }
    }
    for (int i = 0; i < view.systems().size(); i++) {
      var s = view.systems().get(i);
      if (i < systems.size() && systems.get(i).equals(s)) continue;
      out.write("SYSTEM\t" + i + "\t" + label(s.name()) + "\t" + s.generated() + "\t" + s.x() + "\t" + s.y() + "\n");
    }
    for (int i = 0; i < view.markets().size(); i++) {
      var m = view.markets().get(i);
      if (i < markets.size() && markets.get(i).equals(m)) continue;
      out.write("MARKET\t" + i + "\t" + label(m.id()) + "\t" + label(m.name()) + "\t" + label(m.system()) + "\t"
          + label(m.faction()) + "\t" + m.size() + "\t" + m.playerOwned() + "\t" + m.hidden() + "\n");
    }
    systems = view.systems();
    markets = view.markets();
    out.write("END\t" + sequence++ + "\n");
  }

  @Override
  public void close() throws IOException {
    out.close();
  }
}
