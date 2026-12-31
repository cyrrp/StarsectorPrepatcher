import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.C.E;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatFleetManager;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Display binding for the installed result dialog and the title screen's high-score check. */
final class MissionResult extends E {
  private final int winner;
  private final float score;
  private final String title, summary;
  private final Side first, second;
  private final List<E.o> scores = new ArrayList<>();

  private static String text(ByteBuffer data) {
    byte[] bytes = new byte[data.getInt()];
    data.get(bytes);
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private final class Side extends CombatFleetManager {
    private final IdentityHashMap<FleetMember, String> statuses = new IdentityHashMap<>();

    Side(CombatFleetManager fleet, ByteBuffer data) {
      super(fleet.getFleet(), fleet.getGoal(), true);
      var members = getFleet().Ó00000();
      if (data.getInt() != members.size()) throw new IllegalArgumentException("Invalid final roster");
      for (var member : members) {
        // The native roster compares its fixed status strings by identity.
        statuses.put(member, text(data).intern());
        int points = data.getInt();
        if (points != Integer.MIN_VALUE) scores.add(new E.o(member, points));
      }
    }

    @Override public String getFinalStatus(FleetMember member) { return statuses.get(member); }
  }

  MissionResult(ByteBuffer data) {
    super(data.getInt(data.position()));
    winner = data.getInt();
    score = data.getFloat();
    title = text(data);
    summary = text(data);
    var engine = CombatEngine.getInstance();
    first = new Side(engine.getFleetManager(winner), data);
    second = new Side(engine.getFleetManager(1 - winner), data);
    if (data.hasRemaining()) throw new IllegalArgumentException("Trailing mission result");
  }

  @Override public CombatFleetManager Ó00000() { return first; }
  @Override public CombatFleetManager Ô00000() { return second; }
  @Override public float ö00000() { return score; }
  @Override public boolean Ö00000() { return winner == 0; }
  @Override public String õ00000() { return title; }
  @Override public String Ø00000() { return summary; }
  @Override public List<E.o> OO0000() { return scores; }
}
