package dev.lazurite.rayon.impl.mixin.common;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PistonMovingBlockEntity.class)
abstract class PistonMovingBlockEntityMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private static void rayon$observeClientAnimation(Level level, BlockPos pos, BlockState state,
                                                     PistonMovingBlockEntity piston, CallbackInfo callback) {
        if (level.isClientSide() && piston.isExtending()) {
            var space = MinecraftSpace.get(level);
            if (space != null) {
                space.observeMovingPiston(pos);
            }
        }
    }

    @WrapOperation(method = "moveCollidedEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;setDeltaMovement(DDD)V"))
    private static void rayon$skipVanillaSlimeLaunch(Entity entity, double x, double y, double z, Operation<Void> original) {
        if (!Rayon.isSimulated(entity)) {
            original.call(entity, x, y, z);
        }
    }
}
