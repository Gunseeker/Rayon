package dev.lazurite.rayon.impl.bullet.math;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import net.minecraft.nbt.CompoundTag;
import org.joml.Quaternionf;

/** The component names are the ones used by existing Rayon worlds. */
public final class PhysicsMath {
    private PhysicsMath() {}

    public static CompoundTag toTag(Vector3f value) {
        var tag = new CompoundTag();
        tag.putFloat("x", value.x);
        tag.putFloat("y", value.y);
        tag.putFloat("z", value.z);
        return tag;
    }

    public static Vector3f vectorFromTag(CompoundTag tag) {
        return new Vector3f(tag.getFloat("x"), tag.getFloat("y"), tag.getFloat("z"));
    }

    public static CompoundTag toTag(Quaternion value) {
        var tag = new CompoundTag();
        tag.putFloat("i", value.getX());
        tag.putFloat("j", value.getY());
        tag.putFloat("k", value.getZ());
        tag.putFloat("r", value.getW());
        return tag;
    }

    public static Quaternion rotationFromTag(CompoundTag tag) {
        var rotation = new Quaternionf(tag.getFloat("i"), tag.getFloat("j"), tag.getFloat("k"), tag.getFloat("r"));
        if (!rotation.isFinite() || rotation.lengthSquared() < 1e-8f) {
            return new Quaternion();
        }
        return Convert.toBullet(rotation.normalize());
    }
}

