package dev.lazurite.rayon.impl.bullet.collision.space;

import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.PhysicsCollisionEvent;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.PhysicsCollisionListener;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsGhostObject;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.api.event.collision.ElementCollisionEvents;
import dev.lazurite.rayon.api.event.collision.TerrainImpactEvents;
import net.minecraft.core.Direction;
import dev.lazurite.rayon.api.event.collision.PhysicsSpaceEvents;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.TerrainRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.cache.ChunkCache;
import dev.lazurite.rayon.impl.bullet.collision.space.cache.ShapeCache;
import dev.lazurite.rayon.impl.bullet.collision.space.generator.EntityCollisionGenerator;
import dev.lazurite.rayon.impl.bullet.collision.space.generator.PistonCollisionGenerator;
import dev.lazurite.rayon.impl.bullet.collision.space.generator.BlockRecovery;
import dev.lazurite.rayon.impl.bullet.collision.space.generator.TerrainGenerator;
import dev.lazurite.rayon.impl.bullet.collision.space.storage.SpaceStorage;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import dev.lazurite.rayon.impl.bullet.thread.PhysicsThread;
import dev.lazurite.rayon.impl.model.ModelPatterns;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** The per-level Bullet simulation. Game-thread input is refreshed before worker substeps. */
public class MinecraftSpace extends PhysicsSpace implements PhysicsCollisionListener {
    public static final int SUBSTEPS = 3;
    private static final float SUPPORT_TOLERANCE = 0.025f;
    private final Map<BlockPos, TerrainRigidBody> terrainMap = new ConcurrentHashMap<>();
    private final Map<Entity, EntityRigidBody> entities = new IdentityHashMap<>();
    private final Set<Entity> pendingEntities = Collections.newSetFromMap(new IdentityHashMap<>());
    private final PhysicsThread thread;
    private final Level level;
    private final ChunkCache chunkCache;
    private final ShapeCache shapeCache = new ShapeCache();
    private final ModelPatterns modelPatterns = new ModelPatterns();
    private Set<BlockPos> previousBlockUpdates = new HashSet<>();
    private final Set<SectionPos> changedSections = new HashSet<>();
    private final BlockRecovery blockRecovery = new BlockRecovery();
    private final EntityCollisionGenerator entityCollisions = new EntityCollisionGenerator();
    private final PistonCollisionGenerator pistonCollisions = new PistonCollisionGenerator();
    private final List<PhysicsCollisionListener> ongoingListeners = new ArrayList<>();
    private final Vector3f contactVelocity = new Vector3f();
    private final Vector3f secondContactVelocity = new Vector3f();
    private final Vector3f contactNormal = new Vector3f();
    private volatile boolean reportOngoingCollisions;
    private PhysicsGhostObject supportProbe;
    private volatile boolean stepping;
    private volatile boolean closed;

    @Nullable
    public static MinecraftSpace get(Level level) {
        return ((SpaceStorage) level).getSpace();
    }

    public static Optional<MinecraftSpace> getOptional(Level level) {
        return Optional.ofNullable(get(level));
    }

    public static void attach(PhysicsThread thread, Level level) {
        if (get(level) == null) {
            var space = new MinecraftSpace(thread, level);
            ((SpaceStorage) level).setSpace(space);
            PhysicsSpaceEvents.INIT.dispatch(listener -> listener.onInit(space));
        }
    }

    public static void detach(Level level) {
        var space = get(level);
        if (space != null) {
            ((SpaceStorage) level).setSpace(null);
            space.close();
        }
    }

    public MinecraftSpace(PhysicsThread thread, Level level) {
        super(BroadphaseType.DBVT);
        this.thread = thread;
        this.level = level;
        this.chunkCache = ChunkCache.create(this);
        setGravity(new Vector3f(0, -9.807f, 0));
        addCollisionListener(this);
        setAccuracy(1f / 60f);
    }

    /** The join event can occur before the loader inserts the entity into the level. */
    public void addEntity(Entity entity) {
        if (!closed && entity instanceof EntityPhysicsElement) {
            pendingEntities.add(entity);
        }
    }

    private void addJoinedEntities() {
        for (var entity : pendingEntities) {
            addJoinedEntity(entity);
        }
        pendingEntities.clear();
    }

    private void addJoinedEntity(Entity entity) {
        if (closed || entity.isRemoved() || level.getEntity(entity.getId()) != entity || !EntityPhysicsElement.is(entity)) {
            return;
        }
        var body = EntityPhysicsElement.get(entity).getRigidBody();
        if (body.getSpace() != this || entities.putIfAbsent(entity, body) != null) {
            return;
        }
        var position = Convert.toBullet(entity.position());
        thread.execute(() -> {
            if (!closed && !entity.isRemoved()) {
                body.setPhysicsLocation(position);
                addCollisionObject(body);
            }
        });
    }

    /** Orders a tracking snapshot after creation even if both arrive before the next client tick. */
    public void updateEntityBody(EntityRigidBody body, Consumer<EntityRigidBody> update) {
        var entity = body.getElement().cast();
        if (pendingEntities.remove(entity)) {
            addJoinedEntity(entity);
        }
        if (!closed && entities.get(entity) == body) {
            thread.execute(() -> {
                if (!closed && body.isInWorld() && !entity.isRemoved()) {
                    update.accept(body);
                }
            });
        }
    }

    public void removeEntity(Entity entity) {
        pendingEntities.remove(entity);
        var body = entities.remove(entity);
        if (body != null && !closed) {
            thread.execute(() -> removeCollisionObject(body));
        }
    }

    private void close() {
        closed = true;
        pendingEntities.clear();
        entities.clear();
        modelPatterns.clear();
        if (thread.running && thread.throwable == null) {
            thread.execute(() -> {
                for (var body : List.copyOf(getRigidBodyList())) {
                    removeCollisionObject(body);
                }
                terrainMap.clear();
                destroy();
            });
        }
    }

    public boolean isClosed() {
        return closed;
    }

    public void step() {
        step(() -> {});
    }

    public void step(Runnable useCurrentFrame) {
        if (closed || stepping) {
            return;
        }

        addJoinedEntities();
        if (isEmpty()) {
            return;
        }

        var updates = previousBlockUpdates;
        Set<ElementRigidBody> recoveryBodies = updates.isEmpty() ? Set.of() : new HashSet<>();
        var bodies = getRigidBodiesByClass(ElementRigidBody.class);
        for (var rigidBody : bodies) {
            rigidBody.updateFrame();
            if (!rigidBody.terrainLoadingEnabled()) {
                continue;
            }
            for (var section : changedSections) {
                if (rigidBody.isNear(section)) {
                    rigidBody.activate();
                    if (BlockPos.betweenClosedStream(rigidBody.getCurrentMinecraftBoundingBox().inflate(0.02))
                            .anyMatch(updates::contains)) {
                        recoveryBodies.add(rigidBody);
                    }
                    break;
                }
            }
        }
        previousBlockUpdates = new HashSet<>();
        changedSections.clear();
        chunkCache.refreshAll(recoveryBodies);
        var entitySnapshot = entityCollisions.capture(this, bodies);
        var pistonSnapshot = pistonCollisions.capture(level, bodies);
        useCurrentFrame.run();
        stepping = true;
        thread.execute(() -> {
            try {
                if (!closed) {
                    TerrainGenerator.step(this);
                    blockRecovery.resolve(this, updates, recoveryBodies);
                    entityCollisions.prepare(this, entitySnapshot);
                    pistonCollisions.prepare(this, pistonSnapshot);
                }
                boolean dynamicRestitution = bodies.stream().anyMatch(body -> body.isActive() && body.managesContactRestitution());
                for (int index = 0; index < SUBSTEPS && !closed; index++) {
                    entityCollisions.advance(this, index, SUBSTEPS);
                    pistonCollisions.advance(index, SUBSTEPS, getAccuracy());
                    distributeEvents();
                    PhysicsSpaceEvents.STEP.dispatch(listener -> listener.onStep(this));
                    entityCollisions.captureIncomingVelocities();
                    if (dynamicRestitution) {
                        update(getAccuracy(), maxSubSteps(), false, true, true);
                    } else {
                        update(getAccuracy());
                    }
                    pistonCollisions.finishStep();
                }
            } finally {
                stepping = false;
            }
        });
    }

    @Override
    public void addCollisionObject(PhysicsCollisionObject object) {
        if (closed || object.isInWorld()) {
            return;
        }
        if (object instanceof ElementRigidBody body) {
            body.activate();
            var location = body.getPhysicsLocation(new Vector3f());
            var rotation = body.getPhysicsRotation(new Quaternion());
            body.getFrame().set(location, location, rotation, rotation);
            body.updateBoundingBox();
        } else if (object instanceof TerrainRigidBody terrain) {
            terrainMap.put(terrain.getBlockPos(), terrain);
        }
        super.addCollisionObject(object);
        if (object instanceof ElementRigidBody body) {
            if (body.getTimeScale() != 1) body.refreshLocalGravity();
            PhysicsSpaceEvents.ELEMENT_ADDED.dispatch(listener -> listener.onElementAdded(this, body));
        }
    }

    @Override
    public void removeCollisionObject(PhysicsCollisionObject object) {
        if (!object.isInWorld()) {
            return;
        }
        var supported = !closed && object instanceof ElementRigidBody body ? findSleepingBodiesAbove(body) : Set.<ElementRigidBody>of();
        super.removeCollisionObject(object);
        for (var body : supported) {
            body.activate();
        }
        if (object instanceof ElementRigidBody body) {
            PhysicsSpaceEvents.ELEMENT_REMOVED.dispatch(listener -> listener.onElementRemoved(this, body));
        } else if (object instanceof TerrainRigidBody terrain) {
            terrainMap.remove(terrain.getBlockPos(), terrain);
        }
    }

    private Set<ElementRigidBody> findSleepingBodiesAbove(ElementRigidBody removed) {
        if (supportProbe == null) {
            // A temporary contact query uses the broadphase without adding another body to the world.
            var shape = new BoxCollisionShape(new Vector3f(1, 1, 1));
            shape.setMargin(0.001f);
            supportProbe = new PhysicsGhostObject(shape);
        }

        var bounds = removed.boundingBox(new BoundingBox());
        var center = bounds.getCenter(new Vector3f());
        float halfHeight = bounds.getYExtent() * 0.5f;
        supportProbe.getCollisionShape().setScale(new Vector3f(bounds.getXExtent() + SUPPORT_TOLERANCE,
                halfHeight + SUPPORT_TOLERANCE, bounds.getZExtent() + SUPPORT_TOLERANCE));
        supportProbe.setPhysicsLocation(new Vector3f(center.x, center.y + halfHeight, center.z));
        supportProbe.setCollisionGroup(removed.getCollisionGroup());
        supportProbe.setCollideWithGroups(removed.getCollideWithGroups());

        var supported = new HashSet<ElementRigidBody>();
        var position = new Vector3f();
        contactTest(supportProbe, event -> {
            var other = event.getObjectA() == supportProbe ? event.getObjectB() : event.getObjectA();
            if (other instanceof ElementRigidBody body && body != removed && !body.isStatic() && !body.isActive()
                    && body.getPhysicsLocation(position).y > center.y) {
                supported.add(body);
            }
        });
        return supported;
    }

    public boolean isServer() {
        return !level.isClientSide();
    }

    public boolean isStepping() {
        return stepping;
    }

    /** Align a rendered drop with the same piston progress used by Minecraft's block renderer. */
    public Vector3f getPistonRenderOffset(ElementRigidBody body, Vector3f location, Quaternion rotation, float partialTick) {
        return pistonCollisions.getRenderOffset(level, body, location, rotation, partialTick);
    }

    public void observeMovingPiston(BlockPos blockPos) {
        pistonCollisions.observe(blockPos);
    }

    public void doBlockUpdate(BlockPos blockPos) {
        if (level.getBlockState(blockPos).is(net.minecraft.world.level.block.Blocks.MOVING_PISTON)) {
            observeMovingPiston(blockPos);
        }
        previousBlockUpdates.add(blockPos.immutable());
        changedSections.add(SectionPos.of(blockPos));
    }

    public void wakeNearbyElementRigidBodies(BlockPos blockPos) {
        for (var body : getRigidBodiesByClass(ElementRigidBody.class)) {
            if (body.terrainLoadingEnabled() && body.isNear(blockPos)) {
                body.activate();
            }
        }
    }

    /** Removes stale colliders during the physics worker's terrain refresh. */
    public void pruneTerrain() {
        for (var pos : terrainMap.keySet()) {
            if (!chunkCache.retainsTerrain(pos)) removeTerrainObjectAt(pos);
        }
    }

    public Map<BlockPos, TerrainRigidBody> getTerrainMap() {
        return new HashMap<>(terrainMap);
    }

    public Optional<TerrainRigidBody> getTerrainObjectAt(BlockPos blockPos) {
        return Optional.ofNullable(terrainMap.get(blockPos));
    }

    public void removeTerrainObjectAt(BlockPos blockPos) {
        var removed = terrainMap.remove(blockPos);
        if (removed != null) {
            removeCollisionObject(removed);
        }
    }

    public <T> List<T> getRigidBodiesByClass(Class<T> type) {
        var matches = new ArrayList<T>();
        for (var body : getRigidBodyList()) {
            if (type.isInstance(body)) {
                matches.add(type.cast(body));
            }
        }
        return matches;
    }

    public PhysicsThread getWorkerThread() {
        return thread;
    }

    public Level getLevel() {
        return level;
    }

    public ChunkCache getChunkCache() {
        return chunkCache;
    }

    public ShapeCache getShapeCache() {
        return shapeCache;
    }

    public ModelPatterns getModelPatterns() {
        return modelPatterns;
    }

    @Override
    public void onContactStarted(long manifold) {
        var first = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(manifold));
        var second = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(manifold));
        int points = PersistentManifolds.countPoints(manifold);
        for (int i = 0; i < points; i++) {
            long point = PersistentManifolds.getPointId(manifold, i);
            applyImpactRestitution(first, second, point);
            if (i == 0 && isServer()) {
                entityCollisions.impactStarted(first, second, point);
                if (first instanceof ElementRigidBody body && second instanceof TerrainRigidBody terrain && terrain.tracksImpacts()) {
                    reportTerrainImpact(body, terrain, point, true);
                } else if (second instanceof ElementRigidBody body && first instanceof TerrainRigidBody terrain && terrain.tracksImpacts()) {
                    reportTerrainImpact(body, terrain, point, false);
                }
            }
        }
        super.onContactStarted(manifold);
    }

    private void reportTerrainImpact(ElementRigidBody body, TerrainRigidBody terrain, long point, boolean terrainIsB) {
        if (ManifoldPoints.getDistance1(point) > 0.06f) {
            return;
        }
        ManifoldPoints.getNormalWorldOnB(point, contactNormal);
        if (!terrainIsB) {
            contactNormal.negateLocal();
        }
        float speed = -body.getLinearVelocity(contactVelocity).dot(contactNormal);
        if (speed <= 0.5f) {
            return;
        }
        var face = Direction.getNearest(contactNormal.x, contactNormal.y, contactNormal.z);
        if (terrainIsB) {
            ManifoldPoints.getPositionWorldOnB(point, secondContactVelocity);
        } else {
            ManifoldPoints.getPositionWorldOnA(point, secondContactVelocity);
        }
        TerrainImpactEvents.fire(body, terrain, new net.minecraft.world.phys.Vec3(secondContactVelocity.x, secondContactVelocity.y, secondContactVelocity.z), face, speed);
    }

    @Override
    public synchronized void addOngoingCollisionListener(PhysicsCollisionListener listener) {
        super.addOngoingCollisionListener(listener);
        ongoingListeners.add(listener);
        reportOngoingCollisions = true;
    }

    @Override
    public synchronized void removeOngoingCollisionListener(PhysicsCollisionListener listener) {
        super.removeOngoingCollisionListener(listener);
        ongoingListeners.remove(listener);
        reportOngoingCollisions = !ongoingListeners.isEmpty();
    }

    @Override
    public void onContactProcessed(PhysicsCollisionObject first, PhysicsCollisionObject second, long point) {
        applyImpactRestitution(first, second, point);
        if (reportOngoingCollisions) {
            super.onContactProcessed(first, second, point);
        }
    }

    private void applyImpactRestitution(PhysicsCollisionObject first, PhysicsCollisionObject second, long point) {
        if (!managesRestitution(first, second) && !managesRestitution(second, first)) {
            return;
        }
        if (absorbsImpacts(first) || absorbsImpacts(second)) {
            ManifoldPoints.setCombinedRestitution(point, 0);
            return;
        }
        var a = (PhysicsRigidBody) first;
        var b = (PhysicsRigidBody) second;
        float restitution = Math.max(materialRestitution(first), materialRestitution(second));
        if (restitution <= 0) {
            ManifoldPoints.setCombinedRestitution(point, a.getRestitution() * b.getRestitution());
            return;
        }
        a.getLinearVelocity(contactVelocity).subtractLocal(b.getLinearVelocity(secondContactVelocity));
        ManifoldPoints.getNormalWorldOnB(point, contactNormal);
        // Restitution is a per-contact velocity ratio, so even two elastic items
        // use a single bounded value. Low-speed contacts can settle and sleep.
        float approachSpeed = -contactVelocity.dot(contactNormal);
        float impactStrength = Math.clamp((approachSpeed - 1.25f) / 2.75f, 0, 1);
        ManifoldPoints.setCombinedRestitution(point, Math.min(restitution, 0.92f) * impactStrength);
    }

    private static boolean absorbsImpacts(PhysicsCollisionObject object) {
        return object instanceof TerrainRigidBody terrain && terrain.absorbsImpacts()
                || object instanceof ElementRigidBody element && element.absorbsImpacts();
    }

    private static boolean managesRestitution(PhysicsCollisionObject first, PhysicsCollisionObject second) {
        return first instanceof ElementRigidBody element && element.managesContactRestitution()
                && (second instanceof TerrainRigidBody || second instanceof ElementRigidBody);
    }

    private static float materialRestitution(PhysicsCollisionObject body) {
        return body instanceof ElementRigidBody element ? element.getContactRestitution() : 0;
    }

    @Override
    public void collision(PhysicsCollisionEvent event) {
        float impulse = event.getAppliedImpulse();
        if (event.getObjectA() instanceof ElementRigidBody first && event.getObjectB() instanceof ElementRigidBody second) {
            ElementCollisionEvents.ELEMENT_COLLISION.dispatch(listener -> listener.onCollide(first.getElement(), second.getElement(), impulse));
        } else if (event.getObjectA() instanceof TerrainRigidBody terrain && event.getObjectB() instanceof ElementRigidBody body) {
            ElementCollisionEvents.BLOCK_COLLISION.dispatch(listener -> listener.onCollide(body.getElement(), terrain, impulse));
        } else if (event.getObjectA() instanceof ElementRigidBody body && event.getObjectB() instanceof TerrainRigidBody terrain) {
            ElementCollisionEvents.BLOCK_COLLISION.dispatch(listener -> listener.onCollide(body.getElement(), terrain, impulse));
        } else {
            entityCollisions.contact(event);
        }
    }
}

