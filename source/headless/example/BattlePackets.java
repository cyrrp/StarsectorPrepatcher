import com.fs.starfarer.campaign.fleet.FleetMember;
import com.starsector.prepatcher.headless.client.MissionProtocol;
import com.starsector.prepatcher.headless.core.HudCommands;
import com.starsector.prepatcher.headless.core.HudCommands.Ripple;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;

/** World effects sent alongside the panel, and the final mission report for replay. */
final class BattlePackets {
  private BattlePackets() {}

  // Repeat a complete list across dropped frames, including the 150 ms interpolation interval.
  static final class Ripples {
    private static final int RINGS = HudCommands.MAX_RIPPLES;
    private record Wave(float start, Ripple r) {}
    private final ArrayDeque<Wave> waves = new ArrayDeque<>();

    void advance(float elapsed, List<Ripple> arrivals) {
      if (waves.isEmpty() && arrivals.isEmpty()) return;
      waves.removeIf(w -> {
        float age = elapsed - w.start - .15f;
        return w.r.frame() + age * w.r.rate() >= 60 || w.r.power() + age * w.r.slope() <= 0;
      });
      for (var r : arrivals) {
        if (waves.size() == RINGS) waves.removeFirst();
        waves.addLast(new Wave(elapsed, r));
      }
    }

    int bytes() { return waves.isEmpty() ? 0 : 8 + waves.size() * 64; }

    void write(ByteBuffer b) {
      if (waves.isEmpty()) return;
      b.limit(b.capacity()).putInt(0x314c5052).putInt(waves.size() * 64);
      for (var w : waves) {
        var r = w.r;
        b.putFloat(w.start).putFloat(r.x()).putFloat(r.y()).putFloat(r.vx()).putFloat(r.vy())
            .putFloat(r.size()).putFloat(r.growth()).putFloat(r.limit()).putFloat(r.power()).putFloat(r.slope())
            .putFloat(r.frame()).putFloat(r.rate()).putFloat(r.arcStart()).putFloat(r.arcEnd())
            .putFloat(r.attenuation()).putInt(r.flipped() ? 1 : 0);
      }
    }
  }

  static byte[] overlay(List<HudCommands.Line> lines, byte[] panels) {
    if (lines.isEmpty()) return panels;
    int bytes = Math.multiplyExact(32, lines.size());
    var b = ByteBuffer.allocate(8 + bytes + panels.length).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x314e494c).putInt(bytes);
    for (var l : lines) b.putFloat(l.x()).putFloat(l.y()).putFloat(l.dx1()).putFloat(l.dy1())
        .putFloat(l.dx2()).putFloat(l.dy2()).putFloat(l.width()).putInt(l.rgba());
    b.put(panels);
    return b.array();
  }

  private static void string(ByteBuffer dst, String text) {
    byte[] data = text.getBytes(StandardCharsets.UTF_8);
    dst.putInt(data.length).put(data);
  }

  // The owner's stock result dialog has already processed combat exactly once.
  static ByteBuffer results(com.fs.starfarer.combat.C.E result) {
    var out = MissionProtocol.packet(MissionProtocol.RESULTS, 64000 - 4);
    out.putInt(result.Ó00000().getOwner()).putFloat(result.ö00000());
    string(out, result.õ00000());
    string(out, result.Ø00000());
    var scores = new java.util.IdentityHashMap<FleetMember, Integer>();
    for (var entry : result.OO0000()) scores.put(entry.o00000(), entry.Ò00000());
    for (var manager : List.of(result.Ó00000(), result.Ô00000())) {
      var members = manager.getFleet().Ó00000();
      out.putInt(members.size());
      for (var member : members) {
        string(out, manager.getFinalStatus(member));
        out.putInt(scores.getOrDefault(member, Integer.MIN_VALUE));
      }
    }
    return out.flip();
  }
}
