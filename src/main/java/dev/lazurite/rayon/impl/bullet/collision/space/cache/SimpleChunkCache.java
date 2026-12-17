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
import com.jme3.math.Vector3f;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class SimpleChunkCache implements ChunkCache {
    private final MinecraftSpace space;
    private final Map<BlockPos, BlockData> blockData = new ConcurrentHashMap<>();
    private final Long2ObjectMap<WaterCell> water = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectMap<WaterCell> lava = new Long2ObjectOpenHashMap<>();
    private final LongSet activePositions = new LongOpenHashSet();
    private final LongSet sleepingTerrain = new LongOpenHashSet();
    private boolean hasBubbleColumns;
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
        if (blockState.is(Blocks.MOVING_PISTON)) {
            space.observeMovingPiston(blockPos);
            if (level.getBlockEntity(blockPos) instanceof PistonMovingBlockEntity piston && piston.isSourcePiston()
                    && !piston.isExtending() && piston.getMovedState().getBlock() instanceof PistonBaseBlock) {
                blockState = piston.getMovedState().setValue(PistonBaseBlock.EXTENDED, true);
            } else {
                blockData.remove(blockPos);
                return;
            }
        }
        if (dev.lazurite.rayon.api.event.collision.TerrainImpactEvents.useOutline(blockState)
                && blockState.getCollisionShape(level, blockPos).isEmpty()) {
            var outline = blockState.getShape(level, blockPos);
            if (!outline.isEmpty()) {
                var previous = blockData.get(blockPos);
                if (previous == null || previous.blockState() != blockState) {
                    var shape = new dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape.TerrainBoxes(outline);
                    blockData.put(blockPos, new BlockData(level, blockPos, blockState, shape, outline));
                }
                return;
            }
        }
        if (ChunkCache.isValidBlock(blockState, level, blockPos)) {
            blockData.put(blockPos, new BlockData(level, blockPos, blockState,
                    ShapeCache.getShapeFor(blockState, level, blockPos), blockState.getCollisionShape(level, blockPos)));
        } else {
            blockData.remove(blockPos);
        }
    }

    @Override
    public void refreshAll(Set<ElementRigidBody> recoveryBodies) {
        var level = space.getLevel();
        int currentRevision = space.getModelPatterns().getBlockRevision();
        boolean refreshShapes = currentRevision != blockRevision;
        blockRevision = currentRevision;
        activePositions.clear();
        sleepingTerrain.clear();
        water.clear();
        lava.clear();
        hasBubbleColumns = false;

        for (var rigidBody : space.getRigidBodiesByClass(ElementRigidBody.class)) {
            if (!rigidBody.terrainLoadingEnabled()) {
                continue;
            }

            var bounds = rigidBody.getCurrentMinecraftBoundingBox();
            if (!rigidBody.isActive()) {
                // Existing fluid support can be replaced with a bubble column while an item rests.
                boolean inColumn = rigidBody.getWaterImmersion() > 0 && BlockPos.betweenClosedStream(bounds)
                        .anyMatch(pos -> level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.BUBBLE_COLUMN));
                if (!inColumn) {
                    BlockPos.betweenClosedStream(bounds.inflate(0.5)).forEach(pos -> sleepingTerrain.add(pos.asLong()));
                    continue;
                }
                rigidBody.activate();
            }

            float tickSeconds = space.getAccuracy() * MinecraftSpace.SUBSTEPS;
            var velocity = rigidBody.getLinearVelocity(new Vector3f());
            var aabb = bounds.expandTowards(velocity.x * tickSeconds, velocity.y * tickSeconds, velocity.z * tickSeconds)
                    .inflate(recoveryBodies.contains(rigidBody) ? 1.2 : 0.65);

            BlockPos.betweenClosedStream(aabb).forEach(blockPos -> {
                long key = blockPos.asLong();
                if (activePositions.contains(key) || !level.hasChunkAt(blockPos)) {
                    return;
                }

                activePositions.add(key);
                var blockState = level.getBlockState(blockPos);
                var cached = blockData.get(blockPos);
                if (cached == null || refreshShapes || cached.blockState() != blockState || blockState.getBlock().hasDynamicShape()) {
                    loadBlockData(blockPos.immutable(), level, blockState);
                }

                var fluid = blockState.getFluidState();
                if (fluid.is(FluidTags.WATER)) {
                    int bubble = blockState.is(Blocks.BUBBLE_COLUMN)
                            ? (blockState.getValue(BubbleColumnBlock.DRAG_DOWN) ? -1 : 1) : 0;
                    hasBubbleColumns |= bubble != 0;
                    water.put(key, new WaterCell(fluid.getHeight(level, blockPos), Convert.toBullet(fluid.getFlow(level, blockPos)), bubble));
                } else if (fluid.is(FluidTags.LAVA)) {
                    lava.put(key, new WaterCell(fluid.getHeight(level, blockPos), Convert.toBullet(fluid.getFlow(level, blockPos))));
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
    public boolean hasBubbleColumns() {
        return hasBubbleColumns;
    }

    @Override
    public WaterCell getWaterCell(long position) {
        return water.get(position);
    }

    @Override
    public boolean hasLava() {
        return !lava.isEmpty();
    }

    @Override
    public WaterCell getLavaCell(long position) {
        return lava.get(position);
    }

    @Override
    public boolean isActive(BlockPos blockPos) {
        return activePositions.contains(blockPos.asLong());
    }

    @Override
    public boolean retainsTerrain(BlockPos blockPos) {
        return blockData.containsKey(blockPos) || sleepingTerrain.contains(blockPos.asLong());
    }
}
