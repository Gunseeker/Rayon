package dev.lazurite.rayon.api;

import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Use this interface to create a physics entity.
 * @see PhysicsElement
 */
public interface EntityPhysicsElement extends PhysicsElement<Entity> {
    static boolean is(Entity entity) {
        return entity instanceof EntityPhysicsElement element && element.getRigidBody() != null;
    }

    static EntityPhysicsElement get(Entity entity) {
        return (EntityPhysicsElement) entity;
    }

    @Override @Nullable
    EntityRigidBody getRigidBody();

    @Override
    default MinecraftShape.Convex createShape() {
        final var box = cast().getBoundingBox();
        return MinecraftShape.convex(box.contract(box.getXsize() * 0.25, box.getYsize() * 0.25, box.getZsize() * 0.25));
    }

    default void syncPhysicsFrame(Vec3 position, Vec3 velocity) {
        cast().absMoveTo(position.x, position.y, position.z);
    }

    default void onVanillaVelocityChange(Vec3 previous, Vec3 velocity) {}

    default void onVanillaMove(MoverType type, Vec3 movement) {}

    default boolean reportsVanillaEntityImpacts() { return false; }

    default boolean skipVanillaEntityCollisions() {
        return false;
    }
}
