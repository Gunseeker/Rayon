package dev.lazurite.rayon.impl.bullet.collision.space.generator;

import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.PhysicsSweepTestResult;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.ConvexShape;
import com.jme3.bullet.objects.PhysicsGhostObject;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Runs on the worker only when a changed block overlaps a simulated body's neighborhood. */
public final class BlockRecovery {
    private static final double CLEARANCE = 0.012;
    private static final float MAX_DISTANCE = 1.1f;
    private PhysicsGhostObject probe;

    public void resolve(MinecraftSpace space, Set<BlockPos> changed, Set<ElementRigidBody> bodies) {
        for (var body : bodies) {
            if (body.isInWorld()) {
                resolveBody(space, changed, body);
            }
        }
    }

    private void resolveBody(MinecraftSpace space, Set<BlockPos> changed, ElementRigidBody body) {
        var bounds = Convert.toMinecraft(body.boundingBox(new BoundingBox()));
        var occupied = new ArrayList<AABB>();
        for (var pos : positions(bounds)) {
            if (!changed.contains(pos)) {
                continue;
            }
            space.getChunkCache().getBlockData(pos).ifPresent(block -> {
                for (var local : block.voxel().toAabbs()) {
                    var part = local.move(pos);
                    if (bounds.intersects(part) && touches(space, body, part)) {
                        occupied.add(part);
                    }
                }
            });
        }
        if (occupied.isEmpty()) {
            return;
        }

        var volume = occupied.getFirst();
        for (var part : occupied) {
            volume = volume.minmax(part);
        }
        var exits = new ArrayList<>(List.of(
                new Vector3f(0, (float) (volume.maxY - bounds.minY + CLEARANCE), 0),
                new Vector3f((float) (volume.minX - bounds.maxX - CLEARANCE), 0, 0),
                new Vector3f((float) (volume.maxX - bounds.minX + CLEARANCE), 0, 0),
                new Vector3f(0, 0, (float) (volume.minZ - bounds.maxZ - CLEARANCE)),
                new Vector3f(0, 0, (float) (volume.maxZ - bounds.minZ + CLEARANCE)),
                new Vector3f(0, (float) (volume.minY - bounds.maxY - CLEARANCE), 0)));
        var outward = Convert.toBullet(bounds.getCenter().subtract(volume.getCenter()));
        if (outward.lengthSquared() > 0.0001f) {
            var direction = outward.normalize();
            float distance = Float.POSITIVE_INFINITY;
            for (var axisExit : exits) {
                float outwardComponent = axisExit.normalize().dot(direction);
                if (outwardComponent > 0.05f) {
                    distance = Math.min(distance, axisExit.length() / outwardComponent);
                }
            }
            if (distance < MAX_DISTANCE) {
                exits.add(direction.mult(distance));
            }
        }
        exits.sort(Comparator.comparingDouble(Vector3f::lengthSquared)
                .thenComparingDouble(exit -> -exit.dot(outward)));
        for (var exit : exits) {
            if (exit.lengthSquared() > MAX_DISTANCE * MAX_DISTANCE) {
                break;
            }
            if (clear(space, bounds, occupied, exit) && !hitsAnotherBody(space, body, exit)) {
                body.setPhysicsLocation(body.getPhysicsLocation(new Vector3f()).addLocal(exit));
                eject(body, exit.normalize(), outward, bounds, exit.length());
                return;
            }
        }
        // Enclosed bodies stay available to Bullet's ordinary contact solver.
        body.activate();
    }

    private static void eject(ElementRigidBody body, Vector3f normal, Vector3f outward, AABB bounds, float correction) {
        var velocity = body.getLinearVelocity(new Vector3f());
        float inward = velocity.dot(normal);
        if (inward < 0) {
            body.setLinearVelocity(velocity.subtractLocal(normal.mult(inward)));
        }

        // The relocation clears deep overlap only. Give the drop a separate, retained
        // exit velocity so floor contacts and friction can settle it in the usual way.
        float speed = 2.05f + Math.min(1.05f, 1.5f * correction);
        var motion = normal.mult(Math.max(0, speed - Math.max(0, inward)));
        if (Math.abs(normal.y) < 0.25f) {
            motion.y += Math.min(0.68f, Math.max(0, 0.68f - velocity.y));
        }
        var offset = outward.subtract(normal.mult(outward.dot(normal)));
        if (normal.y == 0 && offset.lengthSquared() < 0.0001f) {
            offset.set(0, -1, 0);
        }
        float lever = (float) Math.min(0.027, bounds.getSize() * 0.08);
        var before = body.getAngularVelocity(new Vector3f());
        body.applyImpulse(motion.multLocal(body.getMass()), offset.normalize().multLocal(lever));
        var added = body.getAngularVelocity(new Vector3f()).subtractLocal(before);
        if (added.lengthSquared() > 3.24f) {
            body.setAngularVelocity(before.addLocal(added.normalize().multLocal(1.8f)));
        }
        body.activate();
    }

    private boolean touches(MinecraftSpace space, ElementRigidBody body, AABB part) {
        if (probe == null) {
            var shape = new BoxCollisionShape(new Vector3f(1, 1, 1));
            shape.setMargin(0.001f);
            probe = new PhysicsGhostObject(shape);
        }
        probe.getCollisionShape().setScale(new Vector3f((float) (part.getXsize() * 0.5),
                (float) (part.getYsize() * 0.5), (float) (part.getZsize() * 0.5)));
        probe.setPhysicsLocation(Convert.toBullet(part.getCenter()));
        probe.setCollisionGroup(body.getCollisionGroup());
        probe.setCollideWithGroups(body.getCollisionGroup());
        boolean[] intersects = {false};
        space.contactTest(probe, event -> {
            if ((event.getObjectA() == body || event.getObjectB() == body) && event.getDistance1() < -0.002f) {
                intersects[0] = true;
            }
        });
        return intersects[0];
    }

    private static boolean hitsAnotherBody(MinecraftSpace space, ElementRigidBody body, Vector3f exit) {
        var start = body.getPhysicsLocation(new Vector3f());
        var end = start.add(exit);
        var rotation = body.getPhysicsRotation(new Quaternion());
        if (body.getCollisionShape() instanceof ConvexShape shape) {
            var hits = new ArrayList<PhysicsSweepTestResult>();
            space.sweepTest(shape, new Transform(start, rotation), new Transform(end, rotation), hits, 0);
            for (var hit : hits) {
                if (hit.getCollisionObject() instanceof ElementRigidBody obstacle && obstacle != body
                        && hit.getHitNormalLocal(new Vector3f()).dot(exit) < -0.001f) {
                    return true;
                }
            }
        }
        var destination = new PhysicsGhostObject(body.getCollisionShape());
        destination.setPhysicsLocation(end);
        destination.setPhysicsRotation(rotation);
        destination.setCollisionGroup(body.getCollisionGroup());
        destination.setCollideWithGroups(body.getCollideWithGroups());
        boolean[] intersects = {false};
        space.contactTest(destination, event -> {
            var other = event.getObjectA() == destination ? event.getObjectB() : event.getObjectA();
            if (other instanceof ElementRigidBody && other != body && event.getDistance1() < -0.005f) {
                intersects[0] = true;
            }
        });
        return intersects[0];
    }

    private static Iterable<BlockPos> positions(AABB bounds) {
        return BlockPos.betweenClosed(BlockPos.containing(bounds.minX, bounds.minY, bounds.minZ),
                BlockPos.containing(bounds.maxX, bounds.maxY, bounds.maxZ));
    }

    private static boolean clear(MinecraftSpace space, AABB bounds, List<AABB> occupied, Vector3f exit) {
        var cache = space.getChunkCache();
        var destination = bounds.move(exit.x, exit.y, exit.z);
        var swept = bounds.minmax(destination).deflate(0.005);
        for (var pos : positions(swept)) {
            if (!cache.isActive(pos)) {
                return false;
            }
            var data = cache.getBlockData(pos).orElse(null);
            if (data != null) {
                for (var box : data.voxel().toAabbs()) {
                    var worldBox = box.move(pos);
                    if (worldBox.intersects(destination.deflate(0.005))
                            || worldBox.intersects(swept) && !occupied.contains(worldBox)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
