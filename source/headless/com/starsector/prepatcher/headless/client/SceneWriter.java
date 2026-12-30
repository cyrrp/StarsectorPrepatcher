package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatView.Surface;
import com.starsector.prepatcher.headless.CombatSeeds;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** A pure consumer of published frames. An END line commits the tick after its state. */
public final class SceneWriter implements FrameArchive.Sink {
  private final BufferedWriter out;
  private final BitSet declared = new BitSet();
  private final Map<Integer, Surface> surfaces = new HashMap<>();
  private int tick;

  public SceneWriter(Path output) throws IOException {
    out = Files.newBufferedWriter(output, StandardOpenOption.CREATE_NEW);
  }

  private static String text(String value) {
    if (value == null) return "";
    return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
  }

  private void ship(CombatView.Ship ship) throws IOException {
    int source = ship.id();
    if (!declared.get(source)) {
      var a = ship.asset();
      out.write("ASSET\t" + source + "\t" + text(a.path()) + "\t" + a.width() + "\t" + a.height() + "\t" + a.cx() + "\t"
          + a.cy() + "\n");
      declared.set(source);
    }
    var s = ship.surface();
    if (s != null && !s.equals(surfaces.put(source, s)))
      out.write("SURFACE\t" + source + "\t" + s.id() + "\t" + s.width() + "\t" + s.height() + "\t" + s.cx() + "\t"
          + s.cy() + "\t" + s.u() + "\t" + s.v() + "\t" + s.du() + "\t" + s.dv() + "\n");
    out.write("SHIP\t" + source + "\t" + ship.owner() + "\t" + text(ship.hull()) + "\t" + ship.x() + "\t" + ship.y()
        + "\t" + ship.vx() + "\t" + ship.vy() + "\t" + ship.facing() + "\t" + ship.hp() + "\t" + ship.flux() + "\t"
        + (ship.phased() ? 1 : 0) + "\t" + (ship.shieldOn() ? 1 : 0) + "\t" + ship.shieldFacing() + "\t"
        + ship.shieldArc() + "\t" + ship.shieldRadius() + "\n");
    for (var m : ship.mounts()) {
      out.write("MOUNT\t" + source + "\t" + text(m.slot()) + "\t" + text(m.weapon()) + "\t" + m.x() + "\t" + m.y()
          + "\t" + m.angle() + "\t" + m.charge() + "\t" + m.cooldown() + "\t" + m.ammo() + "\t" + (m.disabled() ? 1 : 0)
          + "\n");
    }
  }

  @Override
  public void commit(CombatFrame frame) throws IOException {
    var view = frame.view();
    if (view.tick() != tick) throw new IllegalStateException("Out-of-order scene");
    if (tick == 0) out.write("SCENE\t1\t" + CombatSeeds.VERSION + "\t60\n");
    long rng = frame.fingerprint();
    out.write("TICK\t" + tick + "\t" + view.elapsed() + "\t" + Long.toHexString(rng) + "\n");
    for (var event : frame.events()) {
      out.write("EVENT\t" + tick + "\t" + event.source() + "\t" + event.ordinal() + "\t" + event.seed() + "\t"
          + ScenePayload.format(event.payload()) + "\n");
    }
    for (var ship : view.ships()) ship(ship);
    for (var shot : view.shots()) {
      String kind = shot.missile() ? "MISSILE" : "SHOT";
      out.write(kind + "\t" + shot.id() + "\t" + shot.owner() + "\t" + text(shot.spec()) + "\t" + shot.x() + "\t"
          + shot.y() + "\t" + shot.vx() + "\t" + shot.vy() + "\t" + shot.facing() + "\n");
    }
    for (var beam : view.beams()) {
      out.write("BEAM\t" + beam.id() + "\t" + beam.x() + "\t" + beam.y() + "\t" + beam.toX() + "\t" + beam.toY() + "\t"
          + beam.width() + "\t" + beam.brightness() + "\n");
    }
    out.write("END\t" + tick + "\t" + frame.events().size() + "\n");
    tick++;
  }

  @Override
  public void close() throws IOException {
    out.close();
    System.out.println("[Scene] snapshots=" + tick);
  }
}
