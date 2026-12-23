package dev.lazurite.rayon.impl.event.network;

import com.jme3.bullet.collision.Activation;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.api.EntityPhysicsElement;
import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.EntityRigidBody;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import dev.lazurite.rayon.impl.event.ServerEventHandler;
import dev.lazurite.rayon.impl.model.ModelPatterns;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.joml.Quaternionf;

import java.util.UUID;

public final class EntityNetworking {
    private EntityNetworking() {}

    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("2").optional();
        registrar.playBidirectional(Movement.TYPE, Movement.CODEC, EntityNetworking::receiveMovement);
        registrar.playToClient(RestingPose.TYPE, RestingPose.CODEC,
                (packet, context) -> applyMovement(packet.movement(), context, true));
        registrar.playToClient(Properties.TYPE, Properties.CODEC, EntityNetworking::receiveProperties);
        registrar.playToServer(ModelPatterns.Upload.TYPE, ModelPatterns.Upload.CODEC, ModelPatterns::receive);
    }

    public static void send(ServerPlayer player, CustomPacketPayload payload) {
        if (player.connection.hasChannel(payload)) {
            PacketDistributor.sendToPlayer(player, payload);
        }
    }

    public static void sendToServer(CustomPacketPayload payload) {
        PacketDistributor.sendToServer(payload);
    }

    private static void receiveMovement(Movement packet, IPayloadContext context) {
        applyMovement(packet, context, false);
    }

    private static void applyMovement(Movement packet, IPayloadContext context, boolean resting) {
        var player = context.player();
        var level = player.level();
        var entity = level.getEntity(packet.entityId());
        if (!EntityPhysicsElement.is(entity) || !packet.isFinite()) {
            return;
        }
        var body = EntityPhysicsElement.get(entity).getRigidBody();
        if (body.getSpace() == null) {
            return;
        }
        if (player instanceof ServerPlayer serverPlayer &&
                (!serverPlayer.equals(body.getPriorityPlayer()) || !ServerEventHandler.isTracking(serverPlayer, entity))) {
            return;
        }
        body.getSpace().updateEntityBody(body, simulationBody -> {
            if (player instanceof ServerPlayer && !player.equals(simulationBody.getPriorityPlayer())) {
                return;
            }
            simulationBody.setPhysicsLocation(Convert.toBullet(packet.location()));
            simulationBody.setPhysicsRotation(Convert.toBullet(new Quaternionf(packet.qx(), packet.qy(), packet.qz(), packet.qw()).normalize()));
            if (resting) {
                simulationBody.setLinearVelocity(Vector3f.ZERO);
                simulationBody.setAngularVelocity(Vector3f.ZERO);
                simulationBody.restoreActivationState(Activation.sleeping, 0);
            } else {
                simulationBody.setLinearVelocity(Convert.toBullet(packet.linearVelocity()));
                simulationBody.setAngularVelocity(Convert.toBullet(packet.angularVelocity()));
                simulationBody.activate();
            }
        });
    }

    private static void receiveProperties(Properties packet, IPayloadContext context) {
        var level = context.player().level();
        var entity = level.getEntity(packet.entityId());
        if (!level.isClientSide() || !EntityPhysicsElement.is(entity)) {
            return;
        }
        var body = EntityPhysicsElement.get(entity).getRigidBody();
        if (body.getSpace() == null) {
            return;
        }
        Player priorityPlayer = packet.priorityPlayer() == null ? null : level.getPlayerByUUID(packet.priorityPlayer());
        body.getSpace().updateEntityBody(body, simulationBody -> {
            simulationBody.setMass(packet.mass());
            simulationBody.setDragCoefficient(packet.dragCoefficient());
            simulationBody.setFriction(packet.friction());
            simulationBody.setRestitution(packet.restitution());
            simulationBody.setTerrainLoadingEnabled(packet.terrainLoading());
            simulationBody.setBuoyancyType(packet.buoyancy());
            simulationBody.setDragType(packet.drag());
            simulationBody.prioritize(priorityPlayer);
            simulationBody.activate();
        });
    }

    private static Vec3 copy(Vector3f vector) {
        return new Vec3(vector.x, vector.y, vector.z);
    }

    private static Vec3 readVector(FriendlyByteBuf buffer) {
        return new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
    }

    private static void writeVector(FriendlyByteBuf buffer, Vec3 vector) {
        buffer.writeFloat((float) vector.x);
        buffer.writeFloat((float) vector.y);
        buffer.writeFloat((float) vector.z);
    }

    private static boolean finite(Vec3 vector) {
        return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }

    public record Movement(int entityId, float qx, float qy, float qz, float qw, Vec3 location,
                           Vec3 linearVelocity, Vec3 angularVelocity) implements CustomPacketPayload {
        public static final Type<Movement> TYPE = new Type<>(Rayon.id("movement"));
        public static final StreamCodec<FriendlyByteBuf, Movement> CODEC = StreamCodec.of(Movement::encode, Movement::decode);

        @Override
        public Type<Movement> type() {
            return TYPE;
        }

        public static Movement capture(EntityRigidBody body) {
            var rotation = body.getPhysicsRotation(new Quaternion());
            return new Movement(body.getElement().cast().getId(), rotation.getX(), rotation.getY(), rotation.getZ(),
                    rotation.getW(), copy(body.getPhysicsLocation(new Vector3f())),
                    copy(body.getLinearVelocity(new Vector3f())), copy(body.getAngularVelocity(new Vector3f())));
        }

        private static Movement decode(FriendlyByteBuf buffer) {
            return new Movement(buffer.readVarInt(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat(),
                    buffer.readFloat(), readVector(buffer), readVector(buffer), readVector(buffer));
        }

        private static void encode(FriendlyByteBuf buffer, Movement packet) {
            buffer.writeVarInt(packet.entityId);
            buffer.writeFloat(packet.qx);
            buffer.writeFloat(packet.qy);
            buffer.writeFloat(packet.qz);
            buffer.writeFloat(packet.qw);
            writeVector(buffer, packet.location);
            writeVector(buffer, packet.linearVelocity);
            writeVector(buffer, packet.angularVelocity);
        }

        private boolean isFinite() {
            float quaternionLength = qx * qx + qy * qy + qz * qz + qw * qw;
            return Float.isFinite(quaternionLength) && quaternionLength > 1e-8f
                    && finite(location) && finite(linearVelocity) && finite(angularVelocity);
        }
    }

    /** Optional channel so peers using the original movement codec can still join. */
    public record RestingPose(Movement movement) implements CustomPacketPayload {
        public static final Type<RestingPose> TYPE = new Type<>(Rayon.id("resting_pose"));
        public static final StreamCodec<FriendlyByteBuf, RestingPose> CODEC = Movement.CODEC.map(RestingPose::new, RestingPose::movement);

        @Override
        public Type<RestingPose> type() {
            return TYPE;
        }
    }

    public record Properties(int entityId, float mass, float dragCoefficient, float friction, float restitution,
                             boolean terrainLoading, ElementRigidBody.BuoyancyType buoyancy, ElementRigidBody.DragType drag,
                             UUID priorityPlayer) implements CustomPacketPayload {
        public static final Type<Properties> TYPE = new Type<>(Rayon.id("properties"));
        public static final StreamCodec<FriendlyByteBuf, Properties> CODEC = StreamCodec.of(Properties::encode, Properties::decode);

        @Override
        public Type<Properties> type() {
            return TYPE;
        }

        public static Properties capture(EntityRigidBody body) {
            var player = body.getPriorityPlayer();
            return new Properties(body.getElement().cast().getId(), body.getMass(), body.getDragCoefficient(),
                    body.getFriction(), body.getRestitution(), body.terrainLoadingEnabled(), body.getBuoyancyType(), body.getDragType(),
                    player == null ? null : player.getUUID());
        }

        private static Properties decode(FriendlyByteBuf buffer) {
            return new Properties(buffer.readVarInt(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat(),
                    buffer.readFloat(), buffer.readBoolean(), buffer.readEnum(ElementRigidBody.BuoyancyType.class),
                    buffer.readEnum(ElementRigidBody.DragType.class), buffer.readBoolean() ? buffer.readUUID() : null);
        }

        private static void encode(FriendlyByteBuf buffer, Properties packet) {
            buffer.writeVarInt(packet.entityId);
            buffer.writeFloat(packet.mass);
            buffer.writeFloat(packet.dragCoefficient);
            buffer.writeFloat(packet.friction);
            buffer.writeFloat(packet.restitution);
            buffer.writeBoolean(packet.terrainLoading);
            buffer.writeEnum(packet.buoyancy);
            buffer.writeEnum(packet.drag);
            buffer.writeBoolean(packet.priorityPlayer != null);
            if (packet.priorityPlayer != null) {
                buffer.writeUUID(packet.priorityPlayer);
            }
        }
    }
}

