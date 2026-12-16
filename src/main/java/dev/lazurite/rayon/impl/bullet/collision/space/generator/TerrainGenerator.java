package dev.lazurite.rayon.impl.bullet.collision.space.generator;

import dev.lazurite.rayon.impl.bullet.collision.body.TerrainRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;

/** Loads the game's swept terrain snapshot before any Bullet substep. */
public final class TerrainGenerator {
    private TerrainGenerator() {}

    public static void step(MinecraftSpace space) {
        var cache = space.getChunkCache();
        for (var data : cache.getBlockData()) {
            var pos = data.blockPos();
            var existing = space.getTerrainObjectAt(pos).orElse(null);
            if (existing != null && existing.getBlockState() == data.blockState()
                    && existing.getMinecraftShape() == data.shape()) {
                continue;
            }
            if (existing != null) {
                space.removeCollisionObject(existing);
            }
            space.addCollisionObject(TerrainRigidBody.from(space, data));
        }

        space.getTerrainMap().forEach((pos, terrain) -> {
            if (!cache.retainsTerrain(pos)) {
                space.removeTerrainObjectAt(pos);
            }
        });
    }
}
