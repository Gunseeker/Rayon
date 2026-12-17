package dev.lazurite.rayon.api.event.collision;

import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.collision.body.TerrainRigidBody;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.function.Predicate;

/** Hooks for opt-in interactive terrain collision shapes and incoming impact contacts. */
public final class TerrainImpactEvents {
    private static volatile Predicate<BlockState> filter = state -> false;
    private static volatile Listener listener;
    private static volatile Predicate<BlockState> outline = state -> false;

    private TerrainImpactEvents() {}

    public static synchronized void register(Predicate<BlockState> eligible, Predicate<BlockState> useOutline, Listener callback) {
        filter = filter.or(eligible);
        outline = outline.or(useOutline);
        var previous = listener;
        listener = previous == null ? callback : (body, terrain, point, face, speed) -> {
            previous.onImpact(body, terrain, point, face, speed);
            callback.onImpact(body, terrain, point, face, speed);
        };
    }

    public static boolean tracks(BlockState state) {
        return filter.test(state);
    }

    public static boolean useOutline(BlockState state) {
        return outline.test(state);
    }

    public static void fire(ElementRigidBody body, TerrainRigidBody terrain, Vec3 point, Direction face, float speed) {
        var callback = listener;
        if (callback != null) {
            callback.onImpact(body, terrain, point, face, speed);
        }
    }

    @FunctionalInterface
    public interface Listener {
        /** Runs on the physics worker and reports inward normal speed in blocks per second. */
        void onImpact(ElementRigidBody body, TerrainRigidBody terrain, Vec3 point, Direction outwardFace, float speed);
    }
}
