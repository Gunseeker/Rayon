package dev.lazurite.rayon.impl.event;

import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.supplier.entity.ClientEntitySupplier;
import dev.lazurite.rayon.impl.bullet.collision.space.supplier.level.ClientLevelSupplier;
import dev.lazurite.rayon.impl.bullet.thread.PhysicsThread;
import dev.lazurite.rayon.impl.bullet.thread.util.ClientUtil;
import dev.lazurite.rayon.impl.event.network.EntityNetworking;
import dev.lazurite.rayon.impl.model.ClientModelCapture;
import dev.lazurite.rayon.impl.util.debug.CollisionObjectDebugger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

public final class ClientEventHandler {
    private static PhysicsThread thread;

    private ClientEventHandler() {}

    public static PhysicsThread getThread() {
        return thread;
    }

    public static boolean serverHasRayon() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(EntityNetworking.Movement.TYPE)
                && connection.hasChannel(EntityNetworking.Properties.TYPE);
    }

    public static void register(IEventBus modBus) {
        ClientUtil.initialize(() -> Minecraft.getInstance().isPaused(), () -> Minecraft.getInstance().getConnection() != null);
        ClientModelCapture.initialize();
        modBus.addListener(ClientEventHandler::registerReloadListener);

        var bus = NeoForge.EVENT_BUS;
        bus.addListener(ClientEventHandler::onLevelLoad);
        bus.addListener(ClientEventHandler::onLevelUnload);
        bus.addListener(ClientEventHandler::onTick);
        bus.addListener(ClientEventHandler::onJoinLevel);
        bus.addListener(ClientEventHandler::onLeaveLevel);
        bus.addListener(ClientEventHandler::onLogout);
        bus.addListener(ClientEventHandler::onRenderLevel);
    }

    private static void registerReloadListener(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(ClientModelCapture.RELOAD_LISTENER);
    }

    private static void onLevelLoad(LevelEvent.Load event) {
        if (!(event.getLevel() instanceof ClientLevel level)) {
            return;
        }
        if (thread == null) {
            var minecraft = Minecraft.getInstance();
            thread = new PhysicsThread(minecraft, Thread.currentThread(), new ClientLevelSupplier(minecraft),
                    new ClientEntitySupplier(), "Rayon Client Physics");
        }
        MinecraftSpace.attach(thread, level);
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level) {
            MinecraftSpace.detach(level);
        }
    }

    private static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        var minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            MinecraftSpace.detach(minecraft.level);
        }
        if (thread != null) {
            thread.destroy();
            thread = null;
        }
    }

    private static void onJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel() instanceof ClientLevel level && serverHasRayon()) {
            MinecraftSpace.getOptional(level).ifPresent(space -> space.addEntity(event.getEntity()));
        }
    }

    private static void onLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel() instanceof ClientLevel level) {
            MinecraftSpace.getOptional(level).ifPresent(space -> space.removeEntity(event.getEntity()));
        }
    }

    private static void onTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ClientLevel level) || ClientUtil.isPaused()) {
            return;
        }
        var space = MinecraftSpace.get(level);
        if (space == null) {
            return;
        }
        if (space.getWorkerThread().throwable != null) {
            throw new IllegalStateException("Rayon client physics failed", space.getWorkerThread().throwable);
        }

        space.step(() -> updateEntities(space, level));
    }

    private static void updateEntities(MinecraftSpace space, Level level) {
        var player = Minecraft.getInstance().player;
        for (var body : space.getRigidBodiesByClass(EntityRigidBody.class)) {
            var entity = body.getElement().cast();
            if (entity.isRemoved() || entity.level() != level) {
                continue;
            }
            if (player != null && player.equals(body.getPriorityPlayer()) && body.isActive() && body.isPositionDirty()) {
                EntityNetworking.sendToServer(EntityNetworking.Movement.capture(body));
            }
            var location = body.getFrame().getLocation(new Vector3f(), 1.0f);
            var velocity = body.getLinearVelocity(new Vector3f());
            body.getElement().syncPhysicsFrame(new net.minecraft.world.phys.Vec3(location.x, location.y, location.z),
                    new net.minecraft.world.phys.Vec3(velocity.x / 20.0, velocity.y / 20.0, velocity.z / 20.0));
        }
    }

    private static void onRenderLevel(RenderLevelStageEvent event) {
        var level = Minecraft.getInstance().level;
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES && level != null && CollisionObjectDebugger.isEnabled()) {
            MinecraftSpace.getOptional(level).ifPresent(space -> CollisionObjectDebugger.renderSpace(
                    space, event.getPoseStack(), event.getPartialTick().getGameTimeDeltaPartialTick(false)));
        }
    }
}

