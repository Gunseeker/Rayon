package dev.lazurite.rayon.impl.bullet.collision.space.cache;

import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.block.BlockProperty;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A game-thread snapshot of nearby terrain and water for the physics worker. */
public interface ChunkCache {
    static ChunkCache create(MinecraftSpace space) {
        return new SimpleChunkCache(space);
    }

    static boolean isValidBlock(BlockState blockState, Level level, BlockPos pos) {
        if (blockState == null) {
            return false;
        }

        final var block = blockState.getBlock();
        final var properties = BlockProperty.getBlockProperty(block);

        return properties != null ? properties.collidable()
                : !blockState.isAir() && !blockState.getCollisionShape(level, pos).isEmpty();
    }

    default void refreshAll() {
        refreshAll(Set.of());
    }

    void refreshAll(Set<ElementRigidBody> recoveryBodies);
    void loadBlockData(BlockPos blockPos);

    MinecraftSpace getSpace();
    List<BlockData> getBlockData();
    Optional<BlockData> getBlockData(BlockPos blockPos);
    boolean hasWater();
    default boolean hasBubbleColumns() {
        return hasWater();
    }
    WaterCell getWaterCell(long position);
    boolean hasLava();
    WaterCell getLavaCell(long position);

    boolean isActive(BlockPos blockPos);
    boolean retainsTerrain(BlockPos blockPos);

    record BlockData(Level level, BlockPos blockPos, BlockState blockState, MinecraftShape shape, VoxelShape voxel) {}
    record WaterCell(float height, Vector3f flow, int bubbleDirection) {
        public WaterCell(float height, Vector3f flow) {
            this(height, flow, 0);
        }
    }
}
