import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatEvent.Arc;
import com.starsector.prepatcher.headless.client.LatestFrames;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * An optional latest-value feed for a local consumer. Only the sampler thread writes the file.
 * An opened snapshot remains immutable across replacement. Readers can arrive, lag or quit
 * without handshakes, while complete history and per-tick effects remain in the optional archive.
 */
final class ViewPublisher {
  private static final int CAPACITY = 65536;
  private static final int HEADER = 40, WINDOW = 40, ARC = 64, MAX_ARCS = 256;
  private final Path dest, next;
  private final boolean bindings;
  private ByteBuffer buffer;

  ViewPublisher(Path out) {
    this(out, Boolean.getBoolean("captureTextures"));
  }

  ViewPublisher(Path out, boolean bindings) {
    dest = out;
    this.bindings = bindings;
    next = out.resolveSibling(out.getFileName() + ".part");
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
      for (var item : batch.frames()) for (var signal : item.events()) if (signal.payload() instanceof Arc) total++;
      bytes += WINDOW + ARC * Math.min(total, MAX_ARCS);
    }
    long maximum = HEADER + stride * CAPACITY + (batch == null ? 0 : WINDOW + ARC * MAX_ARCS);
    if (buffer == null || buffer.capacity() < bytes)
      buffer = ByteBuffer.allocate((int) Math.min(maximum, Math.max(4096, bytes * 2))).order(ByteOrder.LITTLE_ENDIAN);
    var b = buffer.clear();
    b.putInt(batch != null ? 0x33564c48 : bindings ? 0x32564c48 : 0x31564c48).putInt((int) bytes).putInt(view.tick())
        .putFloat(view.elapsed()).putLong(frame.fingerprint()).putInt(ships).putInt((int) mounts).putInt(shots)
        .putInt(beams);
    // Cumulative counts let a late reader detect losses at either side of the atomic file.
    if (batch != null)
      b.putInt(bindings ? 1 : 0).putInt(batch.frames().getFirst().view().tick()).putFloat(batch.previousElapsed())
          .putInt((int) Math.min(total, MAX_ARCS)).putLong(before).putLong(through).putLong(total);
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
      long omit = total - MAX_ARCS;
      for (var item : batch.frames()) for (var signal : item.events()) {
        if (!(signal.payload() instanceof Arc a) || omit-- > 0) continue;
        b.putInt(item.view().tick()).putFloat(item.view().elapsed()).putLong(signal.seed()).putFloat(a.x())
            .putFloat(a.y()).putFloat(a.toX()).putFloat(a.toY()).putInt(a.fringe()).putInt(a.core()).putFloat(a.width())
            .putFloat(a.segmentLength()).putFloat(a.reduction()).putFloat(a.zigzag()).putFloat(a.flicker())
            .putInt(signal.ordinal());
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
