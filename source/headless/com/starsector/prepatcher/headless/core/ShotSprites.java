package com.starsector.prepatcher.headless.core;

import com.fs.graphics.F;
import com.fs.graphics.Sprite;
import com.fs.graphics.Texture;
import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.graphics.particle.GenericTextureParticle;
import com.fs.graphics.particle.SmoothParticle;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.PhaseCloakSystemAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI.SystemState;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.BallisticProjectile;
import com.fs.starfarer.combat.entities.BeamWeaponRay;
import com.fs.starfarer.combat.entities.ContrailParticle;
import com.fs.starfarer.combat.entities.Missile;
import com.fs.starfarer.combat.entities.MovingRay;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.loading.specs.D;
import com.fs.starfarer.renderers.J;
import com.fs.starfarer.renderers.damage.ExplosionParticleSystem;
import com.fs.starfarer.renderers.damage.OOoO;
import com.fs.starfarer.renderers.fx.DetailedSmokeParticle;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatView.ShotSprite;
import com.starsector.prepatcher.headless.CombatView.Surface;
import java.awt.Color;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Read the current RC10 animator and particle values without invoking a renderer or binding a texture. */
final class ShotSprites {
  private static final int BODY = 0, ADD = 1, TRAIL = 2, BEAM = 3, TIP = 4, FLASH = 5, SCORCH = 6, HEAT = 7;
  private static final int TRAIL_GLOW = 8, TRAIL_SMOKE = 9, SMOKE = 10, DARK = 11, PHASE = 12;
  private static VarHandle field(Class<?> owner, String name) {
    try {
      return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflectVarHandle(owner.getDeclaredField(name));
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final VarHandle PROJECTILE = field(BallisticProjectile.class, "projAnimator"),
      RAY = field(MovingRay.class, "projAnimator"), PULSE = field(MovingRay.class, "maxPulseLength"),
      BULLET = field(RAY.varType(), "Ò00000"), TRAIL_TEX = field(RAY.varType(), "Ó00000"),
      BODY_TEX = field(RAY.varType(), "super"), SCROLL = field(RAY.varType(), "String"),
      LASER = field(BeamWeaponRay.class, "textureAnimator"), FRINGE = field(LASER.varType(), "String"),
      CORE = field(LASER.varType(), "super"), F_PHASE = field(LASER.varType(), "Ò00000"),
      C_PHASE = field(LASER.varType(), "Ó00000"), MULT = field(BeamWeaponRay.class, "coreWidthMult"),
      PULSE_ANIM = field(MovingRay.class, "textureAnimator"), HIT = field(BeamWeaponRay.class, "hitGlow"),
      SCALE = field(BeamWeaponRay.class, "scaleGlowBasedOnDamageEffectiveness"),
      RADIUS = field(BeamWeaponRay.class, "prevGlowMult"),
      HITS = field(CombatEngine.class, "OÔ0000"), FX = field(GenericTextureParticle.class, "texture"),
      GROUPS = field(ExplosionParticleSystem.class, "groups"), DEST = field(GenericTextureParticle.class, "dst"),
      CLOUD = field(DetailedSmokeParticle.class, "texture"),
      WIDTH = field(GenericTextureParticle.class, "width"), HEIGHT = field(GenericTextureParticle.class, "height"),
      SMOOTH = field(SmoothParticle.class, "texture"), OVERRIDE = field(SmoothParticle.class, "override");
  private static final VarHandle BALL_LIGHT = field(BallisticProjectile.class, "shine"),
      RAY_LIGHT = field(MovingRay.class, "shine"), MISSILE_LIGHT = field(Missile.class, "shine"),
      LIGHT = field(J.class, "class"), LIGHT_COLOR = field(J.class, "new"),
      HALO = field(J.class, "o00000"), CENTER = field(J.class, "Ô00000"),
      FRINGE_PASSES = field(BeamWeaponRay.class, "darkFringeIter"),
      CORE_PASSES = field(BeamWeaponRay.class, "darkCoreIter");
  private static final VarHandle CELLS = field(com.fs.starfarer.renderers.damage.D.class, "ô00000"),
      SAMPLE = field(OOoO.class, "int"), CHAR = field(OOoO.class, "ØO0000"),
      HEAT_LEVEL = field(OOoO.class, "o00000"), PULSE_LEVEL = field(OOoO.class, "Õ00000"),
      FLICKER = field(OOoO.class, "ô00000"), SIZE = field(F.o.class, "Ò00000"),
      BATCH = field(F.o.class, "ÒO0000"), SHEET = field(F.class, "ØO0000");
  private final List<ShotSprite> out = new ArrayList<>();
  private long id;

  static List<ShotSprite> read(CombatEngine engine, CombatView view, IdentityHashMap<Object, Long> ids,
      CombatRegistry registry, List<CombatView.EngineJet> jets) {
    var capture = new ShotSprites();
    for (var pose : view.ships()) {
      var live = registry.ship(pose.id());
      if (live.getClass() == Ship.class) {
        Ship ship = (Ship) live;
        capture.id = pose.id();
        capture.phase(ship);
        if (!pose.phased()) capture.damage(ship);
      }
    }
    CombatEngineAPI api = engine;
    int index = 0;
    for (var list : List.of(api.getProjectiles(), api.getMissiles())) {
      for (DamagingProjectileAPI p : list) {
        // Match CombatCapture's order, including missiles occurring in both lists.
        if (index >= view.shots().size() || view.shots().get(index).id() != ids.get(p)) continue;
        capture.id = view.shots().get(index++).id();
        if (p.getClass() == Missile.class) {
          capture.missile((Missile) p);
          EngineJets.missile((Missile) p, -index, jets);
        } else if (p.getClass() == BallisticProjectile.class || p.getClass() == MovingRay.class) capture.shot(p);
      }
    }
    if (index != view.shots().size()) throw new IllegalStateException("Changed projectile list");
    for (var beam : api.getBeams()) {
      if (beam.getClass() != BeamWeaponRay.class) continue;
      capture.id = ids.get(beam);
      capture.beam((BeamWeaponRay) beam);
    }
    capture.id = 0;
    // CombatEngine.render orders alpha smoke between explosions and impacts. The client
    // draws the two contrail groups below the layered scene, preserving their own order.
    for (var group : (DynamicParticleGroup[]) GROUPS.get(engine.getExplosionSystem()))
      capture.particles(group, FLASH);
    capture.particles(engine.getSmoothParticles(), FLASH);
    capture.particles(engine.getExplosionParticles(), FLASH);
    capture.particles(engine.getSmokeParticles(), SMOKE);
    capture.particles((DynamicParticleGroup) HITS.get(engine), FLASH);
    capture.particles(engine.getGlowyContrailParticles(), TRAIL_GLOW);
    capture.particles(engine.getSmokyContrailParticles(), TRAIL_SMOKE);
    return List.copyOf(capture.out);
  }

  private void add(int kind, Texture texture, Color tint, float alpha, float x, float y, float angle,
      float w, float h, float cycles, float offset) {
    if (texture == null || texture.getClass() != Texture.class || texture.getTextureID() <= 0 ||
        !(w > 0 && h > 0 && alpha > 0) || tint == null || tint.getClass() != Color.class) return;
    int a = (int) (tint.getAlpha() * Math.min(1, alpha));
    if (a == 0) return;
    var surface = new Surface(texture.getTextureID(), w, h, w/2, h/2, 0, 0, texture.getWidth(), texture.getHeight());
    out.add(new ShotSprite(id, kind, a << 24 | tint.getRGB() & 0xffffff, x, y, angle, cycles, offset, surface));
  }

  static boolean activeCloak(Ship ship) {
    var system = ship.getPhaseCloak();
    return system != null && system.getClass() == Cloak.TYPE && system.isActive();
  }

  private static final class Cloak {
    static final Class<?> TYPE;
    static final VarHandle DIFFUSE, HIGHLIGHT, TRAIL, LOCATION, FACING, JITTER, SEED;
    static {
      try {
        TYPE = Class.forName("com.fs.starfarer.combat.systems.private");
        var pose = Class.forName(TYPE.getName() + "$o");
        DIFFUSE = field(TYPE, "ôÔ0000");
        HIGHLIGHT = field(TYPE, "void_Object");
        TRAIL = field(TYPE, "String_Object");
        LOCATION = field(pose, "Ò00000");
        FACING = field(pose, "o00000");
        JITTER = field(TYPE, "OÔ0000");
        SEED = field(JITTER.varType(), "seed");
      } catch (ClassNotFoundException e) {
        throw new ExceptionInInitializerError(e);
      }
    }
  }

  // The phase system keeps its own pose history and refreshes the jitter seed during advance.
  private void phase(Ship ship) {
    var pc = ship.getPhaseCloak();
    if (pc == null || pc.getClass() != Cloak.TYPE || ship.isHulk() || ship.isDoNotRenderSprite()
        || ship.isDoNotRender() || ship.isPiece()) return;
    var state = pc.getState();
    float level = pc.getEffectLevel();
    float min = ((PhaseCloakSystemAPI)pc).getMinCoilJitterLevel();
    boolean leaving = state == SystemState.OUT;
    float decay = leaving ? 1-level : 0;
    if (state == SystemState.COOLDOWN) {
      float duration = pc.getCooldown();
      if (duration <= 0) return;
      decay = (float)Math.sqrt(pc.getCooldownRemaining() / duration);
    }
    if (level <= 0 && decay <= 0 && min <= 0) return;
    Sprite diffuse = (Sprite)Cloak.DIFFUSE.get(pc), highlight = (Sprite)Cloak.HIGHLIGHT.get(pc);
    Color outer = pc.getSpec().getEffectColor2(), inner = pc.getSpec().getEffectColor1();
    float hull = ship.getExtraAlphaMult() * ship.getExtraAlphaMult2();
    float alpha = ship.getAlphaMult() * hull * Math.max(decay * .33f, min * .67f) * ship.getExtraAlphaMult2();
    float jitter = Math.max(min, 1-decay);
    if (jitter > 0 && alpha > 0) {
      long seed = (long)Cloak.SEED.get(Cloak.JITTER.get(pc));
      float range = leaving ? 0 : 20 * jitter;
      // JitterRenderer restarts at the same seed for both passes. Never touch its Random.
      var random = new java.util.Random(seed);
      for (int i = 0; i < 15; i++)
        glow(diffuse, outer, alpha, hull, random.nextFloat()*range-range/2, random.nextFloat()*range-range/2, ship.getFacing());
      random.setSeed(seed);
      for (int i = 0; i < 5; i++)
        glow(highlight, inner, alpha, hull, random.nextFloat()*range-range/2, random.nextFloat()*range-range/2, ship.getFacing());
    }
    if (!pc.isActive() || level <= 0) return;
    var trail = (List<?>)Cloak.TRAIL.get(pc);
    float strength = ship.getAlphaMult() * (leaving ? Math.min(1, level/.25f) : level);
    var origin = ship.getLocation();
    boolean drone = ship.isDrone();
    Vector2f last = null;
    float x = 0, y = 0;
    for (int i = 0; i < trail.size(); i++) {
      var pose = trail.get(i);
      var p = (Vector2f)Cloak.LOCATION.get(pose);
      if (last == null || (p.x == last.x && p.y == last.y)) {
        x = p.x;
        y = p.y;
      } else {
        float dx = p.x-last.x, dy = p.y-last.y;
        float scale = Math.min(drone ? 1 : 2, (drone ? 2 : 5)/(float)Math.sqrt(dx*dx+dy*dy));
        x += scale*dx;
        y += scale*dy;
      }
      last = p;
      float a = strength * (i == 0 ? 1 : .2f * (1-(float)i/trail.size())) * ship.getExtraAlphaMult2();
      float facing = (float)Cloak.FACING.get(pose);
      glow(diffuse, outer, a, hull, x-origin.x, y-origin.y, facing);
      glow(highlight, inner, a, hull, x-origin.x, y-origin.y, facing);
    }
  }

  private void glow(Sprite sprite, Color color, float a, float hull, float x, float y, float facing) {
    float w = sprite.getWidth(), h = sprite.getHeight(), dx = w/2-sprite.getCenterX(), dy = h/2-sprite.getCenterY();
    double r = Math.toRadians(facing-90), c = Math.cos(r), s = Math.sin(r);
    add(PHASE, sprite.getTexture(), color, a, x+(float)(dx*c-dy*s), y+(float)(dx*s+dy*c),
        facing-90, w, h, Math.clamp(hull, 0, 1), 0);
  }

  // D renders two sheets clipped to the hull. Read existing cells only, never ask D to create one.
  private void damage(Ship ship) {
    var renderer = ship.getDecalRenderer();
    if (renderer == null || ship.isDoNotRenderSprite() || ship.isDoNotRender() || ship.isPiece()) return;
    var cells = ((java.util.Map<?,?>)CELLS.get(renderer)).values();
    if (cells.isEmpty()) return;
    float alpha = ship.getExtraAlphaMult() * ship.getExtraAlphaMult2() * (ship.isFighter() ? .5f : 1);
    for (int kind = SCORCH; kind <= HEAT; ++kind) {
      if (kind == HEAT && ship.isFighter() && !ship.isHulk()) break;
      for (var cell : cells) {
        var d = (OOoO) cell;
        int argb;
        F.o tile;
        if (kind == SCORCH) {
          int a = Math.min(255,(int)((float)CHAR.get(d)*alpha));
          if (a <= 0) continue;
          argb = a*0x01010101;
          tile = d.Object();
        } else {
          float flicker = ((com.fs.starfarer.renderers.damage.G) FLICKER.get(d)).o00000();
          float heat = ((float)HEAT_LEVEL.get(d)+flicker) * (.9f+.1f*(float)PULSE_LEVEL.get(d)) * alpha;
          heat = Math.min(255,heat);
          if (!(heat >= 1)) continue;
          argb = (int)heat << 24 | 0xff0000 | (int)(heat*.65f) << 8 | (int)(heat*.25f);
          tile = (F.o) SAMPLE.get(d);
        }
        var texture = (Texture)SHEET.get(BATCH.get(tile));
        if (texture == null || texture.getTextureID() <= 0) continue;
        float w = (float) SIZE.get(tile);
        var s = new Surface(texture.getTextureID(),w,w,w/2,w/2,tile.ÒO0000(),tile.ÓO0000(),tile.õ00000(),tile.String());
        out.add(new ShotSprite(id,kind,argb,d.Õ00000(),d.Ò00000(),d.ô00000(),0,0,s));
      }
    }
  }

  // J.o00000 draws two additive layers even if the projectile has no visible sprite.
  private void shine(J light, Vector2f pos, float alpha, boolean bare) {
    if (light == null) return;
    float radius = (float) HALO.get(light);
    if (!(radius > 0)) return;
    var texture = ((Sprite) LIGHT.get(light)).getTexture();
    alpha *= light.o00000();
    float halo = radius * (bare ? 2.5f : 2);
    float center = bare ? radius * .85f : (float) CENTER.get(light);
    add(ADD,texture,(Color)LIGHT_COLOR.get(light),alpha,pos.x,pos.y,0,halo,halo,0,0);
    add(ADD,texture,Color.WHITE,bare ? alpha : alpha*.5f,pos.x,pos.y,0,center,center,0,0);
  }

  private void missile(Missile m) {
    float a = m.getSpriteAlphaOverride();
    if (a < 0) a = m.getCurrentBaseAlpha();
    var pos = m.getLocation();
    var light = (J) MISSILE_LIGHT.get(m);
    boolean under = light != null && !m.isRenderGlowAbove();
    if (under) shine(light,pos,a,m.isMineHasNoSprite());
    var s = m.getSprite();
    if (s != null && s.getClass() == Sprite.class) missileBody(s,m,pos,a,under ? ADD : BODY);
    if (!under && light != null) shine(light,pos,a,m.isMineHasNoSprite());
  }

  private void missileBody(Sprite s, Missile m, Vector2f pos, float a, int kind) {
    float angle = m.getFacing() - 90, dx = s.getWidth()/2 - s.getCenterX(), dy = s.getHeight()/2 - s.getCenterY();
    double r = Math.toRadians(angle), c = Math.cos(r), sn = Math.sin(r);
    add(kind, s.getTexture(), s.getColor(), a, pos.x + (float)(dx*c-dy*sn), pos.y + (float)(dx*sn+dy*c),
        angle, s.getWidth(), s.getHeight(), 0, 0);
  }

  // The RC10 beam and projectile renderers quantize the brightness before squaring it.
  private static float intensity(float brightness) {
    float a = (int)(brightness * 255) / 255f;
    return (int)(255 * (double)a * a) / 255f;
  }

  private void shot(DamagingProjectileAPI p) {
    if (!(p.getProjectileSpec() instanceof D spec)) return;
    Vector2f head, tail;
    float brightness, pulse = 0;
    Object animator;
    if (p instanceof MovingRay r) {
      if (spec.getFringeColor().getAlpha() == 0 && spec.getCoreColor().getAlpha() == 0) return;
      head = r.getTo();
      tail = r.getFrom();
      brightness = r.getBrightness();
      pulse = (float) PULSE.get(r);
      animator = RAY.get(r);
    } else {
      var ball = (BallisticProjectile) p;
      head = ball.getLocation();
      tail = ball.getTailEnd();
      brightness = ball.getBrightness();
      animator = PROJECTILE.get(ball);
    }
    if (tail == null) return;
    float dx = tail.x-head.x, dy = tail.y-head.y, distance = (float) Math.hypot(dx,dy);
    if (distance < pulse) brightness *= distance/pulse;
    shine((J)(p instanceof MovingRay ? RAY_LIGHT : BALL_LIGHT).get(p),head,brightness,false);
    if (distance <= .1f || animator == null) return;
    float alpha = intensity(brightness), width = spec.getWidth();
    float angle = (float) Math.toDegrees(Math.atan2(dy,dx));
    if (p instanceof MovingRay r && spec.getSpawnType() == ProjectileSpawnType.BEAM) {
      var beam = PULSE_ANIM.get(r);
      float pitch = 128 * spec.getPixelsPerTexel();
      if (beam != null && pitch > 0) {
        float x = head.x+dx/2, y = head.y+dy/2;
        boolean dark = spec.isDarkCore();
        layer(BEAM, dark ? spec.getDarkFringeIter() : 1, (Texture) FRINGE.get(beam), spec.getFringeColor(), alpha,
            x,y,angle+180,distance,width*brightness,distance/pitch,(float) F_PHASE.get(beam));
        layer(dark ? DARK : BEAM, dark ? spec.getDarkCoreIter() : 1, (Texture) CORE.get(beam), spec.getCoreColor(),
            alpha,x,y,angle+180,distance,width*brightness*spec.getCoreWidthMult(),distance/pitch,(float) C_PHASE.get(beam));
      }
      return;
    }
    var bullet = (Texture) BULLET.get(animator);
    float nose = bullet == null ? Math.max(width/2, distance*.2f)
        : width * bullet.getImageHeight() / bullet.getImageWidth();
    float x = head.x - dx*nose/(2*distance), y = head.y - dy*nose/(2*distance);
    float core = width * spec.getCoreWidthMult();
    float phase = (float) SCROLL.get(animator);
    if (bullet != null) {
      add(ADD, bullet, spec.getCoreColor(), alpha, x, y, angle+90, core, nose, 0, 0);
    }
    var trail = (Texture) TRAIL_TEX.get(animator);
    add(TRAIL, trail, spec.getFringeColor(), alpha, head.x+dx/2, head.y+dy/2, angle, distance, width, distance/128, phase);
    add(TRAIL, trail, spec.getFringeColor(), alpha, x, y, angle+180, nose, width, -nose/128, phase);
    if (bullet == null) {
      var body = (Texture) BODY_TEX.get(animator);
      add(TRAIL, body, spec.getCoreColor(), alpha, head.x+dx/2, head.y+dy/2,angle,distance,core,distance/128,phase);
      add(TRAIL, body, spec.getCoreColor(), alpha, x,y,angle+180,nose,core,-nose/128,phase);
    }
  }

  private void layer(int kind, int passes, Texture tex, Color tint, float alpha, float x, float y, float angle,
      float w, float h, float cycles, float offset) {
    if (passes <= 0) return;
    int start = out.size();
    add(kind,tex,tint,alpha,x,y,angle,w,h,cycles,offset);
    if (out.size() == start) return;
    if (passes > 65536 - start) throw new IllegalArgumentException("Too many ordnance sprites");
    for (int i=1; i<passes; ++i) out.add(out.get(start));
  }

  private void beam(BeamWeaponRay b) {
    float a = b.getBrightness(), w = b.getWidth()*a;
    var anim = LASER.get(b);
    if (anim == null || !(w>0)) return;
    float pitch = 128*b.getPixelsPerTexel();
    if (!(pitch>0)) return;
    // Beam endpoints and their interpolation come directly from HLV.
    boolean dark = b.isDarkCore();
    layer(BEAM, dark ? (int)FRINGE_PASSES.get(b) : 1, (Texture) FRINGE.get(anim), b.getFringeColor(),
        intensity(a),0,0,0,pitch,w,0,(float) F_PHASE.get(anim));
    layer(dark ? DARK : BEAM, dark ? (int)CORE_PASSES.get(b) : 1, (Texture) CORE.get(anim), b.getCoreColor(),
        intensity(a),0,0,0,pitch,w*(float)MULT.get(b),0,(float) C_PHASE.get(anim));
    var hit = (Sprite) HIT.get(b);
    float glow = Math.min(a,b.getHitGlowBrightness());
    if (hit != null && glow>0) {
      float r = b.getHitGlowRadius();
      if ((boolean) SCALE.get(b)) r *= (float) RADIUS.get(b);
      var core = b.getWeapon().getSpec() instanceof com.fs.starfarer.loading.specs.C spec &&
          spec.isUseGlowColorForHitGlow() ? spec.getGlowColor() : b.getCoreColor();
      add(TIP,hit.getTexture(),b.getFringeColor(),glow,0,0,0,2*r,2*r,0,0);
      add(TIP,hit.getTexture(),core,glow,0,0,0,r/2,r/2,0,0);
    }
  }

  private void particles(DynamicParticleGroup group, int kind) {
    for (var p : group.getParticles()) {
      if (p.getClass() == DetailedSmokeParticle.class) {
        var g = (DetailedSmokeParticle) p;
        add(kind,(Texture)CLOUD.get(),g.getColor(),g.getBrightness(),g.getX(),g.getY(),g.getAngle(),
            g.getSize(),g.getSize(),0,0);
      } else if (p.getClass() == GenericTextureParticle.class) {
        var g = (GenericTextureParticle) p;
        add(kind == FLASH && (int)DEST.get(g) == 771 ? SMOKE : kind,(Texture)FX.get(g),g.getColor(),
            g.getBrightness(),g.getX(),g.getY(),g.getAngle(),
            (float)WIDTH.get(g),(float)HEIGHT.get(g),0,0);
      } else if (p.getClass() == SmoothParticle.class || p.getClass() == ContrailParticle.class) {
        var g = (SmoothParticle) p;
        var tex = (Texture) OVERRIDE.get(g);
        add(kind,tex == null ? (Texture) SMOOTH.get() : tex,g.getColor(),g.getBrightness(),g.getX(),g.getY(),0,
            g.getSize(),g.getSize(),0,0);
      }
    }
  }
}
