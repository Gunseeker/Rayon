package dev.lazurite.rayon.impl.model;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.lazurite.rayon.api.model.ModelPattern;
import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import io.netty.handler.codec.DecoderException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** Per-level model data, accessed only on the owning game thread. */
public final class ModelPatterns {
    static final int MAX_QUADS_PER_PATTERN = 2048;
    private static final int MAX_LEVEL_QUADS = 32768;
    private static final int MAX_KEY_LENGTH = 256;
    private static BlockCapture clientCapture = (level, pos, state) -> null;

    private final Map<BlockState, Optional<ModelPattern>> blocks = new HashMap<>();
    private final Map<Item, ModelPattern> items = new HashMap<>();
    private final Map<ItemModelKey, Optional<ModelPattern>> groundModels = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ItemModelKey, Optional<ModelPattern>> eldest) {
            return size() > 512;
        }
    };
    private int storedQuads;
    private int blockRevision;
    private int itemRevision;

    public static void setClientCapture(BlockCapture capture) {
        clientCapture = capture;
    }

    public static ModelPattern getItem(Level level, Item item) {
        var space = MinecraftSpace.get(level);
        return space == null ? null : space.getModelPatterns().items.get(item);
    }

    public ModelPattern getGroundItem(ItemStack stack, Function<ItemStack, ModelPattern> capture) {
        var key = new ItemModelKey(stack.getItem(), stack.getComponentsPatch());
        var cached = groundModels.get(key);
        if (cached != null) {
            return cached.orElse(null);
        }
        var pattern = capture.apply(stack);
        groundModels.put(key, Optional.ofNullable(pattern));
        return pattern;
    }

    private record ItemModelKey(Item item, DataComponentPatch components) {}

    public ModelPattern getBlock(Level level, BlockPos pos, BlockState state) {
        var cached = blocks.get(state);
        if (cached != null) {
            return cached.orElse(null);
        }
        if (!level.isClientSide()) {
            return null;
        }
        var captured = clientCapture.capture(level, pos, state);
        blocks.put(state, Optional.ofNullable(captured));
        return captured;
    }

    public int getBlockRevision() {
        return blockRevision;
    }

    public int getItemRevision() {
        return itemRevision;
    }

    public void clear() {
        blocks.clear();
        items.clear();
        groundModels.clear();
        storedQuads = 0;
        blockRevision++;
        itemRevision++;
    }

    public static void receive(Upload upload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        var level = player.serverLevel();
        var space = MinecraftSpace.get(level);
        if (space == null || space.isClosed()) {
            return;
        }
        var patterns = space.getModelPatterns();
        if (upload.item()) {
            var id = ResourceLocation.tryParse(upload.key());
            if (id != null) {
                BuiltInRegistries.ITEM.getOptional(id).ifPresent(item -> patterns.updateItem(item, upload.pattern()));
            }
        } else {
            try {
                var state = BlockStateParser.parseForBlock(level.holderLookup(Registries.BLOCK), upload.key(), false).blockState();
                var previous = patterns.blocks.getOrDefault(state, Optional.empty()).orElse(null);
                if (patterns.canReplace(previous, upload.pattern())) {
                    patterns.blocks.put(state, Optional.of(upload.pattern()));
                    patterns.blockRevision++;
                }
            } catch (CommandSyntaxException ignored) {
                // A model key may be unknown after a server-side registry or resource change.
            }
        }
    }

    private void updateItem(Item key, ModelPattern pattern) {
        if (canReplace(items.get(key), pattern)) {
            items.put(key, pattern);
            itemRevision++;
        }
    }

    private boolean canReplace(ModelPattern previous, ModelPattern next) {
        if (next.equals(previous)) {
            return false;
        }
        int existing = previous == null ? 0 : previous.quads().size();
        int count = storedQuads - existing + next.quads().size();
        if (count > MAX_LEVEL_QUADS) {
            return false;
        }
        storedQuads = count;
        return true;
    }

    @FunctionalInterface
    public interface BlockCapture {
        ModelPattern capture(Level level, BlockPos pos, BlockState state);
    }

    public record Upload(boolean item, String key, ModelPattern pattern) implements CustomPacketPayload {
        public static final Type<Upload> TYPE = new Type<>(Rayon.id("model_pattern"));
        public static final StreamCodec<FriendlyByteBuf, Upload> CODEC = StreamCodec.of(Upload::encode, Upload::decode);

        @Override
        public Type<Upload> type() {
            return TYPE;
        }

        private static Upload decode(FriendlyByteBuf buffer) {
            boolean item = buffer.readBoolean();
            String key = buffer.readUtf(MAX_KEY_LENGTH);
            int count = buffer.readVarInt();
            if (count <= 0 || count > MAX_QUADS_PER_PATTERN) {
                throw new DecoderException("Invalid Rayon model quad count");
            }
            var quads = new ArrayList<ModelPattern.Quad>(count);
            for (int index = 0; index < count; index++) {
                quads.add(new ModelPattern.Quad(readPoint(buffer), readPoint(buffer), readPoint(buffer), readPoint(buffer)));
            }
            return new Upload(item, key, new ModelPattern(quads));
        }

        private static Vec3 readPoint(FriendlyByteBuf buffer) {
            var point = new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
            if (!validPoint(point)) {
                throw new DecoderException("Invalid Rayon model vertex");
            }
            return point;
        }

        private static void encode(FriendlyByteBuf buffer, Upload payload) {
            buffer.writeBoolean(payload.item);
            buffer.writeUtf(payload.key, MAX_KEY_LENGTH);
            buffer.writeVarInt(payload.pattern.quads().size());
            for (var quad : payload.pattern.quads()) {
                for (var point : quad.getPoints()) {
                    buffer.writeFloat((float) point.x);
                    buffer.writeFloat((float) point.y);
                    buffer.writeFloat((float) point.z);
                }
            }
        }
    }

    static boolean validPoint(Vec3 point) {
        return Math.abs(point.x) <= 32 && Math.abs(point.y) <= 32 && Math.abs(point.z) <= 32;
    }
}

