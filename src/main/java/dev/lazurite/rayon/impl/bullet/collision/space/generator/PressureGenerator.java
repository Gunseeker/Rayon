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
    private static final Liquid WATER = new Liquid(WATER_DENSITY, 6.5f, 15, 6, 8, 1.6f);
    private static final Liquid LAVA = new Liquid(1700, 28, 145, 27, 16, 0.7f);

    private PressureGenerator() {}

    public static void step(MinecraftSpace space) {
        var cache = space.getChunkCache();
        var gravity = space.getGravity(new Vector3f());
        var location = new Vector3f();
        var rotation = new Quaternion();
        var velocity = new Vector3f();
        var bounds = new BoundingBox();
        var water = new LiquidSample();
        var lava = new LiquidSample();

        for (var body : space.getRigidBodiesByClass(ElementRigidBody.class)) {
            if (body.isStatic() || !body.isActive()) {
                continue;
            }
            var drag = body.getDragType();
            boolean samplesWater = body.isWaterBuoyancyEnabled() || body.isWaterDragEnabled();
            boolean samplesLava = samplesWater && body.isLavaPhysicsEnabled() && cache.hasLava();
            if (!samplesWater && drag == ElementRigidBody.DragType.NONE) {
                body.setWaterImmersion(0);
                body.setLavaImmersion(0);
                continue;
            }

            int activationState = body.getActivationState();
            float deactivationTime = body.getDeactivationTime();
            body.getPhysicsLocation(location);
            body.getPhysicsRotation(rotation);
            body.getLinearVelocity(velocity);
            body.getCollisionShape().boundingBox(Vector3f.ZERO, Quaternion.IDENTITY, bounds);

            water.clear();
            lava.clear();
            if (samplesWater && cache.hasWater() || samplesLava) {
                sampleLiquids(cache, location, rotation, bounds, water, samplesLava ? lava : null);
            }
            float waterImmersion = water.weight / SAMPLE_COUNT;
            float lavaImmersion = lava.weight / SAMPLE_COUNT;
            body.setWaterImmersion(waterImmersion);
            body.setLavaImmersion(lavaImmersion);
            applyLiquid(body, gravity, velocity, space.getAccuracy(), WATER, waterImmersion, water);
            applyLiquid(body, gravity, velocity, space.getAccuracy(), LAVA, lavaImmersion, lava);
            applyBubbleCurrent(body, velocity.y, water);
            float immersion = waterImmersion + lavaImmersion;
            if (immersion < 1) {
                applyAirDrag(body, location, rotation, velocity, bounds, 1 - immersion);
            }

            // Preserving the sleep timer is safe only once fluid support and motion have settled.
            boolean stillFluid = water.bubbleWeight == 0 && water.flow.lengthSquared() + lava.flow.lengthSquared() < 0.0025f;
            if (immersion == 0 || stillFluid && (body.isWaterBuoyancyEnabled()
                    ? Math.abs(water.buoyantMass + lava.buoyantMass - body.getMass()) < body.getMass() * 0.08f
                    : velocity.lengthSquared() < 0.0025f)) {
                body.restoreActivationState(activationState, deactivationTime);
            }
        }
    }

    private static void sampleLiquids(ChunkCache cache, Vector3f location, Quaternion rotation, BoundingBox bounds,
                                      LiquidSample water, LiquidSample lava) {
        var size = bounds.getExtent(new Vector3f()).multLocal(2f / SAMPLES_PER_AXIS);
        var center = rotation.mult(bounds.getCenter(new Vector3f()), new Vector3f());
        var axisX = rotation.mult(new Vector3f(size.x, 0, 0), new Vector3f());
        var axisY = rotation.mult(new Vector3f(0, size.y, 0), new Vector3f());
        var axisZ = rotation.mult(new Vector3f(0, 0, size.z), new Vector3f());
        var offset = new Vector3f();
        // Smooth the waterline across each projected cell, including the thinnest item models.
        float halfHeight = Math.max(0.025f, 0.5f * (Math.abs(axisX.y) + Math.abs(axisY.y) + Math.abs(axisZ.y)));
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
                    for (int blockY = Mth.floor(minY); blockY <= Mth.floor(maxY); blockY++) {
                        long key = BlockPos.asLong(blockX, blockY, blockZ);
                        var cell = cache.getWaterCell(key);
                        var sample = water;
                        if (cell == null && lava != null) {
                            cell = cache.getLavaCell(key);
                            sample = lava;
                        }
                        if (cell != null) {
                            float overlap = (float) (Math.min(maxY, (double) blockY + cell.height()) - Math.max(minY, blockY));
                            if (overlap > 0) {
                                sample.add(offset, cell.flow(), overlap / (2 * halfHeight), cell.bubbleDirection());
                            }
                        }
                    }
                }
            }
        }
    }

    private static void applyLiquid(ElementRigidBody body, Vector3f gravity, Vector3f velocity, float dt,
                                    Liquid liquid, float immersion, LiquidSample sample) {
        if (immersion <= 0) {
            return;
        }
        sample.center.divideLocal(sample.weight);
        sample.flow.divideLocal(sample.weight);
        float mass = body.getMass();
        if (body.isWaterBuoyancyEnabled()) {
            // Limit the initial acceleration of exceptionally light shapes on water entry.
            sample.buoyantMass = Math.min(liquid.density() * body.getWaterDisplacementVolume(), 4 * mass) * immersion;
            body.applyForce(gravity.mult(-sample.buoyantMass), sample.center);
        }
        if (body.isWaterDragEnabled()) {
            float drag = Math.max(0, body.getDragCoefficient());
            float surfaceContact = 4 * immersion * (1 - immersion);
            float linearRate = liquid.horizontalRate() * immersion;
            var relativeVelocity = sample.flow.mult(liquid.flowSpeed()).subtractLocal(velocity);
            // Crossing the waterline displaces water. Apply extra resistance to fast
            // vertical motion and heave, without braking horizontal drift or spin.
            float verticalRate = liquid.verticalRate() * immersion + 32 * surfaceContact + 9 * Math.abs(relativeVelocity.y) * immersion;
            float horizontalBlend = (float) -Math.expm1(-linearRate * drag * dt);
            float verticalBlend = (float) -Math.expm1(-verticalRate * drag * dt);
            body.applyCentralForce(relativeVelocity.multLocal(horizontalBlend, verticalBlend, horizontalBlend).multLocal(mass / dt));

            // Buoyancy supplies the righting torque. Extra resistance at the waterline
            // damps rocking after the item rises while leaving submerged spin intact longer.
            float angularRate = liquid.angularRate() * immersion + liquid.surfaceAngularRate() * surfaceContact;
            var angularVelocity = body.getAngularVelocity(new Vector3f());
            angularVelocity.multLocal((float) Math.exp(-angularRate * drag * dt));
            body.setAngularVelocity(angularVelocity);
        }
    }

    private static void applyBubbleCurrent(ElementRigidBody body, float verticalSpeed, LiquidSample water) {
        float fraction = water.bubbleWeight / SAMPLE_COUNT;
        if (fraction == 0) {
            return;
        }
        // Scale by the part of the shape in the column. Momentum from the
        // upper cells continues into air when the liquid stops applying force.
        float targetSpeed = fraction > 0 ? 5.4f : -4.2f;
        float acceleration = Mth.clamp(14 * (targetSpeed - verticalSpeed), -70, 80);
        body.applyCentralForce(new Vector3f(0, body.getMass() * Math.abs(fraction) * acceleration, 0));
    }

    private static void applyAirDrag(ElementRigidBody body, Vector3f location, Quaternion rotation, Vector3f velocity,
                                     BoundingBox bounds, float exposed) {
        float factor = -0.5f * body.getDragCoefficient() * AIR_DENSITY * exposed;
        if (body.getDragType() == ElementRigidBody.DragType.SIMPLE) {
            float area = bounds.getExtent(new Vector3f()).lengthSquared();
            var force = velocity.mult(factor * area * velocity.length());
            if (force.lengthSquared() > 0 && Vector3f.isValidVector(force)) {
                body.applyCentralForce(force);
            }
        } else if (body.isAirDragEnabled()) {
            var angularVelocity = body.getAngularVelocity(new Vector3f());
            for (var triangle : body.getMinecraftShape().getTriangles(rotation)) {
                var offset = triangle.getCentroid();
                var area = triangle.getArea();
                var relative = angularVelocity.cross(offset).addLocal(velocity);
                if (relative.dot(area) > 0) {
                    float densityAtHeight = (float) Math.exp(-0.000114f * (location.y + offset.y - 62));
                    var force = area.mult(factor * densityAtHeight * relative.lengthSquared());
                    if (Vector3f.isValidVector(force)) {
                        body.applyForce(force, offset);
                    }
                }
            }
        }
    }

    private record Liquid(float density, float horizontalRate, float verticalRate, float angularRate,
                          float surfaceAngularRate, float flowSpeed) {}

    private static final class LiquidSample {
        private final Vector3f center = new Vector3f();
        private final Vector3f flow = new Vector3f();
        private float weight;
        private float buoyantMass;
        private float bubbleWeight;

        void clear() {
            center.zero();
            flow.zero();
            weight = 0;
            buoyantMass = 0;
            bubbleWeight = 0;
        }

        void add(Vector3f point, Vector3f current, float fraction, int bubbleDirection) {
            center.addLocal(point.x * fraction, point.y * fraction, point.z * fraction);
            flow.addLocal(current.x * fraction, current.y * fraction, current.z * fraction);
            weight += fraction;
            bubbleWeight += fraction * bubbleDirection;
        }
    }
}
