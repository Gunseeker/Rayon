package dev.lazurite.rayon.impl.bullet.collision.space.generator;

import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import com.jme3.math.Quaternion;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Snapshots the moving part of a piston on the game thread and advances it in Bullet. */
public final class PistonCollisionGenerator {
    private final Set<BlockPos> knownPistons = new HashSet<>();
    private final Map<BlockPos, Surface> surfaces = new HashMap<>();
    private final Map<ElementRigidBody, Stop> stopping = new HashMap<>();

    public void observe(BlockPos position) {
        knownPistons.add(position.immutable());
    }

    public List<Motion> capture(Level level, List<ElementRigidBody> bodies) {
        var motions = new ArrayList<Motion>();
        var known = knownPistons.iterator();
        while (known.hasNext()) {
            var pos = known.next();
            if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(Blocks.MOVING_PISTON)) {
                known.remove();
                continue;
            }
            if (!(level.getBlockEntity(pos) instanceof PistonMovingBlockEntity piston)) {
                continue;
            }
            var state = movingState(piston);
            var shape = state.getCollisionShape(level, pos);
            if (shape.isEmpty()) {
                continue;
            }
            var from = position(piston, pos, 0);
            var to = position(piston, pos, 1);
            var local = shape.bounds().move(-0.5, -0.5, -0.5);
            var swept = local.move(from.x, from.y, from.z).minmax(local.move(to.x, to.y, to.z)).inflate(0.25);
            var nearby = bodies.stream().filter(body -> !body.isStatic() && body.terrainLoadingEnabled()
                    && body.getCurrentMinecraftBoundingBox().intersects(swept)).toList();
            if (!nearby.isEmpty()) {
                motions.add(new Motion(pos, state, shape, from, to, nearby, piston.getProgress(1) >= 1));
            }
        }
        return motions;
    }

    public Vector3f getRenderOffset(Level level, ElementRigidBody body, Vector3f location,
                                    Quaternion rotation, float partialTick) {
        if (knownPistons.isEmpty()) {
            return Vector3f.ZERO;
        }
        var bounds = Convert.toMinecraft(body.getCollisionShape().boundingBox(location, rotation, new BoundingBox()));
        var correction = new Vector3f();
        // A render frame can see vanilla's next animation interval before the worker has published it.
        var search = bounds.inflate(1.05);
        var first = BlockPos.containing(search.minX, search.minY, search.minZ);
        var last = BlockPos.containing(search.maxX, search.maxY, search.maxZ);
        for (var pos : BlockPos.betweenClosed(first, last)) {
            if (!knownPistons.contains(pos) || !(level.getBlockEntity(pos) instanceof PistonMovingBlockEntity piston)
                    || !piston.isExtending() || piston.getMovedState().is(Blocks.SLIME_BLOCK)) {
                continue;
            }
            var facing = piston.getDirection();
            var direction = new Vector3f(facing.getStepX(), facing.getStepY(), facing.getStepZ());
            var shape = movingState(piston).getCollisionShape(level, pos);
            double near = -front(bounds, direction.negate());
            for (var box : shape.toAabbs()) {
                var firstFace = box.move(pos).move(-direction.x, -direction.y, -direction.z);
                var face = box.move(pos).move(piston.getXOff(partialTick), piston.getYOff(partialTick), piston.getZOff(partialTick));
                if (face.minmax(firstFace).inflate(0.025).intersects(bounds) && near >= front(firstFace, direction) - 0.11) {
                    float gap = (float) (front(face, direction) - near);
                    if (gap > 0 && gap < 1.12f) {
                        correction.addLocal(direction.mult(Math.max(0, gap - correction.dot(direction))));
                    }
                }
            }
        }
        return correction;
    }

    private static BlockState movingState(PistonMovingBlockEntity piston) {
        if (!piston.isSourcePiston()) {
            return piston.getMovedState();
        }
        return Blocks.PISTON_HEAD.defaultBlockState().setValue(PistonHeadBlock.FACING, piston.getDirection())
                .setValue(PistonHeadBlock.SHORT, piston.isExtending() != (1 - piston.getProgress(1) < 0.25f));
    }

    private static Vector3f position(PistonMovingBlockEntity piston, BlockPos pos, float renderTick) {
        return new Vector3f(pos.getX() + 0.5f + piston.getXOff(renderTick), pos.getY() + 0.5f + piston.getYOff(renderTick),
                pos.getZ() + 0.5f + piston.getZOff(renderTick));
    }

    public void prepare(MinecraftSpace space, List<Motion> motions) {
        var seen = new HashSet<BlockPos>();
        for (var motion : motions) {
            seen.add(motion.position());
            var surface = surfaces.get(motion.position());
            if (surface == null || surface.state != motion.state() || surface.shape != motion.shape()) {
                if (surface != null) {
                    space.removeCollisionObject(surface);
                }
                surface = new Surface(motion);
                surfaces.put(motion.position(), surface);
                space.addCollisionObject(surface);
            }
            surface.motion = motion;
            if (motion.to().subtract(motion.from()).lengthSquared() > 0.000001f) {
                motion.nearby().forEach(ElementRigidBody::activate);
            }
        }
        var stale = surfaces.entrySet().iterator();
        while (stale.hasNext()) {
            var entry = stale.next();
            if (!seen.contains(entry.getKey())) {
                var surface = entry.getValue();
                space.removeCollisionObject(surface);
                if (surface.release != null) {
                    surface.driven.forEach(item -> stopItem(item, surface.release));
                }
                surface.motion.nearby().forEach(ElementRigidBody::activate);
                stale.remove();
            }
        }
    }

    public void advance(int step, int substeps, float seconds) {
        stopping.clear();
        for (var surface : surfaces.values()) {
            var motion = surface.motion;
            var translation = motion.to().subtract(motion.from()).divideLocal(substeps);
            var previous = motion.from().add(translation.mult(step));
            if (translation.lengthSquared() > 0.000001f) {
                var direction = translation.normalize();
                float speed = translation.length() / seconds;
                pushAlongFace(surface, previous, translation, direction, seconds, speed);
                boolean slime = surface.state.is(Blocks.SLIME_BLOCK);
                surface.release = new Stop(direction, slime ? Math.min(20, 1.55f * speed) : 0.18f * speed,
                        slime ? Math.min(20, 1.55f * speed) + 1 : 1.24f * speed, slime);
            }
            if (step == substeps - 1 && motion.finishing() && surface.release != null) {
                for (var item : surface.driven) {
                    stopping.put(item, surface.release);
                }
                surface.driven.clear();
            }
            surface.setPhysicsLocation(previous.addLocal(translation));
        }
    }

    private void pushAlongFace(Surface surface, Vector3f previous, Vector3f translation, Vector3f direction,
                               float seconds, float pistonSpeed) {
        boolean slime = surface.state.is(Blocks.SLIME_BLOCK);
        var next = previous.add(translation);
        for (var item : surface.motion.nearby()) {
            if (!item.isInWorld() || item.isStatic()) {
                continue;
            }
            var bounds = Convert.toMinecraft(item.boundingBox(new BoundingBox()));
            double near = -front(bounds, direction.negate());
            float advance = 0;
            for (var part : surface.parts) {
                var before = part.move(previous.x, previous.y, previous.z);
                var after = part.move(next.x, next.y, next.z);
                if (before.minmax(after).inflate(0.012).intersects(bounds) && near >= front(before, direction) - 0.18) {
                    advance = Math.max(advance, (float) (front(after, direction) - near + 0.012));
                }
            }
            if (advance <= 0) {
                continue;
            }
            float speed = item.getLinearVelocity(new Vector3f()).dot(direction);
            float required = Math.min(pistonSpeed, advance / seconds);
            float time = item.getTimeScale();
            float target = slime ? Math.min(20, Math.max(required, 1.55f * pistonSpeed * time)) : required;
            if (target > speed) {
                item.applyCentralImpulse(direction.mult(item.getMass() * (target - speed)));
                item.activate();
            }
            if (!slime && speed <= pistonSpeed * 1.24f || slime && time != 1 && speed <= 1.55f * pistonSpeed) {
                surface.driven.add(item);
            }
        }
    }

    private static double front(AABB box, Vector3f direction) {
        return (direction.x >= 0 ? box.maxX : box.minX) * direction.x
                + (direction.y >= 0 ? box.maxY : box.minY) * direction.y
                + (direction.z >= 0 ? box.maxZ : box.minZ) * direction.z;
    }

    public void finishStep() {
        stopping.forEach(PistonCollisionGenerator::stopItem);
    }

    private static void stopItem(ElementRigidBody item, Stop stop) {
        if (!item.isInWorld() || item.isStatic()) {
            return;
        }
        float speed = item.getLinearVelocity(new Vector3f()).dot(stop.direction());
        // Preserve impulses that already exceed the drive speed.
        if (speed < stop.maxDrivenSpeed() && (stop.slime() ? speed > 0 : speed > stop.releaseSpeed())) {
            item.applyCentralImpulse(stop.direction().mult((stop.releaseSpeed() * item.getTimeScale() - speed) * item.getMass()));
        }
    }

    private record Stop(Vector3f direction, float releaseSpeed, float maxDrivenSpeed, boolean slime) {}

    public record Motion(BlockPos position, BlockState state, VoxelShape shape, Vector3f from, Vector3f to,
                         List<ElementRigidBody> nearby, boolean finishing) {}

    private static final class Surface extends PhysicsRigidBody {
        private final BlockState state;
        private final VoxelShape shape;
        private final List<AABB> parts;
        private final Set<ElementRigidBody> driven = new HashSet<>();
        private Motion motion;
        private Stop release;

        private Surface(Motion motion) {
            super(new MinecraftShape.TerrainBoxes(motion.shape()), 1);
            state = motion.state();
            shape = motion.shape();
            parts = shape.toAabbs().stream().map(part -> part.move(-0.5, -0.5, -0.5)).toList();
            setKinematic(true);
            setEnableSleep(false);
            setFriction(0.65f);
            setRestitution(0);
            setPhysicsLocation(motion.from());
        }
    }
}
