package dev.lazurite.rayon.impl.mixin.common.entity;

import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Applies Minecraft's final explosion knockback to the Bullet body. */
@Mixin(Explosion.class)
public abstract class ExplosionMixin {
    @Redirect(method = "explode", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;setDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V"))
    private void rayon$applyKnockback(Entity entity, Vec3 velocity) {
        if (Rayon.isSimulated(entity)) {
            var body = EntityPhysicsElement.get(entity).getRigidBody();
            var impulse = Convert.toBullet(velocity.subtract(entity.getDeltaMovement()));
            body.getSpace().getWorkerThread().execute(() -> {
                if (body.isInWorld()) {
                    body.applyCentralImpulse(impulse.multLocal(body.getMass() * 100f * body.getTimeScale()));
                    body.activate();
                }
            });
        } else {
            entity.setDeltaMovement(velocity);
        }
    }
}

