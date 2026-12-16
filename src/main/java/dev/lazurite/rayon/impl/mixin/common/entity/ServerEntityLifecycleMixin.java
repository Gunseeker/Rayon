package dev.lazurite.rayon.impl.mixin.common.entity;

import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Queues physics when a server entity becomes visible to the level's entity lookup. */
@Mixin(targets = "net.minecraft.server.level.ServerLevel$EntityCallbacks")
abstract class ServerEntityLifecycleMixin {
    @Inject(method = "onTrackingStart(Lnet/minecraft/world/entity/Entity;)V", at = @At("TAIL"))
    private void rayon$track(Entity entity, CallbackInfo callback) {
        MinecraftSpace.getOptional(entity.level()).ifPresent(space -> space.addEntity(entity));
    }
}

