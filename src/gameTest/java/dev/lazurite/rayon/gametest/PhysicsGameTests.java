package dev.lazurite.rayon.gametest;

import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.api.model.ModelPattern;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.event.network.EntityNetworking;
import dev.lazurite.rayon.impl.model.ModelPatterns;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.entity.Entity;
import net.neoforged.fml.loading.FMLEnvironment;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

@Mod("rayon_test")
@GameTestHolder("rayon_test")
@PrefixGameTestTemplate(false)
public final class PhysicsGameTests {
    public PhysicsGameTests() {
        if (FMLEnvironment.dist.isClient() && Boolean.getBoolean("rayon.clientSmoke")) {
            ClientSmoke.register();
        }
    }

    @GameTest(template = "empty", timeoutTicks = 12000)
    public static void movesToAnotherDimension(GameTestHelper helper) {
        var level = helper.getLevel();
        var other = level.getServer().getLevel(Level.NETHER);
        helper.assertTrue(other != null, "The fixture requires a Nether level");
        var source = MinecraftSpace.get(level);
        var destination = MinecraftSpace.get(other);
        helper.assertTrue(source != null && destination != null && source != destination, "Dimensions must have independent spaces");

        var point = helper.absolutePos(new BlockPos(1, 4, 1)).getCenter();
        var stand = new ArmorStand(level, point.x, point.y, point.z);
        stand.setNoGravity(true);
        helper.assertTrue(level.addFreshEntity(stand), "Fixture entity did not join the source dimension");
        var oldBody = EntityPhysicsElement.get(stand).getRigidBody();
        var arrival = new BlockPos(0, 100, 0);
        boolean addedTicket = other.setChunkForced(0, 0, true);

        var result = new java.util.concurrent.atomic.AtomicReference<Entity>();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(oldBody.isInWorld(), "Source body did not start");
                })
                .thenExecute(() -> result.set(stand.changeDimension(new DimensionTransition(other,
                        arrival.getCenter(), Vec3.ZERO, 0, 0, DimensionTransition.PLACE_PORTAL_TICKET))))
                .thenWaitUntil(() -> {
                    var replacement = result.get();
                    helper.assertTrue(replacement != null && replacement.level() == other, "Fixture did not change dimensions");
                    var newBody = EntityPhysicsElement.get(replacement).getRigidBody();
                    helper.assertTrue(newBody.getSpace() == destination && newBody.isInWorld(), "Destination body did not start");
                    helper.assertTrue(!oldBody.isInWorld(), "Source body leaked on dimension change");
                })
                .thenExecute(() -> {
                    result.get().discard();
                    if (addedTicket) {
                        other.setChunkForced(0, 0, false);
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "empty", timeoutTicks = 160)
    public static void fallsOntoTerrainAndLeavesSpace(GameTestHelper helper) {
        var ground = new BlockPos(1, 0, 1);
        helper.setBlock(ground, Blocks.STONE);
        var floor = helper.absolutePos(ground);
        var level = helper.getLevel();
        var space = MinecraftSpace.get(level);
        helper.assertTrue(space != null, "Rayon did not attach a physics space");

        var stand = new ArmorStand(level, floor.getX() + 0.5, floor.getY() + 4.0, floor.getZ() + 0.5);
        stand.setNoGravity(true);
        helper.assertTrue(level.addFreshEntity(stand), "Fixture entity did not join the test level");
        var body = EntityPhysicsElement.get(stand).getRigidBody();
        helper.assertTrue(body.getSpace() == space, "Fixture body belongs to the wrong physics space");

        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(body.isInWorld(), "Bullet body did not enter the world");
                    helper.assertTrue(stand.getY() > floor.getY() + 0.9 && stand.getY() < floor.getY() + 1.55,
                            "Body did not reach the stone collision surface: " + stand.getY());
                })
                .thenIdle(30)
                .thenExecute(() -> {
                    helper.assertTrue(stand.getY() > floor.getY() + 0.9 && stand.getY() < floor.getY() + 1.55,
                            "Body did not remain supported by stone: " + stand.getY());
                    stand.discard();
                })
                .thenWaitUntil(() -> helper.assertTrue(!body.isInWorld(), "Removed entity left a Bullet body behind"))
                .thenSucceed();
    }

    @GameTest(template = "empty")
    public static void roundTripsMovementAndModelPayloads(GameTestHelper helper) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var movement = new EntityNetworking.Movement(42, 0, 0, 0, 1,
                    new Vec3(10, 64.5, -18), new Vec3(1, 2, 3), Vec3.ZERO);
            EntityNetworking.Movement.CODEC.encode(buffer, movement);
            helper.assertValueEqual(EntityNetworking.Movement.CODEC.decode(buffer), movement, "Movement payload");
            buffer.clear();

            var model = new ModelPattern(List.of(new ModelPattern.Quad(Vec3.ZERO, new Vec3(1, 0, 0),
                    new Vec3(1, 0, 1), new Vec3(0, 0, 1))));
            var upload = new ModelPatterns.Upload(true, "minecraft:oak_slab", model);
            ModelPatterns.Upload.CODEC.encode(buffer, upload);
            helper.assertValueEqual(ModelPatterns.Upload.CODEC.decode(buffer), upload, "Model payload");
            helper.succeed();
        } finally {
            buffer.release();
        }
    }
}
