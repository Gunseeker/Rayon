package dev.lazurite.rayon.impl.mixin.common;

import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.storage.SpaceStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Level.class)
public class LevelMixin implements SpaceStorage {
    @Unique private MinecraftSpace rayon$space;

    @Override
    public void setSpace(MinecraftSpace space) {
        rayon$space = space;
    }

    @Override
    public MinecraftSpace getSpace() {
        return rayon$space;
    }

    @Inject(method = "markAndNotifyBlock", at = @At("TAIL"))
    private void rayon$blockChanged(BlockPos pos, LevelChunk chunk, BlockState oldState, BlockState newState,
                                    int flags, int recursionLeft, CallbackInfo callback) {
        if (rayon$space != null && oldState != newState) {
            rayon$space.doBlockUpdate(pos);
        }
    }
}

