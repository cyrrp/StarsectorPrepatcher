package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Texture;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.G;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatView.Shield;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;

/** RC10 G.render(float) inputs. Only the pilot samples them, between steps on the combat thread. */
final class ShipShields {
  private static final VarHandle INNER, LINE, ADD, SPIN, WAVE, AMPLITUDE, FADE, STRENGTH, WIDTH, RIPPLE,
      CHARGE, MAX, HULK;

  static {
    try {
      var g = MethodHandles.privateLookupIn(G.class, MethodHandles.lookup());
      INNER = g.findVarHandle(G.class, "öõõo00", Texture.class);
      LINE = g.findVarHandle(G.class, "Oøõo00", Texture.class);
      ADD = g.findVarHandle(G.class, "õõõo00", boolean.class);
      SPIN = g.findVarHandle(G.class, "oøõo00", float.class);
      WAVE = g.findVarHandle(G.class, "Øõõo00", float.class);
      AMPLITUDE = g.findVarHandle(G.class, "õôõo00", float.class);
      FADE = g.findVarHandle(G.class, "Öõõo00", Fader.class);
      STRENGTH = g.findVarHandle(G.class, "float_do$interface", float.class);
      WIDTH = g.findVarHandle(G.class, "while_for$interface", float.class);
      RIPPLE = g.findVarHandle(G.class, "oöõo00", float.class);
      CHARGE = g.findVarHandle(G.class, "Oõõo00", float[].class);
      MAX = g.findVarHandle(G.class, "õöõo00", float.class);
      HULK = MethodHandles.privateLookupIn(Ship.class, MethodHandles.lookup())
          .findVarHandle(Ship.class, "hulkFader", Fader.class);
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  static List<Shield> read(CombatRegistry registry, CombatView view) {
    var out = new ArrayList<Shield>();
    for (var pose : view.ships()) {
      var live = registry.ship(pose.id());
      if (live.getClass() != Ship.class) continue;
      Ship ship = (Ship) live;
      if (ship.isDoNotRender() || ship.isDoNotRenderShield()) continue;
      G g = ship.getShield();
      if (g == null || g.getClass() != G.class || g.isSkipRendering()) continue;
      // The charge tracker drives opacity separately. The arc can remain open after toggleOff.
      float arc = (g.getArc() + 10) * g.getUnfoldFraction();
      if (!(arc > 0)) continue;
      var hulk = (Fader) HULK.get(ship);
      float alpha = ship.isHulk() && hulk != null ? hulk.getBrightness() : 1;
      alpha *= ship.getExtraAlphaMult();
      alpha *= ship.getExtraAlphaMult2();
      alpha *= g.getChargeTracker().ÓO0000();
      var fade = (Fader) FADE.get(g);
      float brightness = fade == null ? 0 : fade.getBrightness();
      float strength = (float) STRENGTH.get(g);
      float width = ship.isFrigate() ? 4 : ship.isFighter() ? 3 : 5;
      float amplitude = (float) AMPLITUDE.get(g);
      width += width * strength * (float) WIDTH.get(g) * brightness;
      amplitude += amplitude * strength * (float) RIPPLE.get(g) * brightness;

      var center = g.getLocation();
      var levels = (float[]) CHARGE.get(g);
      if (levels.length < 2) continue; // Neither primitive can cover a pixel.
      float max = (float) MAX.get(g);
      var opacity = new float[levels.length];
      for (int i = 0; i < levels.length; i++) opacity[i] = 1 - .45f * levels[i] / max;
      out.add(new Shield(pose.id(), ((Texture) INNER.get(g)).getTextureID(), ((Texture) LINE.get(g)).getTextureID(),
          g.getInnerColor().getRGB(), g.getRingColor().getRGB(), (boolean) ADD.get(g), center.x, center.y,
          g.getFacing(), arc, g.getRadius(), alpha, (float) SPIN.get(g), (float) WAVE.get(g), width, amplitude, opacity));
    }
    return List.copyOf(out);
  }
}
