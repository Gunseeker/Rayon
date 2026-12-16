package dev.lazurite.rayon.impl.bullet.collision.space.cache;

import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class SimpleChunkCache implements ChunkCache {
    private final MinecraftSpace space;
    private final Map<BlockPos, BlockData> blockData = new ConcurrentHashMap<>();
    private final Long2ObjectMap<WaterCell> water = new Long2ObjectOpenHashMap<>();
    private final LongSet activePositions = new LongOpenHashSet();
    private int blockRevision;

    SimpleChunkCache(MinecraftSpace space) {
        this.space = space;
    }

    @Override
    public void loadBlockData(BlockPos blockPos) {
        var level = space.getLevel();
        loadBlockData(blockPos.immutable(), level, level.getBlockState(blockPos));
    }

    private void loadBlockData(BlockPos blockPos, Level level, BlockState blockState) {
        if (ChunkCache.isValidBlock(blockState)) {
            blockData.put(blockPos, new BlockData(level, blockPos, blockState, ShapeCache.getShapeFor(blockState, level, blockPos)));
        } else {
            blockData.remove(blockPos);
        }
    }

    @Override
    public void refreshAll() {
        var level = space.getLevel();
        int currentRevision = space.getModelPatterns().getBlockRevision();
        boolean refreshShapes = currentRevision != blockRevision;
        blockRevision = currentRevision;
        activePositions.clear();
        water.clear();

        for (var rigidBody : space.getRigidBodiesByClass(ElementRigidBody.class)) {
            if (!rigidBody.terrainLoadingEnabled() || !rigidBody.isActive()) {
                continue;
            }

            var aabb = rigidBody.getCurrentMinecraftBoundingBox().inflate(1.0f + Mth.sqrt(rigidBody.getSquaredSpeed()) / 20);

            BlockPos.betweenClosedStream(aabb).forEach(blockPos -> {
                long key = blockPos.asLong();
                if (activePositions.contains(key) || !level.hasChunkAt(blockPos)) {
                    return;
                }

                activePositions.add(key);
                var blockState = level.getBlockState(blockPos);
                var cached = blockData.get(blockPos);
                if (cached == null || refreshShapes || cached.blockState() != blockState) {
                    loadBlockData(blockPos.immutable(), level, blockState);
                }

                var fluid = blockState.getFluidState();
                if (fluid.is(FluidTags.WATER)) {
                    water.put(key, new WaterCell(fluid.getHeight(level, blockPos), Convert.toBullet(fluid.getFlow(level, blockPos))));
                }
            });
        }

        blockData.keySet().removeIf(blockPos -> !activePositions.contains(blockPos.asLong()));
    }

    @Override
    public MinecraftSpace getSpace() {
        return space;
    }

    @Override
    public List<BlockData> getBlockData() {
        return new ArrayList<>(blockData.values());
    }

    @Override
    public Optional<BlockData> getBlockData(BlockPos blockPos) {
        return Optional.ofNullable(blockData.get(blockPos));
    }

    @Override
    public boolean hasWater() {
        return !water.isEmpty();
    }

    @Override
    public WaterCell getWaterCell(long position) {
        return water.get(position);
    }

    @Override
    public boolean isActive(BlockPos blockPos) {
        return activePositions.contains(blockPos.asLong());
    }
}
