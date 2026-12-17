package dev.lazurite.rayon.impl.bullet.collision.body;

import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.collision.space.block.BlockProperty;
import dev.lazurite.rayon.impl.bullet.collision.space.cache.ChunkCache;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

public class TerrainRigidBody extends MinecraftRigidBody {
    private final BlockPos blockPos;
    private final BlockState state;
    private final boolean absorbsImpacts;
    private final boolean tracksImpacts;

    public static TerrainRigidBody from(ChunkCache.BlockData blockData) {
        return from(MinecraftSpace.get(blockData.level()), blockData);
    }

    public static TerrainRigidBody from(MinecraftSpace space, ChunkCache.BlockData blockData) {
        final var blockProperty = BlockProperty.getBlockProperty(blockData.blockState().getBlock());
        final var friction = blockProperty == null
                ? BlockProperty.frictionFor(blockData.blockState().getFriction(blockData.level(), blockData.blockPos(), null))
                : blockProperty.friction();
        final var restitution = blockProperty == null ? 0.25f : blockProperty.restitution();
        return new TerrainRigidBody(space, blockData.shape(), blockData.blockPos(), blockData.blockState(), friction, restitution);
    }

    public TerrainRigidBody(MinecraftSpace space, MinecraftShape shape, BlockPos blockPos, BlockState blockState, float friction, float restitution) {
        super(space, shape);
        this.blockPos = blockPos;
        this.state = blockState;
        this.tracksImpacts = dev.lazurite.rayon.api.event.collision.TerrainImpactEvents.tracks(blockState);
        var material = BlockProperty.getBlockProperty(blockState.getBlock());
        this.absorbsImpacts = material != null && material.absorbsImpacts();

        this.setFriction(friction);
        this.setRestitution(restitution);
        this.setPhysicsLocation(new Vector3f(blockPos.getX() + 0.5f, blockPos.getY() + 0.5f, blockPos.getZ() + 0.5f));
    }

    public boolean tracksImpacts() {
        return tracksImpacts;
    }

    public boolean absorbsImpacts() {
        return absorbsImpacts;
    }

    public BlockPos getBlockPos() {
        return this.blockPos;
    }

    public BlockState getBlockState() {
        return this.state;
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof TerrainRigidBody terrain) {
            return terrain.getBlockPos().equals(this.blockPos) && terrain.getBlockState().equals(this.state);
        }

        return false;
    }

    @Override
    public Vector3f getOutlineColor() {
        return new Vector3f(0.25f, 0.25f, 1.0f);
    }
}