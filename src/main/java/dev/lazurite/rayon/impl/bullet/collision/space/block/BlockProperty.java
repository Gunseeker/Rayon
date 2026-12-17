package dev.lazurite.rayon.impl.bullet.collision.space.block;

import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public record BlockProperty (float friction, float restitution, boolean collidable, boolean isFullBlock, boolean absorbsImpacts) {
    private static final Map<Block, BlockProperty> blockProperties = new ConcurrentHashMap<>();

    static {
        BlockProperty.addBlockProperty(Blocks.SLIME_BLOCK, 3.0f, 0.96f, true, true);
        blockProperties.put(Blocks.HONEY_BLOCK, new BlockProperty(4f, 0f, true, true, true));
        BlockProperty.addBlockProperty(Blocks.SOUL_SAND, 3.0f, 0.25f, true, true);
        BlockProperty.addBlockProperty(Blocks.LECTERN, 0.75f, 0.25f, true, false);
        BlockProperty.addBlockProperty(Blocks.SNOW, 1.0f, 0.15f, true, true);
    }

    public BlockProperty(float friction, float restitution, boolean collidable, boolean isFullBlock) {
        this(friction, restitution, collidable, isFullBlock, false);
    }

    public static void addBlockProperty(Block block, float friction, float restitution, boolean collidable, boolean isFullBlock) {
        blockProperties.put(block, new BlockProperty(Math.max(friction, 0.0f), Math.max(restitution, 0.0f), collidable, isFullBlock));
    }

    /** Translate the slippery end of Minecraft's velocity multiplier into Bullet's friction. */
    public static float frictionFor(float slipperiness) {
        if (slipperiness <= 0.8f) {
            return 0.75f;
        }
        if (slipperiness < 0.98f) {
            return Mth.clampedMap(slipperiness, 0.8f, 0.98f, 0.75f, 0.05f);
        }
        return Mth.clampedMap(slipperiness, 0.98f, 0.989f, 0.05f, 0.025f);
    }

    public static BlockProperty getBlockProperty(Block block) {
        return blockProperties.get(block);
    }
}