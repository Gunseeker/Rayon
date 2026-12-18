package dev.lazurite.rayon.api.event.collision;

import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
import net.minecraft.world.phys.Vec3;

/** First contacts with a vanilla entity proxy, for bodies that opt into outgoing impacts. */
public final class VanillaImpactEvents {
    private static volatile Listener listener = (body, targetId, direction, speed, targetMass) -> {};

    private VanillaImpactEvents() {}

    public static synchronized void register(Listener next) {
        var previous = listener;
        listener = (body, targetId, direction, speed, targetMass) -> {
            previous.onImpact(body, targetId, direction, speed, targetMass);
            next.onImpact(body, targetId, direction, speed, targetMass);
        };
    }

    public static void fire(EntityRigidBody body, int targetId, Vec3 direction, float speed, float targetMass) {
        listener.onImpact(body, targetId, direction, speed, targetMass);
    }

    @FunctionalInterface
    public interface Listener {
        /** The unit direction points from the body into the target. Called on the physics worker. */
        void onImpact(EntityRigidBody body, int targetId, Vec3 direction, float speed, float targetMass);
    }
}
