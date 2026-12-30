import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatView.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

public final class ViewCheck {
  private static void require(boolean valid) {
    if (!valid) throw new AssertionError();
  }

  private static CombatFrame frame(int tick, Surface first, List<Shot> shots) {
    var mount = new Mount("slot", "test", 15, 16, 17, 0, 0, 1, false);
    var asset = new Asset("test.png", 50, 20, 10, 5);
    var ship = new Ship(8, 1, "test", asset, first, -1, 2, 0, 0, 30, 500, .51f, true, true, 35, 38, 40, List.of(mount));
    var empty = new Ship(10, 0, "test", asset, Surface.EMPTY, 8, 5, 0, 0, 30, 40, 0, false, false, 0, 0, 0, List.of());
    return new CombatFrame(new CombatView(tick, tick * .25f, List.of(ship, empty), shots,
        List.of(new Beam(7777777777L, 4, 5, 6, 7, 8, 9))), ~tick, List.of());
  }

  private static ByteBuffer read(byte[] data) {
    return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
  }

  public static void main(String[] args) throws Exception {
    Path path = Path.of(args[0], "view.hlv");
    var sink = new ViewPublisher(path);
    var shot = new Shot(3333333333L, true, 1, "test", 8, 7, 0, 0, 45);
    var a = frame(3, null, List.of(shot));
    var b = frame(6, new Surface(777, 60, 25, 30, 20, 0, 0, 1, 1), List.of());
    sink.publish(a);
    try (var saved = Files.newInputStream(path)) {
      sink.publish(b);
      var original = read(saved.readAllBytes());
      require(original.limit() == 240 && original.getInt() == 0x31564c48 && original.getInt() == 240);
      require(original.getInt() == 3 && original.getFloat() == .75f && original.getLong() == ~3L);
      require(original.getInt() == 2 && original.getInt() == 1 && original.getInt() == 1 && original.getInt() == 1);
      require(original.getInt() == 8 && original.getInt() == 1 && original.getFloat() == -1);
      require(original.getFloat(60) == 50 && original.getFloat(72) == 5 && original.getInt(76) == 3);
      require(original.getFloat(120) == 0 && original.getFloat(124) == 0 && original.getFloat(128) == 0);
      original.position(160);
      require(original.getInt() == 8 && original.getFloat() == 15 && original.getFloat() == 16
          && original.getFloat() == 17);
      require(original.getLong() == shot.id() && original.getInt() == 1 && original.getInt() == 1);
      require(
          original.getFloat() == 8 && original.getFloat() == 7 && original.getFloat() == 45 && original.getInt() == 0);
      require(original.getLong() == 7777777777L);
      for (float v = 4; v <= 9; v++) require(original.getFloat() == v);
      require(!original.hasRemaining());
      var latest = read(Files.readAllBytes(path));
      require(latest.getInt(4) == 208 && latest.getInt(8) == 6 && latest.getInt(32) == 0);
      require(latest.getFloat(60) == 60 && latest.getFloat(72) == 20);
    }
    try {
      sink.publish(frame(7, null, Collections.nCopies(65536, shot)));
      throw new AssertionError("Oversized frame published");
    } catch (IOException expected) {
      require(expected.getMessage().contains("Oversized"));
      require(read(Files.readAllBytes(path)).getInt(8) == 6);
    }
    var bound = new ViewPublisher(path, true);
    bound.publish(b);
    var textured = read(Files.readAllBytes(path));
    require(textured.limit() == 248 && textured.getInt() == 0x32564c48 && textured.getInt() == 248);
    require(textured.getInt(100) == 777 && textured.getFloat(104) == 0 && textured.getFloat(116) == 1);
    require(textured.getInt(180) == 0 && textured.getInt(200) == 8);
    try {
      bound.publish(a);
      throw new AssertionError("Missing surface was published");
    } catch (IOException expected) {
      require(expected.getMessage().contains("Missing surface"));
      require(read(Files.readAllBytes(path)).getInt(8) == 6);
    }
    Path aborted = Files.createDirectory(path.resolveSibling("abort")).resolve("frames.tsv");
    try (var reader = new FrameSampler(aborted, 10)) {
      reader.publish(frame(0, null, List.of(shot)));
      try {
        reader.complete(1);
        throw new AssertionError("Wrong final tick accepted");
      } catch (IllegalStateException expected) {
        require(expected.getMessage().contains("final tick"));
      }
    }
    require(!Files.exists(aborted) && Files.exists(aborted.resolveSibling("view.hlv")));
    Path failed = Files.createDirectory(path.resolveSibling("broken")).resolve("frames.tsv");
    Files.createDirectory(failed.resolveSibling("view.hlv"));
    try (var reader = new FrameSampler(failed, 10)) {
      reader.publish(frame(0, null, List.of(shot)));
      reader.complete(0);
    } catch (IOException expected) {
      require(expected.getMessage().contains("Frame consumer failed"));
    }
    require(!Files.exists(failed));
    try (var reader = new FrameSampler(path.resolveSibling("frames.tsv"), 10)) {
      for (int tick = 0; tick <= 2048; tick++) reader.publish(frame(tick, null, List.of(shot)));
      reader.complete(2048);
      try {
        reader.publish(frame(2049, null, List.of(shot)));
        throw new AssertionError("Publication after final tick accepted");
      } catch (IllegalStateException expected) {
        require(expected.getMessage().contains("after final tick"));
      }
      require(!Files.exists(path.resolveSibling("frames.tsv")));
    }
    require(Files.exists(path.resolveSibling("frames.tsv")) && !Files.exists(path.resolveSibling("frames.tsv.part")));
    require(read(Files.readAllBytes(path)).getInt(8) == 2048);
    System.out.println("Live snapshots passed atomic replacement, dimensions, mounts, projectiles, beams and delivery");
  }
}
