package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatEvent.Arc;
import com.starsector.prepatcher.headless.CombatEvent.Debris;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;

/**
 * An optional latest-value feed for a local consumer. Only the sampler thread writes the file.
 * An opened snapshot remains immutable across replacement. Readers can arrive, lag or quit
 * without handshakes, while complete history and per-tick effects remain in the optional archive.
 */
final class ViewPublisher {
  private static final int CAPACITY = 65536;
  private static final int HEADER = 40, WINDOW = 40, EFFECT = 72, MAX_EFFECTS = 256;
  private final Path dest, next;
  private final boolean bindings;
  private ByteBuffer buffer;

  // Only keep the encoded effects, never the scene. Drop whole old batches at the
  // window limit so any truncation belongs exclusively to the newest batch.
  private record Replay(int first, float previous, long before, double expires, byte[] data) {}
  private final ArrayDeque<Replay> history = new ArrayDeque<>();

  ViewPublisher(Path out, boolean bindings) {
    dest = out;
    this.bindings = bindings;
    next = out.resolveSibling(out.getFileName() + ".part");
  }

  private static boolean visible(CombatEvent event) {
    return event instanceof Arc || event instanceof Debris;
  }

  // HLV4 stores twelve little-endian words in record field order. Return the
  // display lifetime so one short arc cannot evict a longer-lived burst.
  private static double payload(ByteBuffer b, CombatEvent event) throws IOException {
    return switch (event) {
      case Arc a -> {
        b.putFloat(a.x()).putFloat(a.y()).putFloat(a.toX()).putFloat(a.toY()).putInt(a.fringe()).putInt(a.core())
            .putFloat(a.width()).putFloat(a.segmentLength()).putFloat(a.reduction()).putFloat(a.zigzag())
            .putFloat(a.flicker()).putInt(0);
        yield .18;
      }
      case Debris.Hit h -> {
        b.putFloat(h.x()).putFloat(h.y()).putFloat(h.vx()).putFloat(h.vy()).putFloat(h.angle())
            .putFloat(h.hpAfter()).putFloat(h.hullDamage()).putLong(0).putLong(0).putInt(0);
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
      for (var item : batch.frames()) for (var signal : item.events()) if (visible(signal.payload())) total++;
      if (batch.lostTicks() != 0) history.clear();
      for (var old : history) total += old.data.length / EFFECT;
      while (!history.isEmpty() && (total > MAX_EFFECTS || view.tick() - history.getFirst().first >= 8
          || view.elapsed() >= history.getFirst().expires))
        total -= history.removeFirst().data.length / EFFECT;
      bytes += WINDOW + EFFECT * Math.min(total, MAX_EFFECTS);
    }
    long maximum = HEADER + stride * CAPACITY + (batch == null ? 0 : WINDOW + EFFECT * MAX_EFFECTS);
    if (buffer == null || buffer.capacity() < bytes)
      buffer = ByteBuffer.allocate((int) Math.min(maximum, Math.max(4096, bytes * 2))).order(ByteOrder.LITTLE_ENDIAN);
    var b = buffer.clear();
    b.putInt(batch != null ? 0x34564c48 : bindings ? 0x32564c48 : 0x31564c48).putInt((int) bytes).putInt(view.tick())
        .putFloat(view.elapsed()).putLong(frame.fingerprint()).putInt(ships).putInt((int) mounts).putInt(shots)
        .putInt(beams);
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
    if (total > 0) {
      for (var old : history) b.put(old.data);
      int start = b.position();
      double expires = 0;
      long omit = total - MAX_EFFECTS;
      for (var item : batch.frames()) for (var signal : item.events()) {
        var event = signal.payload();
        if (!visible(event) || omit-- > 0) continue;
        var at = item.view();
        b.putInt(at.tick()).putFloat(at.elapsed()).putLong(signal.seed());
        expires = Math.max(expires, at.elapsed() + payload(b, event));
        b.putInt(signal.ordinal()).putInt(event.code());
      }
      if (b.position() > start && total <= MAX_EFFECTS) {
        byte[] data = new byte[b.position() - start];
        b.get(start, data);
        history.add(new Replay(batch.frames().getFirst().view().tick(), batch.previousElapsed(), before, expires, data));
      }
    }
    if (b.position() != bytes) throw new IOException("Wrong live snapshot length");
    return b.flip();
  }

  void publish(CombatFrame frame) throws IOException {
    write(encode(frame, null, 0, 0));
  }

  void publish(LatestFrames.Batch batch, long before, long through) throws IOException {
    write(encode(batch.latest(), batch, before, through));
  }

  private void write(ByteBuffer encoded) throws IOException {
    try (FileChannel file = FileChannel.open(next, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      while (encoded.hasRemaining()) file.write(encoded);
    }
    Files.move(next, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }
}
