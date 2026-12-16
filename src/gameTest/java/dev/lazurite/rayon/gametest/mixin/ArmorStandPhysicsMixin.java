package dev.lazurite.rayon.gametest.mixin;

import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ArmorStand.class)
public abstract class ArmorStandPhysicsMixin implements EntityPhysicsElement {
    @Unique private EntityRigidBody rayonTest$body;

    @Override
    public EntityRigidBody getRigidBody() {
        if (rayonTest$body == null) {
            var level = cast().level();
            var space = MinecraftSpace.get(level);
            if (space != null) {
                var shape = MinecraftShape.convex(new AABB(-0.2, -0.2, -0.2, 0.2, 0.2, 0.2));
                rayonTest$body = new EntityRigidBody(this, space, shape);
            }
        }
        return rayonTest$body;
    }

    @Override
    public boolean skipVanillaEntityCollisions() {
        return true;
    }
}

