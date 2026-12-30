package com.starsector.prepatcher.headless.core;

import com.fs.graphics.util.B;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.G;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.loading.specs.EngineSlot;
import com.fs.starfarer.util.ColorShifter;
import com.fs.starfarer.util.ValueShifter;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatView.EngineJet;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;

/** RC10 nozzle state on the owner thread. Never call G.o00000(slot): it can create a random phase. */
final class EngineJets {
  private static final VarHandle UNDER, EXTRA_ALPHA, FLARE, BOOST, WIDTH, GLOW, MIX;
  static {
    try {
      var s = MethodHandles.privateLookupIn(Ship.class, MethodHandles.lookup());
      UNDER = s.findVarHandle(Ship.class, "renderEnginesUnder", boolean.class);
      EXTRA_ALPHA = s.findVarHandle(Ship.class, "applyExtraAlphaToEngines", boolean.class);
      var g = MethodHandles.privateLookupIn(G.class, MethodHandles.lookup());
      FLARE = g.findVarHandle(G.class, "ØO0000", boolean.class);
      BOOST = g.findVarHandle(G.class, "null", Fader.class);
      WIDTH = g.findVarHandle(G.class, "Oo0000", ValueShifter.class);
      GLOW = g.findVarHandle(G.class, "Øo0000", ValueShifter.class);
      MIX = g.findVarHandle(G.class, "interface", float.class);
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  static List<EngineJet> read(CombatRegistry registry, CombatView view) {
    var out = new ArrayList<EngineJet>();
    for (var pose : view.ships()) {
      var live = registry.ship(pose.id());
      if (live.getClass() != Ship.class || pose.phased()) continue;
      Ship ship = (Ship) live;
      if (!ship.isRenderEngines() || ship.isDoNotRender() || ship.isHulk() || ship.isPiece()
          || ship.isLanding() || ship.isAnimatedLaunch() && ship.getSinceLaunch() < 4f) continue;
      var slots = ship.getEngineLocations();
      if (slots.isEmpty() || ship.getEngineController().isDisabled()) continue;
      float alpha = ship.getExtraAlphaMult2();
      if ((boolean) EXTRA_ALPHA.get(ship)) alpha *= ship.getExtraAlphaMult();
      if (!(alpha > 0)) continue;
      G g = ship.getEngineController().getEngineGlow();
      var states = g.ØO0000();
      var tint = (ColorShifter) g.Õ00000();
      float lengthMult = 1 + .25f * ((Fader) BOOST.get(g)).getBrightness() + g.ôO0000().getCurr();
      float widthMult = 1 + ((ValueShifter) WIDTH.get(g)).getCurr();
      float glowMult = 1 + ((ValueShifter) GLOW.get(g)).getCurr() * .5f;
      boolean flare = (boolean) FLARE.get(g);
      int flags = (boolean) UNDER.get(ship) ? 1 : 0;
      var first = slots.getFirst();
      if (first.getClass() != EngineSlot.class) continue;
      boolean omega = !ship.isFighter() && first.isOmegaMode();
      boolean fan = ship.isFighter() || first.isWithSpread();
      for (int i = 0; i < slots.size(); i++) {
        var slot = slots.get(i);
        if (slot.getClass() != EngineSlot.class) continue;
        var state = states.get(slot);
        if (state == null) continue;
        float power = state.Õ00000, drive = power;
        if (slot.isSystemActivated()) {
          if (!g.ö00000()) continue;
          power *= g.ôO0000().getShiftProgress(ship.getSystem());
          drive = Math.max(0, (power - .25f) / .75f);
        }
        if (!(power > 0 && power <= 1)) continue;

        // Envelope of G.Object(float), leaving the layered, animated flame to the client.
        float extension = Math.max(0, drive - .8f) / (1 - .8f);
        float fullness = Math.max(.09f, drive - .8f) / (1 - .8f);
        if (flare) {
          float start = Math.min(drive, .8f) / .8f;
          fullness = Math.max(.45000005f, start * start);
          extension *= extension;
        }
        float spread = state.Ö00000;
        if (slot.getMaxSpread() > 0) fullness *= 1 + (omega ? 2 : 1) * spread / slot.getMaxSpread();
        float fraction = .2f + .8f * extension;
        float length = slot.getLength() * lengthMult * fraction;
        float width = slot.getWidth() * widthMult * (.1f + .9f * fullness);
        if (!fan) {
          float compact = Math.clamp(spread / 90, 0, 1);
          length *= 1 - .5f * compact;
          width *= 1 + .25f * compact;
        }
        float arc = fan && !omega ? (1 - fraction) * spread : 0;
        float glow = Math.max(0, slot.getGlowSizeMult() * glowMult);
        var color = slot.getColor();
        if (tint.isShifted()) color = B.o00000(color, tint.getCurrForBase(color), (float) MIX.get(g));
        int a = Math.min(255, Math.round(color.getAlpha() * alpha * Math.min(1, power / .4f)));
        var pos = slot.computePosition(ship.getLocation(), pose.facing());
        float angle = slot.computeMidArcAngle(pose.facing());
        if (a <= 0 || !(width > 0 && length > 0 && arc >= 0)
            || !Float.isFinite(pos.x + pos.y + angle + width + length + arc + glow)) continue;
        out.add(new EngineJet(pose.id(), i, flags, a << 24 | color.getRGB() & 0xffffff,
            pos.x, pos.y, angle, width, length, power, arc, glow));
      }
    }
    return List.copyOf(out);
  }
}
