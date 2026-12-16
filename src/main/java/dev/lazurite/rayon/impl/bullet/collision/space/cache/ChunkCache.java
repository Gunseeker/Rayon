package dev.lazurite.rayon.impl.bullet.collision.space.cache;

import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.block.BlockProperty;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.List;
import java.util.Optional;

/** A game-thread snapshot of nearby terrain and water for the physics worker. */
public interface ChunkCache {
    static ChunkCache create(MinecraftSpace space) {
        return new SimpleChunkCache(space);
    }

    static boolean isValidBlock(BlockState blockState) {
        if (blockState == null) {
            return false;
        }

        final var block = blockState.getBlock();
        final var properties = BlockProperty.getBlockProperty(block);

        return properties != null ? properties.collidable() :
                !blockState.isAir() &&
                !block.isPossibleToRespawnInThis(blockState) && (
                        blockState.getFluidState().isEmpty() || (
                                blockState.hasProperty(BlockStateProperties.WATERLOGGED) &&
                                blockState.getValue(BlockStateProperties.WATERLOGGED)
                        )
                );
    }

    void refreshAll();
    void loadBlockData(BlockPos blockPos);

    MinecraftSpace getSpace();
    List<BlockData> getBlockData();
    Optional<BlockData> getBlockData(BlockPos blockPos);
    boolean hasWater();
    WaterCell getWaterCell(long position);

    boolean isActive(BlockPos blockPos);
    boolean retainsTerrain(BlockPos blockPos);

    record BlockData(Level level, BlockPos blockPos, BlockState blockState, MinecraftShape shape) {}
    record WaterCell(float height, Vector3f flow) {}
}
