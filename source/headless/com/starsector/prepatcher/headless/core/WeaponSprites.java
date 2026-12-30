package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Sprite;
import com.fs.graphics.Texture;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.trackers.G;
import com.fs.starfarer.combat.entities.ship.trackers.MultiBarrelRecoilTracker;
import com.fs.starfarer.loading.specs.BaseWeaponSpec;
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
  private static final VarHandle CENTER, CUTS, FIXED, PIVOT, FIRED;
  private static final MethodHandle RECOIL, SPRITE;
  static {
    try {
      SPRITE = MethodHandles.publicLookup().findVirtual(Class.forName("com.fs.starfarer.settings.new"),
          "getSprite", MethodType.methodType(Sprite.class));
      var burst = Class.forName("com.fs.starfarer.combat.entities.ship.trackers.new");
      FIRED = MethodHandles.privateLookupIn(burst, MethodHandles.lookup()).findVarHandle(burst, "øo0000", int.class);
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

  // O0OO and damage.class normally change sprite attributes during rendering. Read the cells directly.
  private static final int DAMAGE = 1 << 20, GLOW = 1 << 21, CHARGE = 1 << 22;
  private static VarHandle field(Class<?> owner, String name) {
    try {
      return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflectVarHandle(owner.getDeclaredField(name));
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final Class<?> DAMAGE_TYPE = com.fs.starfarer.combat.entities.ship.oOOO.O0OO.class;
  private static final VarHandle CELLS = field(DAMAGE_TYPE, "Ø00000"), RADIUS = field(DAMAGE_TYPE, "ÒO0000");
  private static final Class<?> CELL = CELLS.varType().componentType();
  private static final VarHandle HEALTH = field(CELL, "ÔO0000"), CHAR = field(CELL, "new_super"),
      SCORCH = field(CELL, "Ø00000"), HEAT = field(CELL, "ö00000"), LEVEL = field(CELL, "new"),
      FLICKER = field(CELL, "õ00000"), PULSE = field(CELL, "Ö00000");

  private record Fields(VarHandle base, VarHandle frames, VarHandle hidden, VarHandle additive, VarHandle barrels,
      VarHandle below, VarHandle first, VarHandle burst, MethodHandle charge, VarHandle light,
      VarHandle pulse, Glow glow) {}
  private record Glow(VarHandle level, VarHandle sprite, VarHandle tint, VarHandle width,
      VarHandle height, VarHandle converge) {}
  private static final ClassValue<Fields> FIELDS = new ClassValue<>() {
    @Override protected Fields computeValue(Class<?> type) {
      try {
        boolean beam = type.getName().equals(BEAM);
        var l = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
        var tracker = field(type, beam ? "new_float$interface" : "Oøôo00");
        return new Fields(l.findVarHandle(type, beam ? "new_if$interface" : "Ôøôo00", Sprite.class),
            l.findVarHandle(type, beam ? "ÓÕõo00" : "Oõôo00", Sprite[].class),
            l.findVarHandle(type, beam ? "ÖÔõo00" : "float_Object$interface", boolean.class),
            l.findVarHandle(type, beam ? "öÕõo00" : "null_String$interface", boolean.class),
            beam ? null : l.findVarHandle(type, "interface_new$interface", MultiBarrelRecoilTracker.class),
            beam ? null : l.findVarHandle(type, "õõôo00", boolean.class),
            beam ? null : l.findVarHandle(type, "öõôo00", int.class),
            tracker, MethodHandles.publicLookup().findVirtual(tracker.varType(), beam ? "Õ00000" : "if_super",
                MethodType.methodType(float.class)),
            field(type, beam ? "ØÔõo00" : "Öôôo00"), field(type, beam ? "OÔõo00" : "ÖØôo00"),
            beam ? new Glow(field(type,"float_float$interface"),field(type,"ÔØõo00"),field(type,"while_int$interface"),
                field(type,"ÖÖõo00"),field(type,"öÓõo00"),field(type,"õÕõo00"))
                : new Glow(field(type,"Øøôo00"),field(type,"float_class$interface"),field(type,"Øôôo00"),
                field(type,"õöôo00"),field(type,"oØôo00"),null));
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException(type.getName(), e);
      }
    }
  };

  static List<WeaponSprite> read(CombatRegistry registry, CombatView view) {
    var out = new ArrayList<WeaponSprite>();
    for (var pose : view.ships()) {
      var live = registry.ship(pose.id());
      if (live.getClass() != Ship.class) continue;
      Ship ship = (Ship) live;
      if (pose.phased() && !ShotSprites.activeCloak(ship)) continue;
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
    var slot = weapon.getSlot();
    if (slot == null || slot.getClass() != voidsuper.class || !(slot.isTurret() || slot.isHardpoint())) return;
    var m = ship.mounts().get(index);
    if (!Objects.equals(m.slot(), slot.getId())) throw new IllegalStateException("Mount order changed during capture");
    int flags = slot.isDecorative() ? 4 : 0;
    int blend = flags | ((boolean) fields.additive.get(weapon) ? 1 : 0);
    boolean hidden = (boolean) fields.hidden.get(weapon);
    boolean below = fields.below != null && (boolean) fields.below.get(weapon);
    if (below) missiles(out, ship.id(), index, weapon, fields, blend, alpha);
    if (!hidden) body(out, ship, index, weapon, fields, flags, blend, alpha);
    if (!below && fields.below != null) missiles(out, ship.id(), index, weapon, fields, blend, alpha);
  }

  private static void body(List<WeaponSprite> out, CombatView.Ship ship, int index, WeaponAPI weapon, Fields fields,
      int flags, int blend, float alpha) {
    var m = ship.mounts().get(index);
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
    var tracker = fields.barrels == null ? null : (MultiBarrelRecoilTracker) fields.barrels.get(weapon);
    boolean below = tracker != null && weapon.isRenderBarrelBelow();
    int start = out.size();
    if (below) barrels(out, ship.id(), index, tracker, x, y, m.angle(), flags, alpha);
    if (base != null && base.getClass() == Sprite.class)
      part(out, ship.id(), index, base, x, y, m.angle(), blend,
          alpha, base.getCenterY(), 0, 1);
    if (tracker != null && !below) barrels(out, ship.id(), index, tracker, x, y, m.angle(), flags, alpha);
    if (out.size() > start && weapon.getSpec() instanceof BaseWeaponSpec spec) {
      if (flags == 0 || spec.isShowDamageWhenDecorative())
        damage(out, ship.id(), index, ((com.fs.starfarer.combat.systems.Q)weapon).getDamageTracker(), m, alpha);
      var light = (Sprite) fields.light.get(weapon);
      var glow = fields.glow;
      float intensity = (float) glow.level.get(weapon);
      if (intensity > 0) glow(out, ship.id(), index, weapon, spec, alpha, Math.min(1,intensity), glow,
          light == null ? (Sprite)fields.base.get(weapon) : light);
      if (light != null) {
        // The API can report fully charged during a burst. RC10 renders the tracker's own level.
        float level;
        try {
          level = (float)fields.charge.invoke(fields.burst.get(weapon));
        } catch (Throwable e) {
          throw new IllegalStateException("RC10 weapon charge", e);
        }
        var pulse = (com.fs.starfarer.combat.entities.ship.oOOO.B.o)fields.pulse.get(weapon);
        if (pulse == null || !(level > 0)) return;
        float brightness = pulse.o00000() * level * alpha;
        int jitter = fields.below == null || level >= .7f ? 64 : 0;
        for (int i=0; i<2; ++i)
          part(out,ship.id(),index,light,x,y,m.angle(),CHARGE | 1 | jitter | i<<4,
              brightness,light.getCenterY(),0,1);
      }
    }
  }

  private static void damage(List<WeaponSprite> out, int ship, int index, Object renderer, CombatView.Mount m, float alpha) {
    if (renderer == null) return;
    var cells = (Object[]) CELLS.get(renderer);
    if (cells == null || cells.length == 0 || (float) HEALTH.get(cells[0]) > .9f) return;
    float radius = (float) RADIUS.get(renderer);
    double angle = Math.toRadians(m.angle()-90), c = Math.cos(angle), s = Math.sin(angle);
    float dx = -radius/3, dy = 0;
    for (int i=0; i<cells.length; ++i) {
      var cell = cells[i];
      float x = m.x() + (float)(dx*c-dy*s), y = m.y() + (float)(dx*s+dy*c);
      int a = (int)((float)CHAR.get(cell)*alpha*.75f);
      var mark = (Sprite)SCORCH.get(cell);
      effect(out,ship,index,DAMAGE | i<<5,mark,x,y,m.angle()+mark.getAngle(),
          mark.getWidth(),mark.getHeight(),a<<24 | 0xffffff);
      var hot = (Sprite)HEAT.get(cell);
      float flicker = ((com.fs.starfarer.renderers.damage.G) FLICKER.get(cell)).o00000();
      float heat = ((float)LEVEL.get(cell)+flicker)*(.9f+.1f*(float)PULSE.get(cell))*alpha;
      if (heat >= 1) {
        heat = Math.min(255,heat);
        int color = (int)heat << 24 | 0xff0000 | (int)(heat*.65f) << 8 | (int)(heat*.25f);
        effect(out,ship,index,DAMAGE | i<<5 | 17,hot,x,y,m.angle()+hot.getAngle(),
            hot.getWidth(),hot.getHeight(),color);
      }
      if ((i&1)==0) { dx += radius/3; dy=0; }
      else dy += radius*1.75f;
    }
  }

  private static void effect(List<WeaponSprite> out, int ship, int index, int flags, Sprite sprite,
      float x, float y, float angle, float w, float h, int color) {
    var tex = sprite.getTexture();
    if ((color >>> 24) == 0 || w <= 0 || h <= 0 || tex == null || tex.getTextureID() <= 0) return;
    var surface = new Surface(tex.getTextureID(),w,h,w/2,h/2,sprite.getTexX(),sprite.getTexY(),
        sprite.getTexWidth(),sprite.getTexHeight());
    out.add(new WeaponSprite(ship,index,flags,color,x,y,angle,surface));
  }

  // B.super: an outer halo followed by two jittered copies of the narrow core.
  private static void glow(List<WeaponSprite> out, int ship, int index, WeaponAPI weapon, BaseWeaponSpec spec,
      float alpha, float level, Glow fields, Sprite base) {
    var sprite = (Sprite)fields.sprite.get(weapon);
    if (base == null || sprite == null) return;
    var tint = (Color)fields.tint.get(weapon);
    var color = sprite.getColor();
    if (color == null || color.getClass()!=Color.class || tint!=null && tint.getClass()!=Color.class) return;
    if (tint!=null) color = com.fs.graphics.util.B.o00000(color,tint,level*.8f);
    boolean fixed = weapon.getSlot().isHardpoint();
    int n = (fixed ? spec.getHardpointFireOffsets() : spec.getTurretFireOffsets()).size();
    if (n == 0) return;
    float width = spec.getSpecialWeaponGlowWidth()*(float)fields.width.get(weapon);
    float height = spec.getSpecialWeaponGlowHeight()*(float)fields.height.get(weapon);
    float baseHeight = base.getHeight();
    // Converging beams halve the charge sprite height for this draw only.
    if (fields.converge != null && (boolean)fields.converge.get(weapon)) baseHeight *= .5f;
    float w = width < 0 ? baseHeight*.8f*level/n : width*level;
    float h = height < 0 ? w*n : height*level;
    if (width < 0) w *= -width;
    // Both negative scale factors affect width in RC10's B.super (stores at 158 and 176).
    if (height < 0) w *= -height;
    int argb = (int)(color.getAlpha()*alpha*level)<<24 | color.getRGB() & 0xffffff;
    int core = tint!=null ? argb : (int)(255*alpha*level)<<24 | 0xffffff;
    for (int i=0; i<n; ++i) {
      var p = weapon.getFirePoint(i);
      float a = weapon.getCurrAngle() + (fixed ? spec.getHardpointAngleOffset(i) : spec.getTurretAngleOffset(i));
      int flags = GLOW | i<<7 | 1;
      effect(out,ship,index,flags,sprite,p.x,p.y,a,w*.85f,h*1.25f*.85f,argb);
      for (int k=1; k<=2; ++k)
        effect(out,ship,index,flags | (level>.5f ? k+4 : k)<<4,sprite,p.x,p.y,a,w*.125f*.85f,h*.5f*.85f,core);
    }
  }

  // getMissileRenderData uses the same slot transforms as renderMissiles and fresh sprite wrappers.
  // Firing clears brightness in RC10. Compute its reload fade without writing into the weapon.
  private static void missiles(List<WeaponSprite> out, int ship, int index, WeaponAPI weapon, Fields fields,
      int flags, float alpha) {
    int ammo = weapon.getAmmo();
    if (ammo <= 0 || weapon.isPermanentlyDisabled()) return;
    var rack = weapon.getMissileRenderData();
    if (rack == null || rack.isEmpty()) return;
    int first = (int) fields.first.get(weapon);
    // Without render-time writes, a previously fired tube can still read as dark after
    // reloading. In an alternating rack only the last burst is still being replenished.
    boolean burst = weapon.isInBurst();
    int fired = burst ? (int) FIRED.get(fields.burst.get(weapon)) : weapon.getSpec().getBurstSize();
    float duration = Math.min(.5f, weapon.getCooldown());
    float reload = duration > 0 ? 1 - weapon.getCooldownRemaining() / duration : 1;
    if (burst || weapon.getChargeLevel() == 1) reload = 0;
    for (int i = 0; i < rack.size(); ++i) {
      var missile = rack.get(i);
      float light = missile.getBrightness();
      int rank = (i + rack.size() - first) % rack.size();
      if (rank < ammo) light = rank < rack.size() - fired ? 1 : Math.max(light, reload);
      if (!(light > 0)) continue;
      Sprite sprite;
      try {
        sprite = (Sprite) SPRITE.invoke(missile.getSprite());
      } catch (Throwable e) {
        throw new IllegalStateException("RC10 rack read", e);
      }
      if (sprite == null || sprite.getClass() != Sprite.class) continue;
      var p = missile.getMissileCenterLocation();
      part(out, ship, index, sprite, p.x, p.y, missile.getMissileFacing(), flags | 8 | (i << 4),
          alpha * light, sprite.getCenterY(), 0, 1);
    }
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
