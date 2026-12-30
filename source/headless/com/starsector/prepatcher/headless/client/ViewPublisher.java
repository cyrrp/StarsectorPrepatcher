package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatEvent.Arc;
import com.starsector.prepatcher.headless.CombatEvent.Debris;
import com.starsector.prepatcher.headless.CombatEvent.Exhaust;
import com.starsector.prepatcher.headless.CombatEvent.Magic.Beam;
import com.starsector.prepatcher.headless.CombatEvent.Magic.Sprite;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Set;

/**
 * An optional latest-value feed for a local consumer. Only the sampler thread writes the file.
 * An opened snapshot remains immutable across replacement. Readers can arrive, lag or quit
 * without handshakes, while complete history and per-tick effects remain in the optional archive.
 */
final class ViewPublisher {
  private static final int CAPACITY = 65536;
  private static final int HEADER = 40, WINDOW = 40, EFFECT = 72, MAX_EFFECTS = 256;
  // Only the HLV5 tag differs. Sprite and Beam share the Magic seed stream (code 8).
  private static final int FAKE_BEAM = 11, SINGLE = 12;
  private final Path dest, next;
  private final boolean bindings;
  private final Set<String> sprites;
  private ByteBuffer buffer;
  private final Heads heads;

  // One self-contained TLV for the current batch. Never add it to Replay or evict another event.
  private static final class Heads {
    private static final int TAG = 14, SIZE = 60;
    private static final int CAP = (MAX_EFFECTS * EFFECT - 24) / SIZE;
    // At most 306 heads fit. No boxed map entries or allocations per exhaust point.
    final int[] index = new int[512], flags = new int[CAP];
    final float[] times = new float[CAP];
    final Exhaust.Point[] points = new Exhaust.Point[CAP];
    int count, previous;

    void begin(long lostTicks) {
      if (lostTicks != 0) previous = 0;
      java.util.Arrays.fill(index, 0);
      count = 0;
    }

    void accept(Exhaust e, int tick, float time, int end) {
      if (count > CAP || e instanceof Exhaust.Start) return;
      int key = e.emitter() & (index.length - 1);
      while (index[key] != 0 && points[index[key] - 1].emitter() != e.emitter()) key = (key + 1) & (index.length - 1);
      int i = index[key] - 1;
      if (e instanceof Exhaust.Point p) {
        if (p.start() == null || !(p.alpha() > 0)) return;
        if (i < 0 || points[i].segment() != p.segment()) {
          i = count++;
          if (i == CAP) return;
          index[key] = i + 1;
        }
        points[i] = p;
        times[i] = time;
        flags[i] = (end - tick) << 8;
      } else if (i >= 0) flags[i] |= e instanceof Exhaust.Stop ? 16 : 8;
    }

    void append(ByteBuffer b, int from, int first, int tick, float time, long total) {
      int n = count;
      if (n == 0) return;
      // Link nonempty batches, including one that did not fit. Pauses leave the link alone.
      int link = previous;
      previous = tick + 1;
      if (total >= MAX_EFFECTS || n > (MAX_EFFECTS * EFFECT - (b.position() - from) - 24) / SIZE) return;
      b.putInt(tick).putFloat(time).putLong(first).putInt(link).putShort((short) TAG).putShort((short) (SIZE * n));
      for (int j = 0; j < n; j++) {
        var p = points[j];
        var s = p.start();
        int flags = (s.mode().equals("WIDEN") ? 1 : s.mode().equals("NARROW") ? 2 : 0)
            | (s.blend().equals("SMOKE") ? 4 : 0) | this.flags[j];
        b.putInt(s.emitter()).putInt(p.segment()).putFloat(p.x()).putFloat(p.y()).putFloat(p.vx()).putFloat(p.vy())
            .putFloat(p.alpha()).putInt(s.argb()).putFloat(s.width()).putFloat(s.duration()).putFloat(s.minSeg())
            .putFloat(s.maxSeg()).putFloat(s.mult()).putInt(flags).putFloat(times[j]);
      }
      b.putInt(HEADER + 12, (int) total + 1).putLong(HEADER + 32, total + 1);
    }
  }

  // Only keep the encoded effects, never the scene. Drop whole old batches at the
  // window limit so any truncation belongs exclusively to the newest batch.
  private record Replay(int first, float previous, long before, double expires, int count, byte[] data) {
  }
  private final ArrayDeque<Replay> history = new ArrayDeque<>();

  ViewPublisher(Path out, boolean bindings) {
    this(out, bindings, Set.of());
  }

  ViewPublisher(Path out, boolean bindings, Set<String> sprites) {
    this(out, bindings, sprites, false);
  }

  ViewPublisher(Path out, boolean bindings, Set<String> sprites, boolean trails) {
    if (trails && !bindings) throw new IllegalArgumentException("HLV5 requires material bindings");
    heads = trails ? new Heads() : null;
    this.sprites = Set.copyOf(sprites);
    dest = out;
    this.bindings = bindings;
    next = out == null ? null : out.resolveSibling(out.getFileName() + ".part");
  }

  private boolean visible(CombatEvent event) {
    if (event instanceof Arc || event instanceof Debris) return true;
    if (sprites.isEmpty() && heads == null) return false;
    if (event instanceof Beam b)
      return b.duration() >= 0 && b.fade() >= 0 && b.duration() + b.fade() > 0 && b.width() > 0 && b.length() > 0;
    if (!(event instanceof Sprite s)) return false;
    // Both forms use a centered additive sprite with no anchor or delay.
    var i = s.image();
    if (!s.layer().equals("BELOW_INDICATORS_LAYER") || s.source() != 0 || s.parent() || s.fadeOnDeath()
        || s.noise().hasDelay() || i.id() <= 0 || !sprites.contains(i.texture()) || i.cx() != -1 || i.cy() != -1
        || i.alpha() != 1 || i.u() != 0 || i.v() != 0 || i.du() != 1 || i.dv() != 1 || i.src() != 770 || i.dst() != 1)
      return false;
    if (s.kind().equals("SINGLE")) return i.width() > 0 && i.height() > 0;
    return s.kind().equals("BATTLE") && s.vx() == 0 && s.vy() == 0 && s.gx() > 0 && s.gy() > 0 && s.fadeIn() >= 0
        && s.full() >= s.fadeIn() && s.fadeOut() > s.full() && i.width() == 0 && i.height() == 0;
  }

  // Encode the fields once for both formats. HLV4 adds padding after this payload.
  private static double payload(ByteBuffer b, CombatEvent event, float previous, float elapsed) throws IOException {
    return switch (event) {
      case Beam e -> {
        b.putFloat(e.duration()).putFloat(e.fade()).putFloat(e.width()).putFloat(e.x()).putFloat(e.y())
            .putFloat(e.angle()).putFloat(e.length()).putInt(e.coreARGB()).putInt(e.fringeARGB());
        yield (double) e.duration() + e.fade();
      }
      case Sprite s -> {
        var i = s.image();
        b.putFloat(s.x()).putFloat(s.y());
        if (s.kind().equals("SINGLE")) {
          b.putFloat(i.width()).putFloat(i.height()).putFloat(i.angle()).putInt(i.argb()).putInt(i.id());
          yield 0;
        }
        b.putFloat(s.gx()).putFloat(s.gy()).putFloat(i.angle()).putFloat(s.spin()).putFloat(s.fadeIn())
            .putFloat(s.full()).putFloat(s.fadeOut()).putFloat(previous).putInt(i.argb()).putInt(i.id());
        yield (double) previous + s.fadeOut() - elapsed;
      }
      case Arc a -> {
        b.putFloat(a.x()).putFloat(a.y()).putFloat(a.toX()).putFloat(a.toY()).putInt(a.fringe()).putInt(a.core())
            .putFloat(a.width()).putFloat(a.segmentLength()).putFloat(a.reduction()).putFloat(a.zigzag())
            .putFloat(a.flicker());
        yield .18;
      }
      case Debris.Hit h -> {
        b.putFloat(h.x()).putFloat(h.y()).putFloat(h.vx()).putFloat(h.vy()).putFloat(h.angle()).putFloat(h.hpAfter())
            .putFloat(h.hullDamage());
        yield 2;
      }
      case Debris.Burst d -> {
        int size = switch (d.size()) {
          case "SMALL" -> 0;
          case "MEDIUM" -> 1;
          case "LARGE" -> 2;
          default -> throw new IOException("Unknown debris size " + d.size());
        };
        b.putFloat(d.x()).putFloat(d.y()).putFloat(d.vx()).putFloat(d.vy()).putInt(size).putInt(d.count())
            .putFloat(d.angle()).putFloat(d.spread()).putFloat(d.minSpeed()).putFloat(d.speedRange())
            .putFloat(d.maxSpin()).putInt(d.rgb() == null ? -1 : d.rgb());
        yield 2 + size;
      }
      default -> throw new AssertionError(event);
    };
  }

  private ByteBuffer encode(CombatFrame frame, LatestFrames.Batch batch, long before, long through) throws IOException {
    var view = frame.view();
    int ships = view.ships().size(), shots = view.shots().size(), beams = view.beams().size();
    long mounts = 0, visible = (long) shots + beams;
    for (var ship : view.ships()) {
      mounts += ship.mounts().size();
      var s = ship.surface();
      boolean present =
          s == null ? ship.asset().width() != 0 && ship.asset().height() != 0 : s.width() != 0 && s.height() != 0;
      if (present) visible++;
      if (ship.shieldOn()) visible++;
    }
    long stride = bindings ? 80 : 60;
    long bytes = HEADER + stride * ships + 16 * mounts + 32L * (shots + (long) beams);
    if (visible + mounts > CAPACITY || bytes > HEADER + stride * CAPACITY)
      throw new IOException("Oversized live snapshot at " + view.tick());
    long total = 0;
    if (batch != null) {
      if (heads != null) heads.begin(batch.lostTicks());
      for (var item : batch.frames()) for (var signal : item.events()) {
        if (visible(signal.payload())) total++;
        else if (heads != null && signal.payload() instanceof Exhaust e)
          heads.accept(e, item.view().tick(), item.view().elapsed(), view.tick());
      }
      if (batch.lostTicks() != 0) history.clear();
      for (var old : history) total += old.count;
      while (!history.isEmpty() && (total > MAX_EFFECTS || view.tick() - history.getFirst().first >= 8
          || view.elapsed() >= history.getFirst().expires))
        total -= history.removeFirst().count;
      bytes += WINDOW + EFFECT * (heads == null ? Math.min(total, MAX_EFFECTS) : MAX_EFFECTS);
    }
    long maximum = HEADER + stride * CAPACITY + (batch == null ? 0 : WINDOW + EFFECT * MAX_EFFECTS);
    if (buffer == null || buffer.capacity() < bytes)
      buffer = ByteBuffer.allocate((int) Math.min(maximum, Math.max(4096, bytes * 2))).order(ByteOrder.LITTLE_ENDIAN);
    var b = buffer.clear();
    boolean tagged = !sprites.isEmpty() || heads != null;
    int format = batch != null ? (tagged ? 5 : 4) : (bindings ? 2 : 1);
    b.putInt(0x30564c48 | (format << 24)).putInt((int) bytes).putInt(view.tick()).putFloat(view.elapsed())
        .putLong(frame.fingerprint()).putInt(ships).putInt((int) mounts).putInt(shots).putInt(beams);
    // Cumulative counts let a late reader detect losses at either side of the atomic file.
    if (batch != null) {
      var old = history.peek();
      b.putInt(bindings ? 1 : 0).putInt(old == null ? batch.frames().getFirst().view().tick() : old.first)
          .putFloat(old == null ? batch.previousElapsed() : old.previous).putInt((int) Math.min(total, MAX_EFFECTS))
          .putLong(old == null ? before : old.before).putLong(through).putLong(total);
    }
    for (var ship : view.ships()) {
      b.putInt(ship.id()).putInt(ship.owner()).putFloat(ship.x()).putFloat(ship.y()).putFloat(ship.facing());
      var s = ship.surface();
      if (s == null) {
        var a = ship.asset();
        b.putFloat(a.width()).putFloat(a.height()).putFloat(a.cx()).putFloat(a.cy());
      } else {
        b.putFloat(s.width()).putFloat(s.height()).putFloat(s.cx()).putFloat(s.cy());
      }
      b.putInt((ship.phased() ? 1 : 0) | (ship.shieldOn() ? 2 : 0));
      b.putFloat(ship.shieldFacing()).putFloat(ship.shieldArc()).putFloat(ship.shieldRadius()).putFloat(ship.hp())
          .putFloat(ship.flux());
      if (bindings) {
        if (s == null) throw new IOException("Missing surface at tick " + view.tick());
        b.putInt(s.id()).putFloat(s.u()).putFloat(s.v()).putFloat(s.du()).putFloat(s.dv());
      }
    }
    for (var ship : view.ships()) {
      for (var mount : ship.mounts())
        b.putInt(ship.id()).putFloat(mount.x()).putFloat(mount.y()).putFloat(mount.angle());
    }
    for (var shot : view.shots()) {
      b.putLong(shot.id()).putInt(shot.owner()).putInt(shot.missile() ? 1 : 0).putFloat(shot.x()).putFloat(shot.y())
          .putFloat(shot.facing()).putInt(0);
    }
    for (var beam : view.beams()) {
      b.putLong(beam.id()).putFloat(beam.x()).putFloat(beam.y()).putFloat(beam.toX()).putFloat(beam.toY())
          .putFloat(beam.width()).putFloat(beam.brightness());
    }
    int effectStart = b.position();
    if (total > 0) {
      for (var old : history) b.put(old.data);
      int start = b.position();
      int count = 0;
      double expires = 0;
      long omit = total - MAX_EFFECTS;
      float previous = batch.previousElapsed();
      for (var item : batch.frames()) {
        var at = item.view();
        int spriteOrder = 0, beamOrder = 0, singleOrder = 0;
        for (var signal : item.events()) {
          var event = signal.payload();
          if (!visible(event)) continue;
          int tag = event.code(), order = signal.ordinal();
          if (event instanceof Beam) {
            tag = FAKE_BEAM;
            order = beamOrder++;
          } else if (event instanceof Sprite s) {
            if (s.kind().equals("SINGLE")) {
              tag = SINGLE;
              order = singleOrder++;
            } else order = spriteOrder++;
          }
          if (omit-- > 0) continue;
          b.putInt(at.tick()).putFloat(at.elapsed()).putLong(signal.seed());
          // HLV5 prefixes each payload with its type and size so older readers can skip a new effect.
          if (tagged) b.putInt(order).putShort((short) tag).putShort((short) 0);
          int offset = b.position();
          expires = Math.max(expires, at.elapsed() + payload(b, event, previous, at.elapsed()));
          if (tagged) {
            b.putShort(offset - 2, (short) (b.position() - offset));
          } else {
            while (b.position() < offset + 48) b.putInt(0);
            b.putInt(order).putInt(event.code());
          }
          count++;
        }
        previous = at.elapsed();
      }
      if (b.position() > start && total <= MAX_EFFECTS) {
        byte[] data = new byte[b.position() - start];
        b.get(start, data);
        history.add(
            new Replay(batch.frames().getFirst().view().tick(), batch.previousElapsed(), before, expires, count, data));
      }
    }
    if (batch != null && heads != null) {
      heads.append(b, effectStart, batch.frames().getFirst().view().tick(), view.tick(), view.elapsed(), total);
      java.util.Arrays.fill(heads.points, null);
    }
    if (tagged && b.position() <= bytes) b.putInt(4, b.position());
    else if (b.position() != bytes) throw new IOException("Wrong live snapshot length");
    return b.flip();
  }

  void publish(CombatFrame frame) throws IOException {
    write(encode(frame, null, 0, 0));
  }

  void publish(LatestFrames.Batch batch, long before, long through) throws IOException {
    write(encode(batch.latest(), batch, before, through));
  }

  /** The caller consumes this buffer before encoding the next frame. */
  ByteBuffer packet(LatestFrames.Batch batch, long before, long through) throws IOException {
    return encode(batch.latest(), batch, before, through);
  }

  private void write(ByteBuffer encoded) throws IOException {
    try (FileChannel file = FileChannel.open(next, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      while (encoded.hasRemaining()) file.write(encoded);
    }
    Files.move(next, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }
}
