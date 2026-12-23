package dev.lazurite.rayon.impl.bullet.collision.space.generator;

import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.PhysicsCollisionEvent;
import com.jme3.bullet.collision.ManifoldPoints;
import dev.lazurite.rayon.api.event.collision.VanillaImpactEvents;
import net.minecraft.world.phys.Vec3;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.PhysicsSweepTestResult;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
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
    private static final float MAX_CONTACT_SPEED_GAIN = 28f;
    private static final float SUPPORT_ACCELERATION = 16f;
    private final Map<Integer, Proxy> proxies = new HashMap<>();
    private final Map<EntityRigidBody, Vector3f> incomingVelocities = new HashMap<>();
    private final Set<EntityRigidBody> supportedThisStep = new HashSet<>();
    private final List<PhysicsSweepTestResult> sweptContacts = new ArrayList<>();
    private float substepSeconds;
    private final Vector3f impactNormal = new Vector3f();
    private final Vector3f impactVelocity = new Vector3f();

    public Snapshot capture(MinecraftSpace space, List<ElementRigidBody> bodies) {
        var interests = new ArrayList<Interest>();
        var entities = new HashMap<Integer, Nearby>();
        var cells = new HashMap<BlockPos, List<Entity>>();
        var supplier = space.getWorkerThread().getEntitySupplier();
        var velocity = new Vector3f();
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
            var center = bounds.getCenter();
            var cell = new BlockPos(Mth.floor(center.x / CELL_SIZE) * CELL_SIZE,
                    Mth.floor(center.y / CELL_SIZE) * CELL_SIZE, Mth.floor(center.z / CELL_SIZE) * CELL_SIZE);
            var candidates = cells.computeIfAbsent(cell, key -> supplier.getInsideOf(body,
                    new AABB(key.getX(), key.getY(), key.getZ(), key.getX() + CELL_SIZE, key.getY() + CELL_SIZE, key.getZ() + CELL_SIZE).inflate(3)));
            if (candidates.isEmpty()) {
                continue;
            }
            if (body.isActive()) body.getLinearVelocity(velocity); else velocity.zero();
            var reach = bounds.expandTowards(velocity.x * 0.05, velocity.y * 0.05, velocity.z * 0.05).inflate(1.55);
            for (var entity : candidates) {
                var box = entity.getBoundingBox();
                if (box.intersects(reach)) {
                    entities.computeIfAbsent(entity.getId(), id -> new Nearby(box, new ArrayList<>())).bodies().add(body);
                }
            }
        }
        return new Snapshot(interests, entities, space.getLevel().getGameTime());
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
                proxy = new Proxy(id, target);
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
            long elapsed = Math.max(1, snapshot.tick() - proxy.tick);
            proxy.velocity = moving ? motion.divideLocal(0.05f * elapsed) : Vector3f.ZERO;
            proxy.tick = snapshot.tick();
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
        supportedThisStep.clear();
        substepSeconds = space.getAccuracy();
        for (var proxy : proxies.values()) {
            if (!proxy.moving) {
                continue;
            }
            var delta = proxy.to.subtract(proxy.from).divideLocal(substeps);
            var previous = proxy.from.add(delta.mult(substep));
            var next = previous.add(delta);
            if (delta.lengthSquared() > 0.04f) {
                sweepFastSideContacts(space, proxy, previous, next);
            }
            carryContacts(proxy, previous, delta.mult(1f / substepSeconds));
            proxy.body.setPhysicsLocation(next);
        }
    }

    private void sweepFastSideContacts(MinecraftSpace space, Proxy proxy, Vector3f previous, Vector3f next) {
        sweptContacts.clear();
        space.sweepTest(proxy.shape, new Transform(previous, Quaternion.IDENTITY), new Transform(next, Quaternion.IDENTITY),
                sweptContacts, 0);
        for (var hit : sweptContacts) {
            if (!(hit.getCollisionObject() instanceof EntityRigidBody body) || body.isStatic()
                    || (body.getCollideWithGroups() & ENTITY_GROUP) == 0) {
                continue;
            }
            var normal = hit.getHitNormalLocal(new Vector3f()).negateLocal();
            if (Math.abs(normal.y) > 0.55f) {
                continue;
            }
            normal.y = 0;
            normal = normal.normalize();
            float approach = proxy.velocity.dot(normal);
            float oldSpeed = body.getLinearVelocity(new Vector3f()).dot(normal);
            if (approach > 0.1f && approach > oldSpeed) {
                body.applyCentralImpulse(normal.multLocal(body.getMass() * contactGain(proxy, body, approach - oldSpeed)));
                body.activate();
            }
        }
    }

    public void captureIncomingVelocities() {
        incomingVelocities.clear();
        for (var proxy : proxies.values()) {
            for (var item : proxy.nearbyBodies) {
                if (item.isInWorld() && (proxy.moving || item.getElement().reportsVanillaEntityImpacts())) {
                    incomingVelocities.computeIfAbsent(item, body -> body.getLinearVelocity(new Vector3f()));
                }
            }
        }
    }

    public void impactStarted(PhysicsCollisionObject first, PhysicsCollisionObject second, long point) {
        if (first instanceof EntityRigidBody body && second instanceof ProxyBody proxy) {
            reportImpact(body, proxy.proxy, point, -1);
        } else if (second instanceof EntityRigidBody body && first instanceof ProxyBody proxy) {
            reportImpact(body, proxy.proxy, point, 1);
        }
    }

    private void reportImpact(EntityRigidBody body, Proxy target, long point, int sign) {
        if (!body.getElement().reportsVanillaEntityImpacts() || ManifoldPoints.getDistance1(point) > 0.04f) return;
        ManifoldPoints.getNormalWorldOnB(point, impactNormal);
        impactNormal.multLocal(sign);
        var incoming = incomingVelocities.get(body);
        if (incoming == null) body.getLinearVelocity(impactVelocity);
        else impactVelocity.set(incoming);
        float speed = impactVelocity.subtractLocal(target.velocity).dot(impactNormal);
        if (speed > 2) {
            VanillaImpactEvents.fire(body, target.id, new Vec3(impactNormal.x, impactNormal.y, impactNormal.z),
                    speed, target.effectiveMass);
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
        float oldSpeed = incoming.dot(normal);
        float target = oldSpeed + contactGain(collider.proxy, receiver, approach - oldSpeed);
        float delta = target - receiver.getLinearVelocity(new Vector3f()).dot(normal);
        delta = Mth.clamp(delta, -event.getAppliedImpulse() / mass, MAX_CONTACT_SPEED_GAIN);
        if (Math.abs(delta) > 0.02f) {
            receiver.applyCentralImpulse(normal.multLocal(mass * delta));
            receiver.activate();
        }
    }

    private static float contactGain(Proxy proxy, EntityRigidBody item, float closingSpeed) {
        float restitution = 0.85f * item.getRestitution();
        float gain = Math.max(0, closingSpeed) * (1 + restitution) * proxy.effectiveMass / (proxy.effectiveMass + item.getMass());
        return Math.min(gain, MAX_CONTACT_SPEED_GAIN);
    }

    private void carryContacts(Proxy proxy, Vector3f previous, Vector3f surfaceVelocity) {
        double top = previous.y + proxy.bounds.getYsize() * 0.5;
        double halfX = proxy.bounds.getXsize() * 0.5;
        double halfZ = proxy.bounds.getZsize() * 0.5;
        for (var item : proxy.nearbyBodies) {
            if (!item.isInWorld() || (item.getCollideWithGroups() & ENTITY_GROUP) == 0 || supportedThisStep.contains(item)) {
                continue;
            }
            var bounds = item.boundingBox(new BoundingBox());
            var center = bounds.getCenter(new Vector3f());
            double gap = center.y - bounds.getYExtent() - top;
            if (gap < -0.085 || gap > 0.04
                    || Math.abs(center.x - previous.x) > halfX || Math.abs(center.z - previous.z) > halfZ) {
                continue;
            }
            var velocity = item.getLinearVelocity(new Vector3f());
            if (Math.abs(velocity.y - proxy.velocity.y) > 0.95f) {
                continue;
            }
            var tangent = new Vector3f(surfaceVelocity.x - velocity.x, 0, surfaceVelocity.z - velocity.z);
            float slip = tangent.length();
            if (slip > 0.005f) {
                // The support window covers Bullet's small contact penetration and
                // gaps between manifolds. Only a bounded impulse acts on the item.
                float traction = Math.min(SUPPORT_ACCELERATION * substepSeconds, slip * 0.8f);
                item.applyCentralImpulse(tangent.multLocal(traction * item.getMass() / slip));
                supportedThisStep.add(item);
            }
        }
    }

    private static boolean sameSize(AABB first, AABB second) {
        return Math.abs(first.getXsize() - second.getXsize()) < 0.0001
                && Math.abs(first.getYsize() - second.getYsize()) < 0.0001
                && Math.abs(first.getZsize() - second.getZsize()) < 0.0001;
    }

    public record Snapshot(List<Interest> interests, Map<Integer, Nearby> entities, long tick) {}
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
            // Measured tangential traction supplies friction on moving tops.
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
        private final int id;
        private final BoxCollisionShape shape;
        private final float effectiveMass;
        private long tick;
        private ProxyBody body;
        private AABB bounds;
        private Vector3f from;
        private Vector3f to;
        private Vector3f velocity = Vector3f.ZERO;
        private boolean moving;
        private List<EntityRigidBody> nearbyBodies = List.of();

        private Proxy(int id, AABB bounds) {
            this.id = id;
            this.bounds = bounds;
            effectiveMass = (float) Mth.clamp(12 + 45 * bounds.getXsize() * bounds.getYsize() * bounds.getZsize(), 12, 350);
            shape = new BoxCollisionShape(Convert.toBullet(bounds).getExtent(new Vector3f()));
            shape.setMargin(0.006f);
            body = new ProxyBody(shape, this, false, Convert.toBullet(bounds.getCenter()));
        }
    }
}
