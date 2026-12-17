package dev.lazurite.rayon.impl.event;

import com.jme3.math.Vector3f;
import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.supplier.entity.ServerEntitySupplier;
import dev.lazurite.rayon.impl.bullet.collision.space.supplier.level.ServerLevelSupplier;
import dev.lazurite.rayon.impl.bullet.thread.PhysicsThread;
import dev.lazurite.rayon.impl.event.network.EntityNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

public final class ServerEventHandler {
    private static final Map<Entity, Tracking> TRACKERS = new IdentityHashMap<>();
    private static PhysicsThread thread;

    private ServerEventHandler() {}

    public static PhysicsThread getThread() {
        return thread;
    }

    public static void register() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(ServerEventHandler::onStart);
        bus.addListener(ServerEventHandler::onStop);
        bus.addListener(ServerEventHandler::onLevelLoad);
        bus.addListener(ServerEventHandler::onLevelUnload);
        bus.addListener(ServerEventHandler::onLevelTick);
        bus.addListener(ServerEventHandler::onLeaveLevel);
        bus.addListener(ServerEventHandler::onStartTracking);
        bus.addListener(ServerEventHandler::onStopTracking);
    }

    private static void onStart(ServerAboutToStartEvent event) {
        var server = event.getServer();
        thread = new PhysicsThread(server, Thread.currentThread(), new ServerLevelSupplier(server),
                new ServerEntitySupplier(), "Rayon Server Physics");
    }

    private static void onStop(ServerStoppedEvent event) {
        TRACKERS.clear();
        if (thread != null) {
            thread.destroy();
            thread = null;
        }
    }

    private static void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            MinecraftSpace.attach(thread, level);
        }
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            TRACKERS.keySet().removeIf(entity -> entity.level() == level);
            MinecraftSpace.detach(level);
        }
    }

    private static void onLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level) {
            var entity = event.getEntity();
            TRACKERS.remove(entity);
            MinecraftSpace.getOptional(level).ifPresent(space -> space.removeEntity(entity));
        }
    }

    /** Call on the owning game thread with a tracked physics entity. */
    public static void forTrackingPlayers(Entity entity, java.util.function.Consumer<net.minecraft.server.level.ServerPlayer> action) {
        var tracking = TRACKERS.get(entity);
        if (tracking != null) {
            tracking.watchers.keySet().forEach(action);
        }
    }

    private static void onStartTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer player && !player.isFakePlayer()
                && player.connection != null && EntityPhysicsElement.is(event.getTarget())) {
            TRACKERS.computeIfAbsent(event.getTarget(), key -> new Tracking()).watchers.put(player, true);
        }
    }

    private static void onStopTracking(PlayerEvent.StopTracking event) {
        var entity = event.getTarget();
        var tracking = TRACKERS.get(entity);
        if (tracking != null) {
            tracking.watchers.remove(event.getEntity());
            if (tracking.watchers.isEmpty()) {
                TRACKERS.remove(entity);
            }
        }
    }

    public static boolean isTracking(ServerPlayer player, Entity entity) {
        var tracking = TRACKERS.get(entity);
        return tracking != null && tracking.watchers.containsKey(player);
    }

    private static void onLevelTick(LevelTickEvent.Pre event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        var space = MinecraftSpace.get(level);
        if (space == null) {
            return;
        }
        var worker = space.getWorkerThread();
        if (worker.throwable != null) {
            throw new IllegalStateException("Rayon server physics failed", worker.throwable);
        }

        space.step(() -> updateEntities(space, level));
    }

    private static void updateEntities(MinecraftSpace space, Level level) {
        for (var body : space.getRigidBodiesByClass(EntityRigidBody.class)) {
            var entity = body.getElement().cast();
            if (entity.isRemoved() || entity.level() != level) {
                continue;
            }
            synchronize(body, TRACKERS.get(entity));
            var location = body.getFrame().getLocation(new Vector3f(), 1.0f);
            var velocity = body.getLinearVelocity(new Vector3f());
            body.getElement().syncPhysicsFrame(new net.minecraft.world.phys.Vec3(location.x, location.y, location.z),
                    new net.minecraft.world.phys.Vec3(velocity.x / 20.0, velocity.y / 20.0, velocity.z / 20.0));
        }
    }

    private static void synchronize(EntityRigidBody body, Tracking tracking) {
        if (tracking == null) {
            return;
        }
        boolean active = body.isActive();
        boolean changedActivation = active != tracking.wasActive;
        tracking.wasActive = active;
        var movement = active || changedActivation || tracking.lastMovement == null ? EntityNetworking.Movement.capture(body) : null;
        boolean moved = changedActivation || movement != null && movedSince(tracking.lastMovement, movement);
        if (moved) {
            tracking.lastMovement = movement;
        }
        boolean propertiesChanged = body.arePropertiesDirty();
        EntityNetworking.Properties properties = null;

        for (var watcher : tracking.watchers.entrySet()) {
            var player = watcher.getKey();
            if (!player.connection.hasChannel(EntityNetworking.Movement.TYPE)) {
                continue;
            }
            boolean initial = watcher.getValue();
            if (initial || propertiesChanged) {
                if (properties == null) {
                    properties = EntityNetworking.Properties.capture(body);
                }
                EntityNetworking.send(player, properties);
            }
            boolean authoritativeRest = !active && player.connection.hasChannel(EntityNetworking.RestingPose.TYPE);
            if (initial || (!player.equals(body.getPriorityPlayer()) && (moved || authoritativeRest && propertiesChanged))) {
                if (movement == null) {
                    movement = EntityNetworking.Movement.capture(body);
                }
                if (authoritativeRest) {
                    EntityNetworking.send(player, new EntityNetworking.RestingPose(movement));
                } else {
                    EntityNetworking.send(player, movement);
                }
            }
            watcher.setValue(false);
        }
        if (propertiesChanged) {
            body.setPropertiesDirty(false);
        }
    }

    private static boolean movedSince(EntityNetworking.Movement previous, EntityNetworking.Movement current) {
        if (previous == null || previous.location().distanceToSqr(current.location()) > 0.025 * 0.025) {
            return true;
        }
        float dot = previous.qx() * current.qx() + previous.qy() * current.qy()
                + previous.qz() * current.qz() + previous.qw() * current.qw();
        return Math.abs(dot) < 0.9998f;
    }

    private static final class Tracking {
        private final Map<ServerPlayer, Boolean> watchers = new HashMap<>();
        private EntityNetworking.Movement lastMovement;
        private boolean wasActive;
    }
}

