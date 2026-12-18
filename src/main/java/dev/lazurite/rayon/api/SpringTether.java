package dev.lazurite.rayon.api;

import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.collision.body.ElementRigidBody;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import net.minecraft.world.phys.Vec3;

/** Applies one bounded, unilateral spring impulse on the physics worker. */
public final class SpringTether {
    private SpringTether() {}

    public static void pull(ElementRigidBody body, Vec3 anchor, Vec3 anchorVelocity, float slack, float seconds) {
        var direction = Convert.toBullet(anchor).subtractLocal(body.getPhysicsLocation(new Vector3f()));
        float distance = direction.length();
        if (distance <= slack) return;
        direction.divideLocal(distance);
        float closing = body.getLinearVelocity(new Vector3f()).subtractLocal(Convert.toBullet(anchorVelocity)).dot(direction);
        float tension = Math.clamp(48 * (distance - slack) - 12 * closing, 0, 125);
        if (tension > 0) {
            body.applyCentralImpulse(direction.multLocal(tension * seconds * body.getTimeScale()));
            body.activate();
        }
    }
}
