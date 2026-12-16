package dev.lazurite.rayon.gametest;

import com.jme3.math.Vector3f;
import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.model.ClientModelCapture;
import dev.lazurite.rayon.impl.model.ModelPatterns;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.concurrent.TimeUnit;

/** Drives a disposable integrated world through real tracking and model payloads. */
final class ClientSmoke {
    private static final float EXPECTED_MASS = 3.75f;
    private final long started = System.nanoTime();
    private volatile int fixtureId = -1;
    private volatile double surfaceY;
    private volatile boolean serverReceivedModel;
    private volatile Vector3f serverLocation;
    private ClientLevel originalLevel;
    private boolean requestedFixture;
    private boolean requestedModel;
    private boolean disconnecting;

    static void register() {
        var smoke = new ClientSmoke();
        NeoForge.EVENT_BUS.addListener(smoke::tick);
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        if (System.nanoTime() - started > TimeUnit.SECONDS.toNanos(90)) {
            throw new IllegalStateException("Rayon smoke test timed out. Fixture " + fixtureId + ", model received "
                    + serverReceivedModel + ", server position " + serverLocation + ", disconnecting " + disconnecting);
        }
        if (disconnecting) {
            if (client.level == null && MinecraftSpace.get(originalLevel) == null
                    && Rayon.getThread(true) == null && Rayon.getThread(false) == null) {
                Rayon.LOGGER.info("RAYON CLIENT SMOKE PASS: negotiated tracking, Bullet state, model upload, and world cleanup");
                client.stop();
            }
            return;
        }
        var server = client.getSingleplayerServer();
        if (client.level == null || client.player == null || server == null || !Rayon.serverHasRayon()) {
            return;
        }
        if (!requestedFixture) {
            requestedFixture = true;
            originalLevel = client.level;
            var playerId = client.player.getUUID();
            server.execute(() -> {
                var player = server.getPlayerList().getPlayer(playerId);
                var level = player.serverLevel();
                var floor = player.blockPosition().offset(2, -1, 0);
                level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
                var fixture = new ArmorStand(level, floor.getX() + 0.5, floor.getY() + 3.0, floor.getZ() + 0.5);
                fixture.setNoGravity(true);
                var body = EntityPhysicsElement.get(fixture).getRigidBody();
                body.setMass(EXPECTED_MASS);
                if (!level.addFreshEntity(fixture)) {
                    throw new IllegalStateException("Cannot add integrated physics fixture");
                }
                surfaceY = floor.getY() + 1;
                fixtureId = fixture.getId();
            });
            return;
        }
        if (fixtureId == -1) {
            return;
        }
        if (!requestedModel) {
            requestedModel = true;
            var pattern = ClientModelCapture.captureItem(new ItemStack(Items.OAK_SLAB), null);
            if (pattern == null || pattern.quads().isEmpty()) {
                throw new IllegalStateException("No baked geometry captured for oak slab");
            }
        }
        var playerId = client.player.getUUID();
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                return;
            }
            var level = player.serverLevel();
            serverReceivedModel = ModelPatterns.getItem(level, Items.OAK_SLAB) != null;
            var entity = level.getEntity(fixtureId);
            if (Rayon.isSimulated(entity)) {
                serverLocation = EntityPhysicsElement.get(entity).getPhysicsLocation(new Vector3f(), 1);
            }
        });
        var fixture = client.level.getEntity(fixtureId);
        if (serverReceivedModel && serverLocation != null && Rayon.isSimulated(fixture)) {
            var body = EntityPhysicsElement.get(fixture).getRigidBody();
            var clientLocation = body.getFrame().getLocation(new Vector3f(), 1);
            if (Math.abs(body.getMass() - EXPECTED_MASS) < 0.001f && clientLocation.distance(serverLocation) < 0.25f
                    && clientLocation.y >= surfaceY && clientLocation.y < surfaceY + 0.5f) {
                disconnecting = true;
                client.level.disconnect();
                server.halt(false);
                client.disconnect(new TitleScreen());
            }
        }
    }
}
