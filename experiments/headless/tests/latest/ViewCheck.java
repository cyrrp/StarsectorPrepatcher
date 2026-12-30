package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatEvent.Arc;
import com.starsector.prepatcher.headless.CombatEvent.Debris;
import com.starsector.prepatcher.headless.CombatEvent.Exhaust;
import com.starsector.prepatcher.headless.CombatEvent.Magic;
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

  private static void effects(Path path) throws Exception {
    var arc = new Arc(2, 4, 30, 4, 0xffff0000, -1, 2, 1, 0, 1, 1);
    var first = new CombatFrame.Signal(0, 101, arc);
    var second = new CombatFrame.Signal(1, 102, arc);
    var feed = new LatestFrames(2);
    for (int tick = 0; tick <= 2; tick++) {
      var view = new CombatView(tick, tick * .01f, List.of(), List.of(), List.of());
      feed.publish(new CombatFrame(view, tick, tick == 1 ? List.of(first, second) : List.of(first)));
    }
    var batch = feed.poll();
    require(batch.lostTicks() == 1 && batch.lostSignals() == 1);
    var live = new ViewPublisher(path, false);
    live.publish(batch, 1, 4);
    var b = read(Files.readAllBytes(path));
    require(b.getInt(0) == 0x34564c48 && b.getInt(4) == 80 + 3 * 72 && b.getInt(8) == 2);
    require(b.getInt(40) == 0 && b.getInt(44) == 1 && b.getFloat(48) == 0 && b.getInt(52) == 3);
    require(b.getLong(56) == 1 && b.getLong(64) == 4 && b.getLong(72) == 3);
    require(b.getInt(80) == 1 && b.getLong(88) == 101 && b.getInt(144) == 0 && b.getInt(148) == 9);
    require(b.getInt(152) == 1 && b.getLong(160) == 102 && b.getInt(216) == 1 && b.getInt(224) == 2);
    for (int tick = 3; tick <= 9; tick++) {
      var view = new CombatView(tick, tick * .01f, List.of(), List.of(), List.of());
      feed.publish(new CombatFrame(view, tick, List.of()));
      live.publish(feed.poll(), 4, 4);
      b = read(Files.readAllBytes(path));
      require(b.getInt(44) == (tick < 9 ? 1 : 9) && b.getLong(56) == (tick < 9 ? 1 : 4));
      require(b.getInt(52) == (tick < 9 ? 3 : 0));
    }
    for (int tick = 10; tick <= 13; tick++) {
      var view = new CombatView(tick, tick * .01f, List.of(), List.of(), List.of());
      feed.publish(new CombatFrame(view, tick, tick == 10 ? List.of(first) : List.of()));
      if (tick == 10) live.publish(feed.poll(), 4, 5);
    }
    live.publish(feed.poll(), 5, 5);
    b = read(Files.readAllBytes(path));
    require(b.getInt(44) == 12 && b.getInt(52) == 0);
    var many = new java.util.ArrayList<CombatFrame.Signal>();
    for (int i = 0; i < 300; i++) many.add(new CombatFrame.Signal(i, i, arc));
    for (int tick = 14; tick <= 17; tick++) {
      var view = new CombatView(tick, tick * .01f + (tick >= 16 ? .20f : 0), List.of(), List.of(), List.of());
      var events = tick == 17 ? many : List.of(first);
      feed.publish(new CombatFrame(view, tick, events));
      long before = 5 + tick - 14;
      live.publish(feed.poll(), before, before + events.size());
      b = read(Files.readAllBytes(path));
      require(b.getInt(44) == (tick == 15 ? 14 : tick) && b.getLong(72) == events.size() + (tick == 15 ? 1 : 0));
    }
    var hit = new CombatFrame.Signal(0, -9, new Debris.Hit(1, 2, 3, 4, 5, 6, 7));
    var burst = new CombatFrame.Signal(0, 7, new Debris.Burst(1, 2, 3, 4, "MEDIUM", 5, 6, 7, 8, 9, 10, null));
    var mixed = List.of(first, hit, burst, second);
    for (int tick = 18; tick <= 19; tick++) {
      var view = new CombatView(tick, tick - 17, List.of(), List.of(), List.of());
      feed.publish(new CombatFrame(view, tick, tick == 18 ? mixed : List.of()));
      live.publish(feed.poll(), tick == 18 ? 308 : 312, 312);
      b = read(Files.readAllBytes(path));
      require(b.getInt(44) == 18 && b.getInt(52) == 4 && b.getInt(148) == 9);
      require(b.getLong(160) == -9 && b.getFloat(192) == 7 && b.getInt(220) == 4);
      require(b.getInt(256) == 1 && b.getInt(260) == 5 && b.getInt(284) == -1 && b.getInt(292) == 5);
      require(b.getInt(360) == 1 && b.getInt(364) == 9);
    }
    try (var sampler = FrameSampler.live(path.getParent(), 10, false, true, null)) {
      sampler.publish(new CombatFrame(new CombatView(0, 0, List.of(), List.of(), List.of()), 1, many));
      sampler.complete(0);
    }
    var full = read(Files.readAllBytes(path));
    require(full.getInt(52) == 256 && full.getLong(72) == 300 && full.getInt(144) == 44);
    require(full.remaining() == 80 + 72 * 256 && full.getInt(full.limit() - 8) == 299);
  }

  private static void trails(Path path) throws Exception {
    var feed = new LatestFrames(1);
    var live = new ViewPublisher(path, true, java.util.Set.of(), true);
    int[] count = {1, 0, 1, 306, 307, 1, 1, 1};
    int[] link = {0, -1, 1, 3, -1, 5, -1, 0};
    long through = 0;
    for (int tick = 0; tick < count.length; tick++) {
      var points = new java.util.ArrayList<CombatFrame.Signal>();
      for (int i = 1; i <= count[tick]; i++) {
        var source = new Exhaust.Start(i, -1, 8, 1, 0, 50, 0, "CONSTANT", "GLOW");
        points.add(new CombatFrame.Signal(i - 1, i, new Exhaust.Point(i, i, 0, 0, 0, 1, source, 0)));
      }
      var view = new CombatView(tick, tick / 32f, List.of(), List.of(), List.of());
      feed.publish(new CombatFrame(view, tick, points));
      through += points.size();
      if (tick == 6) continue; // Lose this tick before the sampler reads it.
      live.publish(feed.poll(), through - points.size(), through);
      var b = read(Files.readAllBytes(path));
      require(b.getLong(64) == through);
      if (link[tick] == -1) require(b.getInt(52) == 0 && b.limit() == 80);
      else require(b.getInt(52) == 1 && b.getLong(88) == tick && b.getInt(96) == link[tick]
          && b.getShort(100) == 14 && b.getShort(102) == 60 * count[tick]);
    }
  }

  private static void singles(Path path) throws Exception {
    var sprite = new Magic.Sprite("SINGLE", 0, "BELOW_INDICATORS_LAYER", "",
        new Magic.Image("flare", 160, 3, -1, -1, 15, 0x7fffeedd, 1, 770, 1, 0, 0, 1, 1, 42),
        5, 6, 0, 0, 0, 0, 0, 0, 0, 0, false, false, 0, 0, 0, 0,
        new Magic.Noise(0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0));
    var beam = new Magic.Beam(.01f, 0, 1, 2, 3, 4, 5, -1, -1);
    var events = List.of(new CombatFrame.Signal(0, 71, sprite), new CombatFrame.Signal(1, 72, beam),
        new CombatFrame.Signal(2, 73, sprite));
    var feed = new LatestFrames(8);
    var live = new ViewPublisher(path, true, java.util.Set.of("flare"));
    float elapsed = 0;
    for (int tick = 0; tick <= 4; tick++, elapsed += 1f / 60) {
      var view = new CombatView(tick, elapsed, List.of(), List.of(), List.of());
      feed.publish(new CombatFrame(view, tick, tick == 3 ? events : List.of()));
      if (tick < 3) continue;
      var batch = feed.poll();
      if (tick == 3) {
        new ViewPublisher(path, true, java.util.Set.of("other")).publish(batch, 0, 3);
        require(read(Files.readAllBytes(path)).getInt(52) == 1);
      }
      live.publish(batch, tick == 3 ? 0 : 3, 3);
      var b = read(Files.readAllBytes(path));
      require(b.getInt(0) == 0x35564c48 && b.getLong(64) == 3);
      if (tick == 4) {
        require(b.getInt(52) == 0 && b.limit() == 80);
        continue;
      }
      require(b.getInt(52) == 3 && b.limit() == 80 + 52 + 60 + 52);
      b.position(80);
      require(b.getInt() == 3 && b.getFloat() == elapsed && b.getLong() == 71 && b.getInt() == 0
          && b.getShort() == 12 && b.getShort() == 28);
      require(b.getFloat() == 5 && b.getFloat() == 6 && b.getFloat() == 160 && b.getFloat() == 3
          && b.getFloat() == 15 && b.getInt() == 0x7fffeedd && b.getInt() == 42);
      require(b.getInt(148) == 0 && b.getShort(152) == 11 && b.getLong(200) == 73 && b.getInt(208) == 1);
    }
  }

  public static void main(String[] args) throws Exception {
    Path path = Path.of(args[0], "view.hlv");
    var sink = new ViewPublisher(path, false);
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
    Path samples = Files.createDirectory(path.resolveSibling("samples"));
    try (var reader = new FrameSampler(samples, 10)) {
      reader.publish(frame(0, null, List.of(shot)));
      reader.complete(0);
    }
    require(Files.readAllLines(samples.resolve("frames.tsv")).size() == 2 && !Files.exists(samples.resolve("view.hlv")));
    Path boundDir = Files.createDirectory(path.resolveSibling("bound"));
    Thread owner = Thread.currentThread();
    try (var reader = FrameSampler.live(boundDir, 10, true, false, () -> {
      require(Thread.currentThread() != owner && !Files.exists(boundDir.resolve("view.hlv")));
      Files.createFile(boundDir.resolve("ready"));
    })) {
      reader.publish(frame(0, Surface.EMPTY, List.of(shot)));
      reader.complete(0);
    }
    require(Files.exists(boundDir.resolve("ready"))
        && read(Files.readAllBytes(boundDir.resolve("view.hlv"))).getInt() == 0x32564c48);
    Path aborted = Files.createDirectory(path.resolveSibling("abort")).resolve("frames.tsv");
    try (var reader = FrameSampler.live(aborted.getParent(), 10, false, false, null)) {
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
    try (var reader = FrameSampler.live(failed.getParent(), 10, false, false, null)) {
      reader.publish(frame(0, null, List.of(shot)));
      reader.complete(0);
    } catch (IOException expected) {
      require(expected.getMessage().contains("Frame consumer failed"));
    }
    require(!Files.exists(failed));
    try (var reader = FrameSampler.live(path.getParent(), 10, false, false, null)) {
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
    effects(Files.createDirectory(path.resolveSibling("effects")).resolve("view.hlv"));
    trails(path);
    singles(path);
    System.out.println("Live snapshots passed atomic replacement, dimensions, mounts, projectiles, beams and delivery");
  }
}
