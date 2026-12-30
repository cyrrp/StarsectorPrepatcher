package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Sprite;
import com.fs.graphics.Texture;
import com.fs.graphics.util.B;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.BaseEntity;
import com.fs.starfarer.combat.entities.G;
import com.fs.starfarer.combat.entities.Missile;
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
  private static final VarHandle FLASH, PHASE, NORMAL, SMOOTH, FLAME, LIGHT;
  private static final VarHandle FIZZLE, NO_GLOW;
  static {
    try {
      var s = MethodHandles.privateLookupIn(Ship.class, MethodHandles.lookup());
      UNDER = s.findVarHandle(Ship.class, "renderEnginesUnder", boolean.class);
      EXTRA_ALPHA = s.findVarHandle(Ship.class, "applyExtraAlphaToEngines", boolean.class);
      var m = MethodHandles.privateLookupIn(Missile.class, MethodHandles.lookup());
      FIZZLE = m.findVarHandle(Missile.class, "fizzleTime", float.class);
      NO_GLOW = m.findVarHandle(Missile.class, "noGlowTime", float.class);
      var g = MethodHandles.privateLookupIn(G.class, MethodHandles.lookup());
      FLARE = g.findVarHandle(G.class, "ØO0000", boolean.class);
      BOOST = g.findVarHandle(G.class, "null", Fader.class);
      WIDTH = g.findVarHandle(G.class, "Oo0000", ValueShifter.class);
      GLOW = g.findVarHandle(G.class, "Øo0000", ValueShifter.class);
      MIX = g.findVarHandle(G.class, "interface", float.class);
      FLASH = g.findVarHandle(G.class, "new", Fader.class);
      PHASE = g.findVarHandle(G.Oo.class, "void", float.class);
      NORMAL = g.findVarHandle(G.class, "ÓO0000", Texture.class);
      SMOOTH = g.findVarHandle(G.class, "ÔO0000", Texture.class);
      FLAME = g.findVarHandle(G.class, "class_super", Texture.class);
      LIGHT = g.findVarHandle(G.class, "oo0000", Sprite.class);
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  static List<EngineJet> read(CombatRegistry registry, CombatView view) {
    var out = new ArrayList<EngineJet>();
    for (var pose : view.ships()) {
      var live = registry.ship(pose.id());
      if (live.getClass() != Ship.class) continue;
      Ship ship = (Ship) live;
      if (pose.phased() && !ShotSprites.activeCloak(ship)) continue;
      if (!ship.isRenderEngines() || ship.isDoNotRender() || ship.isHulk() || ship.isPiece()
          || ship.isLanding() || ship.isAnimatedLaunch() && ship.getSinceLaunch() < 4f) continue;
      var slots = ship.getEngineLocations();
      if (slots.isEmpty() || ship.getEngineController().isDisabled()) continue;
      float alpha = ship.getExtraAlphaMult2();
      if ((boolean) EXTRA_ALPHA.get(ship)) alpha *= ship.getExtraAlphaMult();
      if (!(alpha > 0)) continue;
      append(out, pose.id(), ship, pose.facing(), ship.getEngineController().getEngineGlow(), slots, alpha);
    }
    return out;
  }

  static void missile(Missile m, int key, List<EngineJet> out) {
    if (m.getTimeSinceFizzling() > (float) FIZZLE.get(m) - (float) NO_GLOW.get(m)) return;
    var slots = m.getEngineLocations();
    if (slots == null || slots.isEmpty() || m.getEngineController().isDisabled()) return;
    append(out, key, m, m.getFacing(), m.getEngineController().getEngineGlow(), slots, 1);
  }

  private static void append(List<EngineJet> out, int key, BaseEntity owner, float facing, G g,
      List<EngineSlot> slots, float alpha) {
    boolean fighter = owner instanceof Ship ship && ship.isFighter();
    var states = g.ØO0000();
    var tint = (ColorShifter) g.Õ00000();
    float boost = ((Fader) BOOST.get(g)).getBrightness();
    float flash = .75f * (float)Math.sqrt(((Fader) FLASH.get(g)).getBrightness());
    float lengthMult = 1 + .25f * boost + g.ôO0000().getCurr();
    float widthMult = 1 + ((ValueShifter) WIDTH.get(g)).getCurr();
    float glowShift = ((ValueShifter) GLOW.get(g)).getCurr();
    boolean flare = (boolean) FLARE.get(g);
    int flags = owner instanceof Ship && (boolean) UNDER.get(owner) ? 1 : 0;
    var first = slots.getFirst();
    if (first.getClass() != EngineSlot.class) return;
    boolean omega = !fighter && first.isOmegaMode();
    boolean fan = fighter || first.isWithSpread();
    flags |= fighter ? 2 : omega ? 4 : 0;
    float spin = owner.getAngularVelocity();
    float bend = omega ? -Math.signum(spin) * 10 * (float)Math.pow(Math.min(1, Math.abs(spin)/120),2) : -.15f*spin;
    int flame = ((Texture) FLAME.get(g)).getTextureID();
    int light = ((Sprite) LIGHT.get(g)).getTexture().getTextureID();
    for (int i = 0; i < slots.size(); i++) {
      var slot = slots.get(i);
      if (slot.getClass() != EngineSlot.class) continue;
      var state = states.get(slot);
      if (state == null) continue;
      float power = state.Õ00000, drive = power;
      if (slot.isSystemActivated() && owner instanceof Ship ship) {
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
      float base = slot.getWidth() * (.1f + .9f * fullness);
      float width = base * widthMult;
      if (!fan) {
        float compact = Math.clamp(spread / 90, 0, 1);
        length *= 1 - .5f * compact;
        width *= 1 + .25f * compact;
      }
      float arc = !fighter && fan && !omega ? (1 - fraction) * spread : 0;
      float peak = Math.min(base/2,length/4);
      float phase = (float) PHASE.get(state);
      var type = slot.getGlowType() == G.o.Ó00000 ? NORMAL : SMOOTH;
      int strip = ((Texture) type.get(g)).getTextureID();
      // Both G.Object and G.Ø00000 reset power to 1 before the final two hit_glow layers.
      float fanLight = fan && slot.getMaxSpread() > 0 ? .5f*spread/slot.getMaxSpread() : 0;
      float intensity = Math.min(Math.min(1,power/.4f),
          .75f*alpha*Math.max(.6f, Math.max(fanLight, Math.max(.25f*boost, flash))));
      float radius = 2 * (width - base*(widthMult - 1)) * (1 + .5f*boost + glowShift);
      if (owner instanceof Missile) radius *= 2;
      else if (fighter) radius *= .66f;
      if (intensity < .5f) radius *= .15f + 1.7f * intensity;
      float extra = Math.min(radius,15)*boost*(1+flash);
      float halo = slot.getGlowSizeMult()*(2*radius+extra), core = slot.getGlowSizeMult()*radius*.75f;
      var color = slot.getColor();
      if (tint.isShifted()) color = B.o00000(color, tint.getCurrForBase(color), (float) MIX.get(g));
      var alt = slot.getGlowAlternateColor();
      if (alt == null) alt = color;
      else if (tint.isShifted()) alt = B.o00000(alt, tint.getCurrForBase(alt), (float) MIX.get(g));
      int a = Math.min(255, Math.round(color.getAlpha() * alpha * Math.min(1, power / .4f)));
      var pos = slot.computePosition(owner.getLocation(), facing);
      float angle = slot.computeMidArcAngle(facing);
      if (a <= 0 || !(width > 0 && length > 0 && peak > 0 && arc >= 0)
          || !Float.isFinite(pos.x + pos.y + angle + width + length + arc + phase + bend + state.Ò00000
              + halo + core + intensity)) continue;
      out.add(new EngineJet(key, i, flags, a << 24 | color.getRGB() & 0xffffff,
          pos.x, pos.y, angle, width, length, power, arc, peak, phase, bend, state.Ò00000,
          Math.max(0,halo), Math.max(0,core), intensity, alt.getRGB(), strip, flame, light));
    }
  }
}
