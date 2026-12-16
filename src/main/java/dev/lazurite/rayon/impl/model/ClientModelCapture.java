package dev.lazurite.rayon.impl.model;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.lazurite.rayon.api.model.ModelPattern;
import dev.lazurite.rayon.impl.Rayon;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.event.network.EntityNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Captures the same transformed quads that Minecraft submits for drawing, without drawing them. */
public final class ClientModelCapture {
    public static final ResourceManagerReloadListener RELOAD_LISTENER = resources -> {
        var level = Minecraft.getInstance().level;
        if (level != null) {
            MinecraftSpace.getOptional(level).ifPresent(space -> space.getModelPatterns().clear());
        }
    };

    private ClientModelCapture() {}

    public static void initialize() {
        ModelPatterns.setClientCapture(ClientModelCapture::captureBlock);
    }

    /** Call on the physical client's game thread. A missing model leaves the caller's fallback intact. */
    public static ModelPattern captureItem(ItemStack stack, PoseStack pose) {
        var pattern = captureItemModel(stack, pose == null ? new PoseStack() : pose);
        upload(true, BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), pattern);
        return pattern;
    }

    /** Captures the rendered stack, including custom item renderers, in the standard ground pose. */
    public static ModelPattern captureGroundItem(ItemStack stack) {
        var level = Minecraft.getInstance().level;
        if (level == null || stack.isEmpty()) {
            return null;
        }
        var space = MinecraftSpace.get(level);
        return space == null ? null : space.getModelPatterns().getGroundItem(stack, ClientModelCapture::captureGroundModel);
    }

    private static ModelPattern captureGroundModel(ItemStack stack) {
        if (stack.getComponentsPatch().isEmpty()) {
            return captureItem(stack, null);
        }
        // The payload's registry key identifies a base item. Keep component-specific
        // geometry local and upload the same base model for all stacks of that item.
        captureGroundItem(new ItemStack(stack.getItem()));
        return captureItemModel(stack, new PoseStack());
    }

    private static ModelPattern captureItemModel(ItemStack stack, PoseStack pose) {
        var minecraft = Minecraft.getInstance();
        return capture(buffers -> minecraft.getItemRenderer().renderStatic(stack, ItemDisplayContext.GROUND,
                LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, pose, buffers, minecraft.level, 0));
    }

    private static ModelPattern captureBlock(Level level, BlockPos position, BlockState state) {
        var minecraft = Minecraft.getInstance();
        var pose = new PoseStack();
        pose.scale(0.95f, 0.95f, 0.95f);
        pose.translate(-0.5f, -0.5f, -0.5f);
        var blockEntity = level.getBlockEntity(position);
        ModelPattern pattern = null;
        if (blockEntity != null) {
            pattern = capture(buffers -> minecraft.getBlockEntityRenderDispatcher().render(blockEntity, 0, pose, buffers));
        }
        if (pattern == null) {
            pattern = capture(buffers -> minecraft.getBlockRenderer().renderSingleBlock(state, pose, buffers,
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY));
        }
        upload(false, BlockStateParser.serialize(state), pattern);
        return pattern;
    }

    private static void upload(boolean item, String key, ModelPattern pattern) {
        var connection = Minecraft.getInstance().getConnection();
        if (pattern != null && key.length() <= 256 && connection != null && connection.hasChannel(ModelPatterns.Upload.TYPE)) {
            EntityNetworking.sendToServer(new ModelPatterns.Upload(item, key, pattern));
        }
    }

    /** Records vertices from a render pass for geometry diagnostics. */
    public static ModelPattern capture(Consumer<MultiBufferSource> render) {
        List<ModelPattern.Quad> quads = new ArrayList<>();
        Map<RenderType, CaptureConsumer> layers = new IdentityHashMap<>();
        try {
            render.accept(type -> layers.computeIfAbsent(type,
                    layer -> new CaptureConsumer(layer.mode() == VertexFormat.Mode.QUADS ? quads : null)));
        } catch (RuntimeException e) {
            Rayon.LOGGER.debug("Unable to capture model geometry", e);
            return null;
        }
        return quads.isEmpty() ? null : new ModelPattern(quads);
    }

    private static final class CaptureConsumer implements VertexConsumer {
        private final List<ModelPattern.Quad> quads;
        private final Vec3[] points = new Vec3[4];
        private int vertices;

        private CaptureConsumer(List<ModelPattern.Quad> quads) {
            this.quads = quads;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            if (quads != null && quads.size() < ModelPatterns.MAX_QUADS_PER_PATTERN) {
                points[vertices++] = new Vec3(x, y, z);
                if (vertices == points.length) {
                    vertices = 0;
                    for (var point : points) {
                        if (!ModelPatterns.validPoint(point)) {
                            return this;
                        }
                    }
                    quads.add(new ModelPattern.Quad(points[0], points[1], points[2], points[3]));
                }
            }
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }
    }
}

