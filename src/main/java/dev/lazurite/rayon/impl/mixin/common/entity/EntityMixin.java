package dev.lazurite.rayon.impl.mixin.common.entity;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.bullet.math.PhysicsMath;


import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Basic changes for {@link EntityPhysicsElement}s. ({@link CallbackInfo#cancel()} go brrr)
 */
@Mixin(Entity.class)
public abstract class EntityMixin {
    @Inject(method = "push(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    public void pushAwayFrom(Entity entity, CallbackInfo info) {
        if (Rayon.isSimulated((Entity) (Object) this) && Rayon.isSimulated(entity)) {
            info.cancel();
        }
    }

    @Inject(method = "move", at = @At("HEAD"), cancellable = true)
    public void move(MoverType type, Vec3 movement, CallbackInfo info) {
        var entity = (Entity) (Object) this;
        if (Rayon.isSimulated(entity)) {
            EntityPhysicsElement.get(entity).onVanillaMove(type, movement);
            info.cancel();
        }
    }

    @Inject(method = "setDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"))
    private void rayon$observeVelocityChange(Vec3 velocity, CallbackInfo info) {
        var entity = (Entity) (Object) this;
        if (entity instanceof EntityPhysicsElement element) {
            element.onVanillaVelocityChange(entity.getDeltaMovement(), velocity);
        }
    }

    @Inject(method = {"onAboveBubbleCol", "onInsideBubbleColumn"}, at = @At("HEAD"), cancellable = true)
    private void rayon$usePhysicalBubbleCurrent(boolean dragDown, CallbackInfo info) {
        var entity = (Entity) (Object) this;
        if (Rayon.isSimulated(entity)) {
            var body = EntityPhysicsElement.get(entity).getRigidBody();
            if (body.terrainLoadingEnabled() && (body.isWaterDragEnabled() || body.isWaterBuoyancyEnabled())) {
                entity.resetFallDistance();
                info.cancel();
            }
        }
    }

    @Inject(method = "saveWithoutId", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;addAdditionalSaveData(Lnet/minecraft/nbt/CompoundTag;)V"))
    public void saveWithoutId(CompoundTag tag, CallbackInfoReturnable<CompoundTag> info) {
        if (EntityPhysicsElement.is((Entity) (Object) this)) {
            var rigidBody = EntityPhysicsElement.get((Entity) (Object) this).getRigidBody();
            tag.put("orientation", PhysicsMath.toTag(rigidBody.getPhysicsRotation(new Quaternion())));
            tag.put("linearVelocity", PhysicsMath.toTag(rigidBody.getLinearVelocity(new Vector3f())));
            tag.put("angularVelocity", PhysicsMath.toTag(rigidBody.getAngularVelocity(new Vector3f())));
            tag.putFloat("mass", rigidBody.getMass());
            tag.putFloat("dragCoefficient", rigidBody.getDragCoefficient());
            tag.putFloat("friction", rigidBody.getFriction());
            tag.putFloat("restitution", rigidBody.getRestitution());
            tag.putBoolean("terrainLoadingEnabled", rigidBody.terrainLoadingEnabled());
            tag.putInt("buoyancyType", rigidBody.getBuoyancyType().ordinal());
            tag.putInt("dragType", rigidBody.getDragType().ordinal());
        }
    }

    @Inject(method = "load", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;readAdditionalSaveData(Lnet/minecraft/nbt/CompoundTag;)V"))
    public void load(CompoundTag tag, CallbackInfo info) {
        if (EntityPhysicsElement.is((Entity) (Object) this)) {
            EntityPhysicsElement.get((Entity) (Object) this).getRigidBody().readTagInfo(tag);
        }
    }
}
