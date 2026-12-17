package dev.lazurite.rayon.impl.bullet.collision.space.generator;

import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.PhysicsCollisionEvent;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.PhysicsSweepTestResult;
import com.jme3.bullet.collision.shapes.ConvexShape;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.TerrainRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;

/** Snapshots nearby vanilla entities on the game thread and drives local one-way Bullet proxies. */
public final class EntityCollisionGenerator {
    private static final int ENTITY_GROUP = PhysicsCollisionObject.COLLISION_GROUP_16;
    private static final int CELL_SIZE = 4;
    private static final double TELEPORT_DISTANCE_SQUARED = 1.6 * 1.6;
    private static final float STATIONARY_FRICTION = 0.85f;
    private static final float STATIONARY_ROLLING_FRICTION = 0.08f;
    private static final float MAX_CONTACT_SPEED = 10f;
    private final Map<Integer, Proxy> proxies = new HashMap<>();
    private final Map<EntityRigidBody, Vector3f> incomingVelocities = new HashMap<>();
    private final Set<EntityRigidBody> carried = new HashSet<>();
    private final List<PhysicsSweepTestResult> carrySweep = new ArrayList<>();

    public Snapshot capture(MinecraftSpace space, List<ElementRigidBody> bodies) {
        var interests = new ArrayList<Interest>();
        var entities = new HashMap<Integer, Nearby>();
        var cells = new HashMap<BlockPos, List<Entity>>();
        var supplier = space.getWorkerThread().getEntitySupplier();
        for (var element : bodies) {
            if (!(element instanceof EntityRigidBody body) || body.isStatic()) {
                continue;
            }
            boolean enabled = !body.getElement().skipVanillaEntityCollisions();
            if (enabled != ((body.getCollideWithGroups() & ENTITY_GROUP) != 0)) {
                interests.add(new Interest(body, enabled));
            }
            if (!enabled) {
                continue;
            }

            var bounds = body.getCurrentMinecraftBoundingBox();
            var velocity = body.isActive() ? body.getLinearVelocity(new Vector3f()) : Vector3f.ZERO;
            var reach = bounds.expandTowards(velocity.x * 0.05, velocity.y * 0.05, velocity.z * 0.05).inflate(0.7);
            var center = bounds.getCenter();
            var cell = new BlockPos(Mth.floor(center.x / CELL_SIZE) * CELL_SIZE,
                    Mth.floor(center.y / CELL_SIZE) * CELL_SIZE, Mth.floor(center.z / CELL_SIZE) * CELL_SIZE);
            var candidates = cells.computeIfAbsent(cell, key -> supplier.getInsideOf(body,
                    new AABB(key.getX(), key.getY(), key.getZ(), key.getX() + CELL_SIZE, key.getY() + CELL_SIZE, key.getZ() + CELL_SIZE).inflate(3)));
            for (var entity : candidates) {
                var box = entity.getBoundingBox();
                if (box.intersects(reach)) {
                    entities.computeIfAbsent(entity.getId(), id -> new Nearby(box, new ArrayList<>())).bodies().add(body);
                }
            }
        }
        return new Snapshot(interests, entities);
    }

    public void prepare(MinecraftSpace space, Snapshot snapshot) {
        for (var entry : snapshot.interests()) {
            if (entry.body().isInWorld()) {
                if (entry.enabled()) {
                    entry.body().addCollideWithGroup(ENTITY_GROUP);
                } else {
                    entry.body().removeCollideWithGroup(ENTITY_GROUP);
                    entry.body().activate();
                }
            }
        }
        var stale = proxies.entrySet().iterator();
        while (stale.hasNext()) {
            var entry = stale.next();
            if (!snapshot.entities().containsKey(entry.getKey())) {
                removeProxy(space, entry.getValue());
                stale.remove();
            }
        }

        snapshot.entities().forEach((id, nearby) -> {
            var target = nearby.bounds();
            var proxy = proxies.get(id);
            if (proxy != null && (!sameSize(proxy.bounds, target)
                    || proxy.bounds.getCenter().distanceToSqr(target.getCenter()) > TELEPORT_DISTANCE_SQUARED)) {
                removeProxy(space, proxy);
                proxy = null;
            }
            if (proxy == null) {
                proxy = new Proxy(target);
                proxies.put(id, proxy);
                space.addCollisionObject(proxy.body);
            }
            proxy.from = Convert.toBullet(proxy.bounds.getCenter());
            proxy.to = Convert.toBullet(target.getCenter());
            var motion = proxy.to.subtract(proxy.from);
            boolean moving = motion.lengthSquared() > 0.000001f;
            if (moving != proxy.moving) {
                // An always-awake kinematic body keeps the native contact island awake.
                // Reinsert stationary proxies as static support so resting items can sleep.
                space.removeCollisionObject(proxy.body);
                proxy.body = new ProxyBody(proxy.shape, proxy, moving, proxy.from);
                space.addCollisionObject(proxy.body);
            }
            proxy.moving = moving;
            proxy.velocity = moving ? motion.divideLocal(space.getAccuracy() * MinecraftSpace.SUBSTEPS) : Vector3f.ZERO;
            if (proxy.moving) {
                var swept = proxy.bounds.minmax(target).inflate(0.035);
                for (var body : nearby.bodies()) {
                    if (!body.isActive() && body.getCurrentMinecraftBoundingBox().intersects(swept)) {
                        body.activate();
                    }
                }
            }
            proxy.bounds = target;
            proxy.nearbyBodies = nearby.bodies();
        });
    }

    private static void removeProxy(MinecraftSpace space, Proxy proxy) {
        double top = proxy.bounds.maxY;
        var support = new AABB(proxy.bounds.minX, top - 0.06, proxy.bounds.minZ,
                proxy.bounds.maxX, top + 0.06, proxy.bounds.maxZ);
        proxy.velocity = Vector3f.ZERO;
        space.removeCollisionObject(proxy.body);
        for (var item : proxy.nearbyBodies) {
            if (item.isInWorld() && !item.isActive() && item.getCurrentMinecraftBoundingBox().intersects(support)) {
                item.activate();
            }
        }
    }

    public void advance(MinecraftSpace space, int substep, int substeps) {
        carried.clear();
        for (var proxy : proxies.values()) {
            if (!proxy.moving) {
                continue;
            }
            var delta = proxy.to.subtract(proxy.from).divideLocal(substeps);
            var previous = proxy.from.add(delta.mult(substep));
            // The kinematic setter updates the contact surface immediately. Carry
            // resting contacts horizontally as well, with a sweep against nearby solids.
            if (delta.x * delta.x + delta.z * delta.z <= 0.0169f) {
                carryRestingBodies(space, proxy, previous, new Vector3f(delta.x, 0, delta.z));
            }
            proxy.body.setPhysicsLocation(previous.addLocal(delta));
        }
    }

    public void captureIncomingVelocities() {
        incomingVelocities.clear();
        for (var proxy : proxies.values()) {
            if (proxy.moving) {
                for (var item : proxy.nearbyBodies) {
                    if (item.isInWorld()) {
                        incomingVelocities.computeIfAbsent(item, body -> body.getLinearVelocity(new Vector3f()));
                    }
                }
            }
        }
    }

    public void contact(PhysicsCollisionEvent event) {
        ProxyBody collider;
        EntityRigidBody receiver;
        float orientation;
        if (event.getObjectA() instanceof EntityRigidBody item && event.getObjectB() instanceof ProxyBody proxy) {
            receiver = item;
            collider = proxy;
            orientation = 1;
        } else if (event.getObjectB() instanceof EntityRigidBody item && event.getObjectA() instanceof ProxyBody proxy) {
            receiver = item;
            collider = proxy;
            orientation = -1;
        } else {
            return;
        }
        var motion = collider.proxy.velocity;
        if (!collider.isInWorld() || !receiver.isInWorld() || receiver.isStatic() || motion == Vector3f.ZERO
                || (receiver.getCollideWithGroups() & ENTITY_GROUP) == 0 || event.getDistance1() > 0.01f) {
            return;
        }
        var normal = event.getNormalWorldOnB(new Vector3f()).multLocal(orientation);
        if (Math.abs(normal.y) > 0.55f) {
            return;
        }
        normal.y = 0;
        normal = normal.normalize();
        float approach = motion.dot(normal);
        if (approach <= 0.1f) {
            return;
        }
        var incoming = incomingVelocities.get(receiver);
        if (incoming == null) {
            return;
        }
        // Correct the solver's normal response toward the measured contact speed.
        // Limit any reduction to the native impulse at this contact point.
        float mass = receiver.getMass();
        float target = Math.max(incoming.dot(normal), Math.min(MAX_CONTACT_SPEED, approach * 1.4f));
        float delta = target - receiver.getLinearVelocity(new Vector3f()).dot(normal);
        delta = Mth.clamp(delta, -event.getAppliedImpulse() / mass, MAX_CONTACT_SPEED);
        if (Math.abs(delta) > 0.02f) {
            receiver.applyCentralImpulse(normal.multLocal(mass * delta));
            receiver.activate();
        }
    }

    private void carryRestingBodies(MinecraftSpace space, Proxy proxy, Vector3f previous, Vector3f motion) {
        if (motion.lengthSquared() < 0.0000001f) {
            return;
        }
        double top = previous.y + proxy.bounds.getYsize() * 0.5;
        for (var body : proxy.nearbyBodies) {
            if (!body.isInWorld() || carried.contains(body) || !(body.getCollisionShape() instanceof ConvexShape shape)) {
                continue;
            }
            var location = body.getPhysicsLocation(new Vector3f());
            if (Math.abs(location.x - previous.x) > proxy.bounds.getXsize() * 0.5
                    || Math.abs(location.z - previous.z) > proxy.bounds.getZsize() * 0.5) {
                continue;
            }
            var bounds = body.boundingBox(new BoundingBox());
            double bottom = bounds.getMin(new Vector3f()).y;
            // Bullet can settle up to a few centimeters into a moving contact manifold.
            if (bottom < top - 0.06 || bottom > top + 0.045
                    || body.getLinearVelocity(new Vector3f()).lengthSquared() > 4) {
                continue;
            }

            var rotation = body.getPhysicsRotation(new Quaternion());
            var destination = location.add(motion);
            carrySweep.clear();
            space.sweepTest(shape, new Transform(location, rotation), new Transform(destination, rotation), carrySweep, 0);
            boolean blocked = false;
            for (var hit : carrySweep) {
                var obstacle = hit.getCollisionObject();
                if (obstacle != body && (obstacle instanceof TerrainRigidBody || obstacle instanceof ElementRigidBody)
                        && hit.getHitNormalLocal(new Vector3f()).dot(motion) < -0.0001f) {
                    blocked = true;
                    break;
                }
            }
            if (!blocked) {
                body.setPhysicsLocation(destination);
                carried.add(body);
            }
        }
    }

    private static boolean sameSize(AABB first, AABB second) {
        return Math.abs(first.getXsize() - second.getXsize()) < 0.0001
                && Math.abs(first.getYsize() - second.getYsize()) < 0.0001
                && Math.abs(first.getZsize() - second.getZsize()) < 0.0001;
    }

    public record Snapshot(List<Interest> interests, Map<Integer, Nearby> entities) {}
    public record Interest(EntityRigidBody body, boolean enabled) {}
    public record Nearby(AABB bounds, List<EntityRigidBody> bodies) {}

    private static final class ProxyBody extends PhysicsRigidBody {
        private final Proxy proxy;

        private ProxyBody(BoxCollisionShape shape, Proxy proxy, boolean moving, Vector3f position) {
            super(shape, moving ? 1 : 0);
            this.proxy = proxy;
            if (moving) {
                setKinematic(true);
                setEnableSleep(false);
            }
            // Swept carry supplies traction on a moving top.
            setFriction(moving ? 0 : STATIONARY_FRICTION);
            setRollingFriction(moving ? 0 : STATIONARY_ROLLING_FRICTION);
            setRestitution(0);
            setCollisionGroup(ENTITY_GROUP);
            // Libbulletjme uses the union of the masks. Only opting-in item bodies list this group.
            setCollideWithGroups(PhysicsCollisionObject.COLLISION_GROUP_NONE);
            setPhysicsLocation(position);
        }
    }

    private static final class Proxy {
        private final BoxCollisionShape shape;
        private ProxyBody body;
        private AABB bounds;
        private Vector3f from;
        private Vector3f to;
        private Vector3f velocity = Vector3f.ZERO;
        private boolean moving;
        private List<EntityRigidBody> nearbyBodies = List.of();

        private Proxy(AABB bounds) {
            this.bounds = bounds;
            shape = new BoxCollisionShape(Convert.toBullet(bounds).getExtent(new Vector3f()));
            shape.setMargin(0.006f);
            body = new ProxyBody(shape, this, false, Convert.toBullet(bounds.getCenter()));
        }
    }
}
