package mindustry.world.blocks.defense.turrets;

import arc.audio.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.annotations.Annotations.*;
import mindustry.content.*;
import mindustry.entities.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.world.consumers.*;
import mindustry.world.meta.*;

import static mindustry.Vars.*;

public class TractorBeamTurret extends BaseTurret{
    public final int timerTarget = timers++;
    public float retargetTime = 5f;

    public float shootCone = 6f;
    public float shootLength = 5f;
    public float laserWidth = 0.6f;
    public float force = 0.3f;
    public float scaledForce = 0f;
    public float damage = 0f;
    public boolean targetAir = true, targetGround = false;
    /** Number of beams created. */
    public int maxTargets = 1;
    /** If non-negative, the maximum total force this turret will exert towards all targets. */
    public float forceBudget = -1;
    /** Whether to pull units at a certain proportion of their speed. */
    public boolean clampedVelocity = false;
    /** Fraction of speed used for clampedVelocity. */
    public float targetVelocity = 0.75f;
    /** If targetVelocity is true, equalizes the effective slowdown from push and pull forces. */ // complicated ik
    public boolean equalize = true;
    public Color laserColor = Color.white;
    public StatusEffect status = StatusEffects.none;
    public float statusDuration = 300;
    public float statusChance = 1f;

    public Sound shootSound = Sounds.beamParallax;
    public float shootSoundVolume = 0.9f;

    public @Load(value = "@-base", fallback = "block-@size") TextureRegion baseRegion;
    public @Load("@-laser") TextureRegion laser;
    public @Load(value = "@-laser-start", fallback = "@-laser-end") TextureRegion laserStart;
    public @Load("@-laser-end") TextureRegion laserEnd;

    public TractorBeamTurret(String name){
        super(name);

        rotateSpeed = 10f;
        coolantMultiplier = 1f;
        envEnabled |= Env.space;
    }

    @Override
    public TextureRegion[] icons(){
        return new TextureRegion[]{baseRegion, region};
    }

    @Override
    public void setStats(){
        super.setStats();

        stats.add(Stat.targetsAir, targetAir);
        stats.add(Stat.targetsGround, targetGround);
        if(damage > 0) stats.add(Stat.damage, damage * 60f, StatUnit.perSecond);
        if(status != StatusEffects.none && statusChance > 0f){
            stats.add(Stat.status, StatValues.statusText(status, statusDuration, statusChance));
        }

        //TODO replace entry with something else maybe
        if(coolant != null){
            stats.replace(Stat.booster, StatValues.boosters(1, coolant.amount, coolantMultiplier, true, coolant::consumes));
        }
    }

    @Override
    public void init(){
        super.init();

        updateClipRadius(range + tilesize);
    }

    public class TractorBeamBuild extends BaseTurretBuild{
        public float strength;
        public boolean any;
        public float coolMult = 1f;
        private final Seq<Unit> entities = new Seq<>();
        private final Seq<Unit> remaining = new Seq<>();
        private final Seq<Vec2> targetPositions = new Seq<>();
        private final FloatSeq pullStrengths = new FloatSeq();

        @Override
        public void updateTile(){
            if(activationTimer > 0){
                activationTimer -= Time.delta;
                return;
            }

            //retarget
            if(timer(timerTarget, retargetTime)){
                entities.clear();
                Units.nearbyEnemies(team, x, y, range, u -> {
                    if(u.checkTarget(targetAir, targetGround) && u.type.targetable && !entities.contains(u)){
                        entities.add(u);
                    }
                });
                entities.sort(u -> u.dst2(this));
            }

            //consume coolant
            //... this isnr actually working
            if(!entities.isEmpty() && coolant != null && coolant.efficiency(this) > 0 && efficiency > 0){
                float capacity = coolant instanceof ConsumeLiquidFilter filter ? filter.getConsumed(this).heatCapacity : (coolant.consumes(liquids.current()) ? liquids.current().heatCapacity : 0.4f);
                float amount = coolant.amount * coolant.efficiency(this);
                coolant.update(this);
                coolMult = 1f + (amount * capacity * coolantMultiplier);

                if(Mathf.chance(0.06 * amount)){
                    coolEffect.at(x + Mathf.range(size * tilesize / 2f), y + Mathf.range(size * tilesize / 2f));
                }
            }

            float eff = efficiency * coolMult, edelta = eff * delta();

            pullStrengths.clear();
            targetPositions.clear();
            remaining.clear();
            entities.remove(unit -> dead);
            if(!entities.isEmpty()){
                rotation = Angles.moveToward(rotation, angleTo(entities.first()), rotateSpeed * edelta);
            }

            float budget = forceBudget * coolMult;
            for(int i = 0; i < entities.size && i < maxTargets; i++){
                Unit target = entities.get(i);
                if(forceBudget >= 0 && budget <= 0) break;
                any = false;

                //look at target
                if(target != null && target.within(this, range + target.hitSize / 2f) && target.team() != team && target.checkTarget(targetAir, targetGround) && efficiency > 0.02f){
                    remaining.add(target);
                    if(!headless){
                        control.sound.loop(shootSound, this, shootSoundVolume);
                    }

                    targetPositions.add(new Vec2(target.x, target.y));
                    strength = Mathf.lerpDelta(strength, 1f, 0.1f);

                    if(status != StatusEffects.none && Mathf.chance(statusChance)){
                        target.apply(status, statusDuration);
                    }

                    any = true;
                    float calculatedForce = (force + (1f - target.dst(this) / range) * scaledForce);
                    if(clampedVelocity){
                        float clamp = (targetVelocity - target.vel.dot(Tmp.v1.set(this).sub(target).nor())) / ((target.type.speed != 0) ? target.type.speed : 1);
                        calculatedForce *= Math.min(Math.abs(clamp), 1f) * Math.signum(clamp);
                        if(equalize){
                            calculatedForce *= (Math.signum(calculatedForce) == -1 && targetVelocity != 1f) ? (1f / (1f - targetVelocity)) : 1f;
                        }
                        pullStrengths.add(Math.max(clamp * 0.5f, 0.4f));
                    }
                    if(forceBudget >= 0){
                        if(budget > Math.abs(calculatedForce)){
                            budget -= Math.abs(calculatedForce);
                        }else{
                            calculatedForce = budget * Math.signum(calculatedForce);
                            budget = 0;
                        }
                    }
                    //the removal of the .limit might be questionable idk, also potentially repeated?
                    target.impulseNet(Tmp.v1.set(this).sub(target).nor().scl(calculatedForce * target.type.forceMultiplier * edelta));
                }else{
                    strength = Mathf.lerpDelta(strength, 0, 0.1f);
                }
            }
            for(Unit target : remaining){
                if(damage > 0){
                    target.damageContinuousPierce(damage * eff * timeScale * state.rules.blockDamage(team) / remaining.size);
                }
            }
        }

        @Override
        public boolean shouldConsume(){
            return super.shouldConsume() && !entities.isEmpty();
        }

        @Override
        public float estimateDps(){
            if(!any || damage <= 0) return 0f;
            return damage * 60f * efficiency * coolMult;
        }

        @Override
        public void draw(){
            Draw.rect(baseRegion, x, y);
            Drawf.shadow(region, x - (size / 2f), y - (size / 2f), rotation - 90);
            Draw.rect(region, x, y, rotation - 90);

            //draw laser if applicable
            if(any && !isPayload()){
                float ang = 0;
                if(!targetPositions.isEmpty()){
                    Vec2 pos = targetPositions.first();
                    ang = angleTo(pos);
                }
                for(int i = 0; i < targetPositions.size; i++){
                    Vec2 pos = targetPositions.get(i);
                    Draw.z(Layer.tractorBeam);

                    Draw.mixcol(laserColor, Mathf.absin(4f, 0.6f));

                    if(!renderer.animateShields){
                        Draw.alpha(0.1f);
                    }

                    float p = (pullStrengths.contains(i)) ? pullStrengths.get(i) : 1;
                    Drawf.laser(laser, laserStart, laserEnd,
                    x + Angles.trnsx(ang, shootLength), y + Angles.trnsy(ang, shootLength),
                    pos.x, pos.y, strength * efficiency * laserWidth * p);
                    Draw.alpha(1);

                    Draw.mixcol();
                }
            }
        }

        @Override
        public void write(Writes write){
            super.write(write);

            write.f(rotation);
        }

        @Override
        public void read(Reads read, byte revision){
            super.read(read, revision);

            rotation = read.f();
        }
    }
}
