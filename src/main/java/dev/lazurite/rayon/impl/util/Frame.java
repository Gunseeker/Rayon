package dev.lazurite.rayon.impl.util;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.math.Convert;

/** Publishes a pair of interpolation samples together to the game and render threads. */
public class Frame {
    private volatile Samples samples;

    public Frame() {
        this(new Vector3f(), new Quaternion());
    }

    public Frame(Vector3f location, Quaternion rotation) {
        set(location, location, rotation, rotation);
    }

    public void set(Vector3f prevLocation, Vector3f tickLocation, Quaternion prevRotation, Quaternion tickRotation) {
        samples = new Samples(prevLocation.clone(), tickLocation.clone(), prevRotation.clone(), tickRotation.clone());
    }

    public void from(Frame frame) {
        samples = frame.samples;
    }

    public void from(Frame prevFrame, Vector3f tickLocation, Quaternion tickRotation) {
        var previous = prevFrame.samples;
        set(previous.tickLocation(), tickLocation, previous.tickRotation(), tickRotation);
    }

    public Vector3f getLocation(Vector3f store, float tickDelta) {
        var current = samples;
        var start = current.prevLocation();
        var end = current.tickLocation();
        return store.set(start.x + (end.x - start.x) * tickDelta,
                start.y + (end.y - start.y) * tickDelta, start.z + (end.z - start.z) * tickDelta);
    }

    public Quaternion getRotation(Quaternion store, float tickDelta) {
        var current = samples;
        var start = Convert.toMinecraft(current.prevRotation());
        var end = Convert.toMinecraft(current.tickRotation());
        var rotation = start.slerp(end, tickDelta);
        return store.set(rotation.x, rotation.y, rotation.z, rotation.w);
    }

    public Vector3f getLocationDelta(Vector3f store) {
        var current = samples;
        return store.set(current.tickLocation()).subtractLocal(current.prevLocation());
    }

    public Vector3f getRotationDelta(Vector3f store) {
        var current = samples;
        var start = Convert.toMinecraft(current.prevRotation());
        var end = Convert.toMinecraft(current.tickRotation());
        var angles = start.conjugate().mul(end).getEulerAnglesXYZ(new org.joml.Vector3f());
        return store.set(angles.x, angles.y, angles.z);
    }

    private record Samples(Vector3f prevLocation, Vector3f tickLocation, Quaternion prevRotation, Quaternion tickRotation) {}
}

