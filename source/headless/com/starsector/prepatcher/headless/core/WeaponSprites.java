package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Sprite;
import com.fs.graphics.Texture;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.trackers.G;
import com.fs.starfarer.combat.entities.ship.trackers.MultiBarrelRecoilTracker;
import com.fs.starfarer.loading.specs.voidsuper;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatView.Surface;
import com.starsector.prepatcher.headless.CombatView.WeaponSprite;
import java.awt.Color;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** RC10 owner-thread readout. WeaponAPI.getSprite() can rebind a wrapper retained by a mod. */
final class WeaponSprites {
  private static final String MODULE = "com.fs.starfarer.combat.entities.ship.oOOO.";
  private static final String BEAM = MODULE + "void", PROJECTILE = MODULE + "O0o" + "O".repeat(253);
  private static final VarHandle CENTER, CUTS, FIXED, PIVOT;
  private static final MethodHandle RECOIL;
  static {
    try {
      var type = MultiBarrelRecoilTracker.class;
      var lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
      CUTS = lookup.findVarHandle(type, "ö00000", float[].class);
      FIXED = lookup.findVarHandle(type, "ÒO0000", boolean.class);
      PIVOT = lookup.findVarHandle(type, "Ø00000", float.class);
      RECOIL = lookup.findVirtual(type, "Ò00000", MethodType.methodType(float.class, int.class));
      CENTER = MethodHandles.privateLookupIn(Sprite.class, MethodHandles.lookup())
          .findVarHandle(Sprite.class, "useAllCenterValues", boolean.class);
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private record Fields(VarHandle base, VarHandle frames, VarHandle hidden, VarHandle additive, VarHandle barrels) {}
  private static final ClassValue<Fields> FIELDS = new ClassValue<>() {
    @Override protected Fields computeValue(Class<?> type) {
      try {
        boolean beam = type.getName().equals(BEAM);
        var l = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
        return new Fields(l.findVarHandle(type, beam ? "new_if$interface" : "Ôøôo00", Sprite.class),
            l.findVarHandle(type, beam ? "ÓÕõo00" : "Oõôo00", Sprite[].class),
            l.findVarHandle(type, beam ? "ÖÔõo00" : "float_Object$interface", boolean.class),
            l.findVarHandle(type, beam ? "öÕõo00" : "null_String$interface", boolean.class),
            beam ? null : l.findVarHandle(type, "interface_new$interface", MultiBarrelRecoilTracker.class));
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException(type.getName(), e);
      }
    }
  };

  static List<WeaponSprite> read(CombatRegistry registry, CombatView view) {
    var out = new ArrayList<WeaponSprite>();
    for (var pose : view.ships()) {
      var live = registry.ship(pose.id());
      if (live.getClass() != Ship.class || pose.phased()) continue;
      Ship ship = (Ship) live;
      if (ship.isDoNotRender() || ship.isDoNotRenderWeapons() || ship.isStation() || ship.isStationModule()
          || ship.isPiece() || ship.isHulk() || ship.isLanding()
          || ship.isAnimatedLaunch() && ship.getSinceLaunch() < 4f) continue;
      float alpha = ship.getAlphaMult() * ship.getExtraAlphaMult() * ship.getExtraAlphaMult2();
      if (!(alpha > 0)) continue;
      int index = 0;
      // Same filtered traversal as RC10 Ship.getAllWeapons(), without allocating another weapon list.
      for (Object module : ship.getModules()) if (module instanceof WeaponAPI weapon)
        mount(out, pose, index++, weapon, alpha);
      if (index != pose.mounts().size()) throw new IllegalStateException("Mount list changed during capture");
    }
    return List.copyOf(out);
  }

  private static void mount(List<WeaponSprite> out, CombatView.Ship ship, int index, WeaponAPI weapon, float alpha) {
    var type = weapon.getClass();
    if (type.getClassLoader() != Ship.class.getClassLoader()
        || !(type.getName().equals(BEAM) || type.getName().equals(PROJECTILE))) return;
    var fields = FIELDS.get(type);
    if ((boolean) fields.hidden.get(weapon)) return;
    var slot = weapon.getSlot();
    if (slot == null || slot.getClass() != voidsuper.class || !(slot.isTurret() || slot.isHardpoint())) return;
    var m = ship.mounts().get(index);
    if (!Objects.equals(m.slot(), slot.getId())) throw new IllegalStateException("Mount order changed during capture");
    var animation = weapon.getAnimation();
    Sprite base;
    if (animation == null) base = (Sprite) fields.base.get(weapon);
    else {
      if (animation.getClass() != G.class) return;
      var frames = (Sprite[]) fields.frames.get(weapon);
      int frame = animation.getFrame();
      if (frames == null || frame < 0 || frame >= frames.length) return;
      base = frames[frame];
      alpha *= animation.getAlphaMult();
    }
    if (!(alpha > 0)) return;
    float x = m.x(), y = m.y();
    var offset = weapon.getRenderOffsetForDecorativeBeamWeaponsOnly();
    if (offset != null) {
      double a = Math.toRadians(ship.facing());
      float c = (float) Math.cos(a), s = (float) Math.sin(a);
      x += offset.x * c - offset.y * s;
      y += offset.x * s + offset.y * c;
    }
    int flags = slot.isDecorative() ? 4 : 0;
    var tracker = fields.barrels == null ? null : (MultiBarrelRecoilTracker) fields.barrels.get(weapon);
    boolean below = tracker != null && weapon.isRenderBarrelBelow();
    if (below) barrels(out, ship.id(), index, tracker, x, y, m.angle(), flags, alpha);
    if (base != null && base.getClass() == Sprite.class)
      part(out, ship.id(), index, base, x, y, m.angle(), flags | ((boolean) fields.additive.get(weapon) ? 1 : 0),
          alpha, base.getCenterY(), 0, 1);
    if (tracker != null && !below) barrels(out, ship.id(), index, tracker, x, y, m.angle(), flags, alpha);
  }

  private static void barrels(List<WeaponSprite> out, int ship, int index, MultiBarrelRecoilTracker tracker,
      float x, float y, float angle, int flags, float alpha) {
    if (tracker.getClass() != MultiBarrelRecoilTracker.class) return;
    Sprite barrel = tracker.o00000();
    if (barrel == null || barrel.getClass() != Sprite.class) return;
    var ends = (float[]) CUTS.get(tracker);
    float start = 0;
    for (int i = 0; i < ends.length; i++) {
      float cy = barrel.getCenterY();
      if (!(boolean) FIXED.get(tracker)) {
        try {
          cy = (float) PIVOT.get(tracker) + (float) RECOIL.invokeExact(tracker, i);
        } catch (Throwable e) {
          throw new IllegalStateException("RC10 recoil read", e);
        }
      }
      if (start >= 0 && start < ends[i] && ends[i] <= 1)
        part(out, ship, index, barrel, x, y, angle, flags | 2, alpha, cy, start, ends[i]);
      start = ends[i];
    }
  }

  private static void part(List<WeaponSprite> out, int ship, int index, Sprite sprite, float x, float y,
      float angle, int flags, float alpha, float cy, float from, float to) {
    var texture = sprite.getTexture();
    if (texture == null || texture.getClass() != Texture.class || texture.getTextureID() <= 0) return;
    var color = sprite.getColor();
    if (color == null || color.getClass() != Color.class) return;
    if ((flags & 1) == 0) {
      if (sprite.getBlendSrc() != 770 || sprite.getBlendDest() != 771 && sprite.getBlendDest() != 1) return;
      if (sprite.getBlendDest() == 1) flags |= 1;
    }
    int argb = (color.getRGB() & 0xffffff) | (int) (color.getAlpha() * alpha) << 24;
    if ((argb >>> 24) == 0) return;
    float w = sprite.getWidth(), h = sprite.getHeight(), cx = sprite.getCenterX();
    if (w == 0 || h == 0) return;
    if (!(boolean) CENTER.get(sprite) && (cx == -1 || cy == -1)) { cx = w / 2; cy = h / 2; }
    float u = sprite.getTexX(), v = sprite.getTexY(), du = sprite.getTexWidth(), dv = sprite.getTexHeight();
    if ((flags & 2) != 0) {
      // Sprite.renderRegion uses normalized cuts on the whole sprite, with a 0.001 UV inset per edge.
      cx -= w * from;
      w *= to - from;
      u = from * du + .001f;
      v = .001f;
      du = to * du - .001f - u;
      dv -= .002f;
    }
    out.add(new WeaponSprite(ship, index, flags, argb, x + sprite.getOffsetX(), y + sprite.getOffsetY(), angle,
        new Surface(texture.getTextureID(), w, h, cx, cy, u, v, du, dv)));
  }

  private WeaponSprites() {}
}
