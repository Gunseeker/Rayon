package dev.lazurite.rayon.impl.bullet.collision.space.generator;

import com.jme3.bounding.BoundingBox;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.cache.ChunkCache;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/** Displacement and drag evaluated once per Bullet substep. */
public final class PressureGenerator {
    public static final float WATER_DENSITY = 1000f;
    private static final float AIR_DENSITY = 1.225f;
    private static final int SAMPLES_PER_AXIS = 3;
    private static final int SAMPLE_COUNT = SAMPLES_PER_AXIS * SAMPLES_PER_AXIS * SAMPLES_PER_AXIS;
    private static final float MAX_VERTICAL_SWEEP = 4;
    private static final Liquid WATER = new Liquid(WATER_DENSITY, 6.5f, 15, 5, 1.65f, 6, 8, 1.6f);
    private static final Liquid LAVA = new Liquid(1700, 28, 145, 8, 1.35f, 27, 16, 0.7f);

    private PressureGenerator() {}

    public static void step(MinecraftSpace space) {
        var cache = space.getChunkCache();
        var gravity = space.getGravity(new Vector3f());
        var location = new Vector3f();
        var rotation = new Quaternion();
        var velocity = new Vector3f();
        var fallbackBounds = new BoundingBox();
        var force = new Vector3f();
        var angularVelocity = new Vector3f();
        var liquidVectors = cache.hasWater() || cache.hasLava() ? new LiquidVectors() : null;
        Vector3f airNormal = null;
        Vector3f airTorque = null;
        var water = new LiquidSample();
        var lava = new LiquidSample();

        for (var body : space.getRigidBodiesByClass(ElementRigidBody.class)) {
            if (body.isStatic() || !body.isActive()) {
                continue;
            }
            var drag = body.getDragType();
            boolean samplesWater = body.isWaterBuoyancyEnabled() || body.isWaterDragEnabled();
            boolean samplesLava = samplesWater && body.isLavaPhysicsEnabled() && cache.hasLava();
            if (!samplesWater && drag == ElementRigidBody.DragType.NONE && body.getDownwardAirResistance() <= 0
                    && body.getAmbientDownwardResistance() <= 0 && body.getSlowFallingResistance() <= 0 && body.getLevitationSpeed() <= 0 && body.getAerodynamics() == null) {
                body.setWaterImmersion(0);
                body.setLavaImmersion(0);
                continue;
            }

            int activationState = body.getActivationState();
            float deactivationTime = body.getDeactivationTime();
            body.getPhysicsLocation(location);
            body.getPhysicsRotation(rotation);
            body.getLinearVelocity(velocity);
            var bounds = body.localPressureBounds(fallbackBounds, force);

            water.clear();
            lava.clear();
            if (samplesWater && cache.hasWater() || samplesLava) {
                // The usual water forces use the current pose. Sweep vertical travel only for
                // bubble currents and lava's vertical resistance, which can start this substep.
                float travel = samplesLava || cache.hasBubbleColumns()
                        ? Mth.clamp(velocity.y * space.getAccuracy(), -MAX_VERTICAL_SWEEP, MAX_VERTICAL_SWEEP) : 0;
                sampleLiquids(cache, location, rotation, bounds, travel, water, samplesLava ? lava : null, liquidVectors);
            }
            float waterImmersion = water.weight / SAMPLE_COUNT;
            float lavaImmersion = lava.weight / SAMPLE_COUNT;
            float lavaVerticalImmersion = Mth.clamp(lava.sweptWeight / SAMPLE_COUNT, 0, 1);
            body.setWaterImmersion(waterImmersion);
            body.setLavaImmersion(lavaImmersion);
            float time = body.getTimeScale();
            float seconds = space.getAccuracy() * time;
            float forceScale = time * time;
            if (time != 1) velocity.divideLocal(time);
            applyLiquid(body, gravity, velocity, seconds, forceScale, WATER, waterImmersion, waterImmersion, water, force, angularVelocity);
            applyLiquid(body, gravity, velocity, seconds, forceScale, LAVA, lavaImmersion, lavaVerticalImmersion, lava, force, angularVelocity);
            applyBubbleCurrent(body, velocity.y, water, forceScale, force);
            float immersion = waterImmersion + lavaImmersion;
            if (immersion < 1) {
                float exposed = 1 - immersion;
                var aero = body.getAerodynamics();
                boolean fluttering = aero != null && exposed > 0.85f && velocity.y < -0.55f;
                float baseDrag = fluttering && aero.horizontalDrag() < 0 ? 1 + aero.horizontalDrag() : 1;
                applyAirDrag(body, location, rotation, velocity, bounds, exposed * baseDrag * forceScale, force, angularVelocity);
                float resistance = Math.max(body.getAmbientDownwardResistance() + body.getDownwardAirResistance(), body.getSlowFallingResistance());
                if (fluttering) {
                    if (airNormal == null) {
                        airNormal = new Vector3f();
                        airTorque = new Vector3f();
                    }
                    float dt = seconds;
                    int thinAxis = bounds.getXExtent() < bounds.getYExtent() && bounds.getXExtent() < bounds.getZExtent()
                            ? 0 : bounds.getYExtent() < bounds.getZExtent() ? 1 : 2;
                    rotation.mult(thinAxis == 0 ? Vector3f.UNIT_X : thinAxis == 1 ? Vector3f.UNIT_Y : Vector3f.UNIT_Z, airNormal);
                    if (airNormal.y < 0) {
                        airNormal.negateLocal();
                    }
                    resistance *= 1 + aero.orientationDrag() * (airNormal.y - 0.5f);
                    var angular = body.getAngularVelocity(airTorque).divideLocal(time);
                    applyFlutter(body, aero, velocity, airNormal, angular, location,
                            exposed * body.getFlutterResponse() * forceScale, dt);
                }
                float target = body.getLevitationSpeed();
                float acceleration = 0;
                if (resistance > 0 && velocity.y < 0) {
                    float dt = seconds;
                    float blend = (float) -Math.expm1(resistance * velocity.y * exposed * dt);
                    acceleration = -velocity.y * blend / dt;
                }
                if (target > 0) {
                    float lift = Math.max(0, -gravity.y + Math.clamp((target - velocity.y) * 5, -18, 20)) * exposed;
                    // Use the stronger response when both effects oppose a downward impact.
                    acceleration = Math.max(acceleration, lift);
                }
                if (fluttering && aero.horizontalDrag() < 0 && target == 0) {
                    float horizontalSpeed = (float) Math.sqrt(velocity.x * velocity.x + velocity.z * velocity.z);
                    acceleration += Math.min(1.55f, 0.30f * horizontalSpeed * airNormal.y) * exposed;
                }
                if (acceleration > 0) {
                    body.applyCentralForce(location.set(0, body.getMass() * acceleration * forceScale, 0));
                }
            }

            // Preserving the sleep timer is safe only once fluid support and motion have settled.
            boolean stillFluid = (body.hasUpwardBubblePropulsion() ? water.upwardWeight : 0) + water.downwardWeight == 0
                    && water.flow.lengthSquared() + lava.flow.lengthSquared() < 0.0025f;
            boolean stillInLiquid = velocity.lengthSquared() < 0.0025f;
            boolean balanced = body.isWaterBuoyancyEnabled()
                    && Math.abs(water.buoyantMass + lava.buoyantMass - body.getMass()) < body.getMass() * 0.08f;
            if (immersion == 0 || stillFluid && (balanced || stillInLiquid)) {
                body.restoreActivationState(activationState, deactivationTime);
            }
        }
    }

    private static void applyFlutter(ElementRigidBody body, ElementRigidBody.Aerodynamics aero,
                                     Vector3f velocity, Vector3f normal, Vector3f torque, Vector3f force,
                                     float exposed, float seconds) {
        // Airflow redirects part of the descent and a bounded stall torque varies with each body.
        float phase = body.advanceAerodynamicPhase(aero.period() * seconds);
        float crosswind = (float) Math.sin(phase);
        float down = Math.min(-velocity.y, 7);
        float forward = Math.min(12, (float) Math.sqrt(velocity.x * velocity.x + velocity.z * velocity.z));
        float swirl = aero.sway() * down;
        float drag = Math.max(0, aero.horizontalDrag());
        float bank = aero.bank() * (down + 0.24f * forward);
        float sidewaysX = swirl * (normal.x + 0.44f * crosswind) + bank * normal.x;
        float sidewaysZ = swirl * (normal.z + 0.44f * (float) Math.cos(phase)) + bank * normal.z;
        float horizontalSpeedSquared = velocity.x * velocity.x + velocity.z * velocity.z;
        if (aero.horizontalDrag() < 0 && horizontalSpeedSquared > 2.25f) {
            // Banking redirects motion across the airflow without powering the forward axis.
            float along = (sidewaysX * velocity.x + sidewaysZ * velocity.z) / horizontalSpeedSquared;
            sidewaysX -= along * velocity.x;
            sidewaysZ -= along * velocity.z;
        }
        body.applyCentralForce(force.set(
                Math.clamp(sidewaysX - velocity.x * drag, -12, 12), 0,
                Math.clamp(sidewaysZ - velocity.z * drag, -12, 12)).multLocal(body.getMass() * exposed));

        float turn = aero.sway() * exposed * body.getMass() * 0.042f;
        torque.set(turn * (normal.z - 0.52f * crosswind - 0.17f * torque.x),
                -turn * 0.06f * torque.y,
                turn * (-normal.x + 0.52f * (float) Math.cos(phase) - 0.17f * torque.z));
        body.applyTorque(torque);
    }

    private static void sampleLiquids(ChunkCache cache, Vector3f location, Quaternion rotation, BoundingBox bounds,
                                      float travel, LiquidSample water, LiquidSample lava, LiquidVectors vectors) {
        var size = bounds.getExtent(vectors.offset).multLocal(2f / SAMPLES_PER_AXIS);
        var center = rotation.mult(bounds.getCenter(vectors.center), vectors.center);
        var axisX = rotation.mult(vectors.axisX.set(size.x, 0, 0), vectors.axisX);
        var axisY = rotation.mult(vectors.axisY.set(0, size.y, 0), vectors.axisY);
        var axisZ = rotation.mult(vectors.axisZ.set(0, 0, size.z), vectors.axisZ);
        var offset = vectors.offset;
        // Smooth the waterline across each projected cell, including the thinnest item models.
        float halfHeight = Math.max(0.025f, 0.5f * (Math.abs(axisX.y) + Math.abs(axisY.y) + Math.abs(axisZ.y)));
        double sweep = Math.abs(travel);
        if (sweep < 0.001) {
            travel = 0;
            sweep = 0;
        }
        int middle = SAMPLES_PER_AXIS / 2;
        for (int x = -middle; x <= middle; x++) {
            for (int y = -middle; y <= middle; y++) {
                for (int z = -middle; z <= middle; z++) {
                    offset.set(center.x + x * axisX.x + y * axisY.x + z * axisZ.x,
                            center.y + x * axisX.y + y * axisY.y + z * axisZ.y,
                            center.z + x * axisX.z + y * axisY.z + z * axisZ.z);
                    int blockX = Mth.floor((double) location.x + offset.x);
                    int blockZ = Mth.floor((double) location.z + offset.z);
                    double minY = (double) location.y + offset.y - halfHeight;
                    double maxY = minY + halfHeight * 2;
                    double sweptMinY = minY + Math.min(0, travel);
                    int lastY = Mth.floor(maxY + Math.max(0, travel));
                    for (int blockY = Mth.floor(sweptMinY); blockY <= lastY; blockY++) {
                        long key = BlockPos.asLong(blockX, blockY, blockZ);
                        var cell = cache.getWaterCell(key);
                        var sample = water;
                        if (cell == null && lava != null) {
                            cell = cache.getLavaCell(key);
                            sample = lava;
                        }
                        if (cell == null) {
                            continue;
                        }
                        double top = (double) blockY + cell.height();
                        float overlap = (float) (Math.min(maxY, top) - Math.max(minY, blockY));
                        float fraction = Math.max(0, overlap / (2 * halfHeight));
                        if (fraction > 0) {
                            sample.add(offset, cell.flow(), fraction);
                        }
                        int direction = cell.bubbleDirection();
                        if (sample == lava || direction != 0) {
                            float exposure = sweep == 0 ? fraction
                                    : sweptImmersion(sweptMinY, 2 * halfHeight, sweep, blockY, top);
                            if (sample == lava) {
                                lava.sweptWeight += exposure;
                            } else if (direction > 0) {
                                water.upwardWeight += exposure;
                            } else {
                                water.downwardWeight += exposure;
                            }
                        }
                    }
                }
            }
        }
    }

    /** Average overlap of the moving sample with one liquid cell over this substep. */
    private static float sweptImmersion(double start, double height, double travel, double bottom, double top) {
        double toTop = top - start;
        double toBottom = bottom - start;
        double belowTop = overlapIntegral(toTop, height) - overlapIntegral(toTop - travel, height);
        double belowBottom = overlapIntegral(toBottom, height) - overlapIntegral(toBottom - travel, height);
        return (float) Mth.clamp((belowTop - belowBottom) / (height * travel), 0, 1);
    }

    /** Antiderivative of clamp(depth, 0, height). */
    private static double overlapIntegral(double depth, double height) {
        double ramp = Mth.clamp(depth, 0, height);
        return 0.5 * ramp * ramp + height * Math.max(0, depth - height);
    }

    private static void applyLiquid(ElementRigidBody body, Vector3f gravity, Vector3f velocity, float dt, float forceScale,
                                    Liquid liquid, float immersion, float verticalImmersion, LiquidSample sample,
                                    Vector3f force, Vector3f angularVelocity) {
        if (immersion <= 0 && verticalImmersion <= 0) {
            return;
        }
        if (immersion > 0) {
            sample.center.divideLocal(sample.weight);
            sample.flow.divideLocal(sample.weight);
        }
        float mass = body.getMass();
        if (immersion > 0 && body.isWaterBuoyancyEnabled()) {
            // Limit the initial acceleration of exceptionally light shapes on water entry.
            float volume = liquid == LAVA ? body.getLavaDisplacementVolume() : body.getWaterDisplacementVolume();
            sample.buoyantMass = Math.min(liquid.density() * volume, 4 * mass) * immersion;
            body.applyForce(force.set(gravity).multLocal(-sample.buoyantMass * forceScale), sample.center);
        }
        if (body.isWaterDragEnabled()) {
            float drag = Math.max(0, body.getDragCoefficient()) * body.getFluidResponse();
            float surfaceContact = 4 * immersion * (1 - immersion);
            float linearRate = liquid.horizontalRate() * immersion;
            var relativeVelocity = force.set(sample.flow).multLocal(liquid.flowSpeed()).subtractLocal(velocity);
            // Downward entry uses volume-dependent resistance without the surface
            // stabilization that damps small oscillations and upward heave.
            float speed = Math.abs(relativeVelocity.y);
            float entering = Mth.clamp((relativeVelocity.y - 0.9f) / 4, 0, 1);
            float submergedRate = Mth.lerp(entering, liquid.verticalRate() + 9 * speed,
                    liquid.entryRate() + liquid.entryDrag() * speed);
            float verticalSurfaceContact = 4 * verticalImmersion * (1 - verticalImmersion);
            float verticalRate = submergedRate * verticalImmersion + 32 * verticalSurfaceContact * (1 - entering);
            float horizontalBlend = (float) -Math.expm1(-linearRate * drag * dt);
            float verticalBlend = (float) -Math.expm1(-verticalRate * drag * dt);
            body.applyCentralForce(relativeVelocity.multLocal(horizontalBlend, verticalBlend, horizontalBlend).multLocal(mass * forceScale / dt));

            // Buoyancy supplies the righting torque. Extra resistance at the waterline
            // damps rocking after the item rises while leaving submerged spin intact longer.
            float angularRate = liquid.angularRate() * immersion + liquid.surfaceAngularRate() * surfaceContact;
            if (angularRate > 0) {
                body.getAngularVelocity(angularVelocity).multLocal((float) Math.exp(-angularRate * drag * dt));
                body.setAngularVelocity(angularVelocity);
            }
        }
    }

    private static void applyBubbleCurrent(ElementRigidBody body, float verticalSpeed, LiquidSample water,
                                           float forceScale, Vector3f force) {
        if (water.upwardWeight + water.downwardWeight == 0) {
            return;
        }
        // Each current transfers momentum to its share of the item. Crossing the
        // seam between opposing columns does not disable their resistance.
        float upward = body.hasUpwardBubblePropulsion() ? Mth.clamp(14 * (5.4f - verticalSpeed), -70, 80) : 0;
        float downward = Mth.clamp(14 * (-4.2f - verticalSpeed), -70, 80);
        float acceleration = (water.upwardWeight * upward + water.downwardWeight * downward) / SAMPLE_COUNT;
        if (acceleration != 0) {
            body.applyCentralForce(force.set(0, body.getMass() * acceleration * body.getFluidResponse() * forceScale, 0));
        }
    }

    private static void applyAirDrag(ElementRigidBody body, Vector3f location, Quaternion rotation, Vector3f velocity,
                                     BoundingBox bounds, float exposed, Vector3f force, Vector3f angularVelocity) {
        float factor = -0.5f * body.getDragCoefficient() * body.getAirDragMultiplier() * AIR_DENSITY * exposed;
        if (body.getDragType() == ElementRigidBody.DragType.SIMPLE) {
            float area = bounds.getExtent(force).lengthSquared();
            force.set(velocity).multLocal(factor * area * velocity.length());
            if (force.lengthSquared() > 0 && Vector3f.isValidVector(force)) {
                body.applyCentralForce(force);
            }
        } else if (body.isAirDragEnabled()) {
            body.getAngularVelocity(angularVelocity);
            for (var triangle : body.getMinecraftShape().getTriangles(rotation)) {
                var offset = triangle.getCentroid();
                var area = triangle.getArea();
                var relative = angularVelocity.cross(offset).addLocal(velocity);
                if (relative.dot(area) > 0) {
                    float densityAtHeight = (float) Math.exp(-0.000114f * (location.y + offset.y - 62));
                    force.set(area).multLocal(factor * densityAtHeight * relative.lengthSquared());
                    if (Vector3f.isValidVector(force)) {
                        body.applyForce(force, offset);
                    }
                }
            }
        }
    }

    private record Liquid(float density, float horizontalRate, float verticalRate, float entryRate, float entryDrag,
                          float angularRate, float surfaceAngularRate, float flowSpeed) {}

    private static final class LiquidVectors {
        private final Vector3f center = new Vector3f();
        private final Vector3f axisX = new Vector3f();
        private final Vector3f axisY = new Vector3f();
        private final Vector3f axisZ = new Vector3f();
        private final Vector3f offset = new Vector3f();
    }

    private static final class LiquidSample {
        private final Vector3f center = new Vector3f();
        private final Vector3f flow = new Vector3f();
        private float weight;
        private float buoyantMass;
        private float sweptWeight;
        private float upwardWeight;
        private float downwardWeight;

        void clear() {
            center.zero();
            flow.zero();
            weight = 0;
            buoyantMass = 0;
            sweptWeight = 0;
            upwardWeight = 0;
            downwardWeight = 0;
        }

        void add(Vector3f point, Vector3f current, float fraction) {
            center.addLocal(point.x * fraction, point.y * fraction, point.z * fraction);
            flow.addLocal(current.x * fraction, current.y * fraction, current.z * fraction);
            weight += fraction;
        }
    }
}
