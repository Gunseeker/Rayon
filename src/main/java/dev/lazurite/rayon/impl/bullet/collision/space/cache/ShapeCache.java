package dev.lazurite.rayon.impl.bullet.collision.space.cache;

import dev.lazurite.rayon.api.model.ModelPattern;
import dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.block.BlockProperty;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.IdentityHashMap;
import java.util.Map;

public final class ShapeCache {
    private final Map<BlockState, CachedShape> shapes = new IdentityHashMap<>();
    private MinecraftShape fallback;

    public static MinecraftShape getShapeFor(BlockState state, Level level, BlockPos position) {
        var space = MinecraftSpace.get(level);
        return space.getShapeCache().getShape(space, state, position);
    }

    private MinecraftShape getShape(MinecraftSpace space, BlockState state, BlockPos position) {
        var level = space.getLevel();
        var properties = BlockProperty.getBlockProperty(state.getBlock());
        ModelPattern pattern = null;
        if (!state.isCollisionShapeFullBlock(level, position) || (properties != null && !properties.isFullBlock())) {
            pattern = space.getModelPatterns().getBlock(level, position, state);
        }

        if (state.getBlock().hasDynamicShape() && pattern == null) {
            return voxelShape(state, level, position);
        }
        var cached = shapes.get(state);
        if (cached != null && cached.pattern() == pattern) {
            return cached.shape();
        }

        MinecraftShape shape = pattern != null ? MinecraftShape.concave(pattern) : voxelShape(state, level, position);
        shapes.put(state, new CachedShape(pattern, shape));
        return shape;
    }

    private MinecraftShape voxelShape(BlockState state, Level level, BlockPos position) {
        var voxel = state.getCollisionShape(level, position);
        if (!voxel.isEmpty() && !Block.isShapeFullBlock(voxel)) {
            var shape = MinecraftShape.convex(voxel);
            shape.setMargin(0.006f);
            return shape;
        }
        if (fallback == null) {
            fallback = MinecraftShape.box(new AABB(-0.5, -0.5, -0.5, 0.5, 0.5, 0.5));
        }
        return fallback;
    }

    private record CachedShape(ModelPattern pattern, MinecraftShape shape) {}
}

