package dev.lazurite.rayon.impl;

import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.api.event.collision.PhysicsSpaceEvents;
import dev.lazurite.rayon.impl.bullet.collision.space.generator.PressureGenerator;
import dev.lazurite.rayon.impl.bullet.collision.space.generator.TerrainGenerator;
import dev.lazurite.rayon.impl.bullet.natives.NativeLoader;
import dev.lazurite.rayon.impl.bullet.thread.PhysicsThread;
import dev.lazurite.rayon.impl.event.ClientEventHandler;
import dev.lazurite.rayon.impl.event.ServerEventHandler;
import dev.lazurite.rayon.impl.event.network.EntityNetworking;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

@Mod(Rayon.MODID)
public final class Rayon {
    public static final String MODID = "rayon";
    public static final Logger LOGGER = LogManager.getLogger("Rayon");
    private static Supplier<PhysicsThread> clientThread = () -> null;
    private static BooleanSupplier serverHasRayon = () -> false;

    public Rayon(IEventBus modBus) {
        NativeLoader.load();
        modBus.addListener(EntityNetworking::register);
        PhysicsSpaceEvents.STEP.register(PressureGenerator::step);
        PhysicsSpaceEvents.STEP.register(TerrainGenerator::step);
        ServerEventHandler.register();

        if (FMLEnvironment.dist.isClient()) {
            ClientEventHandler.register(modBus);
            clientThread = ClientEventHandler::getThread;
            serverHasRayon = ClientEventHandler::serverHasRayon;
        }
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }

    public static PhysicsThread getThread(boolean isClient) {
        return isClient ? clientThread.get() : ServerEventHandler.getThread();
    }

    /** Whether the current client connection negotiated Rayon's physics payloads. */
    public static boolean serverHasRayon() {
        return serverHasRayon.getAsBoolean();
    }

    public static boolean isSimulated(Entity entity) {
        return EntityPhysicsElement.is(entity) && EntityPhysicsElement.get(entity).getRigidBody().isInWorld();
    }
}

