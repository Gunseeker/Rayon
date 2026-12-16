package dev.lazurite.rayon.impl.mixin.client;

import com.jme3.math.Vector3f;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.impl.Rayon;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LevelRenderer.class)
public class LevelRendererMixin {
    @Redirect(method = "renderEntity", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"))
    private void rayon$renderAtPhysicsPosition(EntityRenderDispatcher dispatcher, Entity entity, double x, double y, double z,
                                               float yaw, float tickDelta, PoseStack pose, MultiBufferSource buffers, int light) {
        if (Rayon.isSimulated(entity)) {
            var location = EntityPhysicsElement.get(entity).getPhysicsLocation(new Vector3f(), tickDelta);
            x += location.x - Mth.lerp((double) tickDelta, entity.xOld, entity.getX());
            y += location.y - Mth.lerp((double) tickDelta, entity.yOld, entity.getY());
            z += location.z - Mth.lerp((double) tickDelta, entity.zOld, entity.getZ());
        }
        dispatcher.render(entity, x, y, z, yaw, tickDelta, pose, buffers, light);
    }
}

