package dev.lazurite.rayon.impl.mixin.common.entity;

import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.event.network.EntityNetworking;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Prevents vanilla motion updates from competing with a negotiated Rayon simulation. */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class EntityTrackerEntryMixin {
    @Shadow @Final private Entity entity;

    @Redirect(method = "broadcast", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/network/ServerPlayerConnection;send(Lnet/minecraft/network/protocol/Packet;)V"))
    private void rayon$sendMotionForVanillaPeers(ServerPlayerConnection connection, Packet<?> packet) {
        boolean motion = packet instanceof ClientboundMoveEntityPacket || packet instanceof ClientboundTeleportEntityPacket
                || packet instanceof ClientboundSetEntityMotionPacket;
        if (motion && !connection.getPlayer().isFakePlayer() && Rayon.isSimulated(entity)
                && connection.getPlayer().connection.hasChannel(EntityNetworking.Movement.TYPE)) {
            return;
        }
        connection.send(packet);
    }
}

