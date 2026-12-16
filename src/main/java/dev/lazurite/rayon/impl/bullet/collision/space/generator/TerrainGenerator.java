package dev.lazurite.rayon.impl.bullet.collision.space.generator;

import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.TerrainRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import net.minecraft.core.BlockPos;

/** Keeps nearby block colliders in the simulation as physics bodies move or sleep. */
public class TerrainGenerator {
    public static void step(MinecraftSpace space) {
        var chunkCache = space.getChunkCache();

        for (var rigidBody : space.getRigidBodiesByClass(ElementRigidBody.class)) {
            if (!rigidBody.terrainLoadingEnabled() || !rigidBody.isActive()) {
                continue;
            }

            var aabb = rigidBody.getCurrentMinecraftBoundingBox().inflate(0.5f);
            BlockPos.betweenClosedStream(aabb).forEach(blockPos -> chunkCache.getBlockData(blockPos).ifPresent(blockData -> {
                var existing = space.getTerrainObjectAt(blockPos).orElse(null);
                if (existing != null && existing.getBlockState() == blockData.blockState()
                        && existing.getMinecraftShape() == blockData.shape()) {
                    return;
                }
                if (existing != null) {
                    space.removeCollisionObject(existing);
                }
                space.addCollisionObject(TerrainRigidBody.from(space, blockData));
            }));
        }

        space.getTerrainMap().forEach((blockPos, terrain) -> {
            if (!chunkCache.retainsTerrain(blockPos)) {
                space.removeTerrainObjectAt(blockPos);
            }
        });
    }
}
