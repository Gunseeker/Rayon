package dev.lazurite.rayon.impl.bullet.collision.body;

import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.shapes.CollisionShape;
import com.jme3.bullet.collision.shapes.ConvexShape;
import com.jme3.math.Quaternion;
import dev.lazurite.rayon.api.PhysicsElement;
import dev.lazurite.rayon.impl.bullet.collision.body.shape.MinecraftShape;
import dev.lazurite.rayon.impl.bullet.collision.space.MinecraftSpace;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import dev.lazurite.rayon.impl.bullet.thread.util.Clock;
import dev.lazurite.rayon.impl.util.Frame;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.math.PhysicsMath;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.AABB;

import java.security.InvalidParameterException;

public abstract class ElementRigidBody extends MinecraftRigidBody {
    public static final float SLEEP_TIME_IN_SECONDS = 2.0f;

    protected final PhysicsElement element;

    private final Frame frame;
    private final Clock sleepTimer;
    private boolean terrainLoading;
    private float dragCoefficient;
    private BuoyancyType buoyancyType;
    private DragType dragType;
    private float waterDisplacementVolume;
    private float lavaDisplacementVolume;
    private float fluidResponse = 1;
    private boolean upwardBubblePropulsion = true;
    private float ambientDownwardResistance;
    private float airDragMultiplier = 1;
    private float flutterResponse = 1;
    private float timeScale = 1;
    private volatile float waterImmersion;
    private float downwardAirResistance;
    private float slowFallingResistance;
    private float levitationSpeed;
    private Aerodynamics aerodynamics;
    private float aerodynamicPhase;
    private boolean absorbsImpacts;
    private float contactRestitution;
    private boolean managesContactRestitution;
    private boolean lavaPhysicsEnabled;
    private volatile float lavaImmersion;
    private CollisionShape pressureShape;
    private BoundingBox pressureBounds;
    private Vector3f pressureScale;
    private float pressureMargin;
    private BoundingBox currentBoundingBox = new BoundingBox();
    private AABB currentMinecraftBoundingBox = new AABB(0, 0, 0, 0, 0 ,0);

    public ElementRigidBody(PhysicsElement element, MinecraftSpace space, MinecraftShape shape, float mass, float dragCoefficient, float friction, float restitution) {
        super(space, shape, mass);

        if (shape instanceof MinecraftShape.Concave) {
            throw new InvalidParameterException("Only massless rigid bodies can use concave shapes.");
        }

        this.element = element;
        this.frame = new Frame();
        this.sleepTimer = new Clock();

        this.setTerrainLoadingEnabled(!this.isStatic());
        this.setDragCoefficient(dragCoefficient);
        this.setFriction(friction);
        this.setRestitution(restitution);
        this.setBuoyancyType(BuoyancyType.WATER);
        this.setDragType(DragType.SIMPLE);
        updateContinuousCollision();
    }

    @Override
    public void setCollisionShape(CollisionShape shape) {
        super.setCollisionShape(shape);
        updateContinuousCollision();
    }

    /** Borrows read-only local bounds for pressure sampling on the physics worker. */
    public BoundingBox localPressureBounds(BoundingBox fallback, Vector3f scratch) {
        var shape = getCollisionShape();
        if (!(shape instanceof MinecraftShape.Box || shape instanceof MinecraftShape.Convex)) {
            // Compound and extension shapes can change geometry in place.
            return shape.boundingBox(Vector3f.ZERO, Quaternion.IDENTITY, fallback);
        }
        shape.getScale(scratch);
        float margin = shape.getMargin();
        if (pressureBounds == null) {
            pressureBounds = new BoundingBox();
            pressureScale = new Vector3f();
        }
        if (pressureShape != shape || !pressureScale.equals(scratch) || pressureMargin != margin) {
            shape.boundingBox(Vector3f.ZERO, Quaternion.IDENTITY, pressureBounds);
            pressureShape = shape;
            pressureScale.set(scratch);
            pressureMargin = margin;
        }
        return pressureBounds;
    }

    private void updateContinuousCollision() {
        if (isStatic() || !(getCollisionShape() instanceof ConvexShape shape)) {
            return;
        }
        var bounds = shape.boundingBox(Vector3f.ZERO, Quaternion.IDENTITY, new BoundingBox());
        float halfThickness = Math.min(bounds.getXExtent(), Math.min(bounds.getYExtent(), bounds.getZExtent()));
        // libbulletjme uses an inscribed sphere for fast motion. Shape contact
        // extents and margins remain the same at normal speeds.
        setCcdSweptSphereRadius(Math.min(0.085f, 0.8f * halfThickness));
        setCcdMotionThreshold(0.1f);
    }

    public PhysicsElement getElement() {
        return this.element;
    }

    public void readTagInfo(CompoundTag tag) {
        if (tag.contains("orientation")) {
            this.setPhysicsRotation(PhysicsMath.rotationFromTag(tag.getCompound("orientation")));
        }
        if (tag.contains("linearVelocity")) {
            this.setLinearVelocity(PhysicsMath.vectorFromTag(tag.getCompound("linearVelocity")));
        }
        if (tag.contains("angularVelocity")) {
            this.setAngularVelocity(PhysicsMath.vectorFromTag(tag.getCompound("angularVelocity")));
        }
//        this.setMass(tag.getFloat("mass"));
//        this.setDragCoefficient(tag.getFloat("dragCoefficient"));
//        this.setFriction(tag.getFloat("friction"));
//        this.setRestitution(tag.getFloat("restitution"));
//        this.setBuoyancyType(ElementRigidBody.BuoyancyType.values()[tag.getInt("buoyancyType")]);
//        this.setDragType(ElementRigidBody.DragType.values()[tag.getInt("dragType")]);
    }

    public boolean terrainLoadingEnabled() {
        return this.terrainLoading && !this.isStatic();
    }

    public void setTerrainLoadingEnabled(boolean terrainLoading) {
        this.terrainLoading = terrainLoading;
    }

    /** Local trajectory clock. Set on the physics worker for bodies in the world. */
    public void setTimeScale(float scale) {
        if (!Float.isFinite(scale) || scale < 0.25f || scale > 1) {
            throw new IllegalArgumentException("Time scale must be between 0.25 and 1");
        }
        if (scale == timeScale) return;
        float ratio = scale / timeScale;
        timeScale = scale;
        if (!isStatic()) {
            var velocity = new Vector3f();
            setLinearVelocity(getLinearVelocity(velocity).multLocal(ratio));
            setAngularVelocity(getAngularVelocity(velocity).multLocal(ratio));
            if (isInWorld()) refreshLocalGravity();
            activate();
        }
    }

    public void refreshLocalGravity() {
        if (!isStatic()) {
            setGravity(getSpace().getGravity(new Vector3f()).multLocal(timeScale * timeScale));
        }
    }

    public float getTimeScale() {
        return timeScale;
    }

    public void setFluidResponse(float response, float lavaVolume, boolean risesInBubbles) {
        fluidResponse = response;
        lavaDisplacementVolume = lavaVolume;
        upwardBubblePropulsion = risesInBubbles;
    }

    public float getFluidResponse() {
        return fluidResponse;
    }

    public float getLavaDisplacementVolume() {
        return lavaDisplacementVolume > 0 ? lavaDisplacementVolume : getWaterDisplacementVolume();
    }

    public boolean hasUpwardBubblePropulsion() {
        return upwardBubblePropulsion;
    }

    public void setAirResponse(float downwardResistance, float dragMultiplier, float flutterMultiplier) {
        ambientDownwardResistance = downwardResistance;
        airDragMultiplier = dragMultiplier;
        flutterResponse = flutterMultiplier;
    }

    public float getAmbientDownwardResistance() {
        return ambientDownwardResistance;
    }

    public float getAirDragMultiplier() {
        return airDragMultiplier;
    }

    public float getFlutterResponse() {
        return flutterResponse;
    }

    public float getDownwardAirResistance() {
        return downwardAirResistance;
    }

    public void setDownwardAirResistance(float coefficient) {
        downwardAirResistance = coefficient;
    }

    public Aerodynamics getAerodynamics() {
        return aerodynamics;
    }

    public void setAerodynamics(Aerodynamics properties) {
        aerodynamics = properties;
    }

    public float advanceAerodynamicPhase(float radians) {
        aerodynamicPhase = (aerodynamicPhase + radians) % ((float) Math.PI * 2);
        return aerodynamicPhase;
    }

    public float getSlowFallingResistance() {
        return slowFallingResistance;
    }

    public float getLevitationSpeed() {
        return levitationSpeed;
    }

    public void setVerticalEffects(float slowFalling, float levitation) {
        slowFallingResistance = slowFalling;
        if (levitation > 0 && levitationSpeed == 0 && getWaterImmersion() + getLavaImmersion() < 0.8f) {
            activate();
        }
        levitationSpeed = levitation;
    }

    public boolean absorbsImpacts() {
        return absorbsImpacts;
    }

    public void setAbsorbsImpacts(boolean value) {
        absorbsImpacts = value;
        managesContactRestitution |= value;
    }

    public record Aerodynamics(float orientationDrag, float sway, float bank, float horizontalDrag, float period) {}

    /** Requested restitution for impacts against rigid terrain or other elements. */
    public float getContactRestitution() {
        return contactRestitution;
    }

    public boolean managesContactRestitution() {
        return managesContactRestitution;
    }

    public void setContactRestitution(float restitution) {
        contactRestitution = restitution;
        // Contacts cached before a profile change still need their ordinary coefficient restored.
        managesContactRestitution |= restitution > 0;
    }

    public float getDragCoefficient() {
        return dragCoefficient;
    }

    public void setDragCoefficient(float dragCoefficient) {
        this.dragCoefficient = dragCoefficient;
    }

    /** Effective displaced volume in cubic blocks, independent of the contact shape. */
    public void setWaterDisplacementVolume(float volume) {
        if (!Float.isFinite(volume) || volume <= 0) {
            throw new IllegalArgumentException("Water displacement volume must be finite and positive");
        }
        waterDisplacementVolume = volume;
    }

    public float getWaterDisplacementVolume() {
        return waterDisplacementVolume > 0 ? waterDisplacementVolume : getMinecraftShape().getVolume();
    }

    /** Fraction of the body's sampled volume in water on the last physics step. */
    public float getWaterImmersion() {
        return waterImmersion;
    }

    public void setWaterImmersion(float fraction) {
        waterImmersion = fraction;
    }

    public boolean isLavaPhysicsEnabled() {
        return lavaPhysicsEnabled;
    }

    public void setLavaPhysicsEnabled(boolean enabled) {
        lavaPhysicsEnabled = enabled;
    }

    public float getLavaImmersion() {
        return lavaImmersion;
    }

    public void setLavaImmersion(float fraction) {
        lavaImmersion = fraction;
    }

    public BuoyancyType getBuoyancyType() {
        return this.buoyancyType;
    }

    public void setBuoyancyType(BuoyancyType buoyancyType) {
        this.buoyancyType = buoyancyType;
    }

    public DragType getDragType() {
        return this.dragType;
    }

    public void setDragType(DragType dragType) {
        this.dragType = dragType;
    }

    public Frame getFrame() {
        return this.frame;
    }

    /** Restore Bullet's sleep decision after applying forces that use Libbulletjme's waking API. */
    public void restoreActivationState(int state, float deactivationTime) {
        setActivationState(nativeId(), state);
        setDeactivationTime(deactivationTime);
    }

    public Clock getSleepTimer() {
        return this.sleepTimer;
    }

    @Override
    public Vector3f getOutlineColor() {
        return this.isActive() ? new Vector3f(1.0f, 1.0f, 1.0f) : new Vector3f(1.0f, 0.0f, 0.0f);
    }

    public void updateFrame() {
        getFrame().from(getFrame(), getPhysicsLocation(new Vector3f()), getPhysicsRotation(new Quaternion()));
        this.updateBoundingBox();
    }

    public boolean isNear(BlockPos blockPos) {
        return this.currentMinecraftBoundingBox.intersects(new AABB(blockPos).inflate(0.5f));
    }

    public boolean isNear(SectionPos blockPos) {
        return this.currentMinecraftBoundingBox.intersects(new AABB(blockPos.center()).inflate(8.5f));
    }

    public boolean isWaterBuoyancyEnabled() {
        return buoyancyType == BuoyancyType.WATER || buoyancyType == BuoyancyType.ALL;
    }

    public boolean isAirBuoyancyEnabled() {
        return buoyancyType == BuoyancyType.AIR || buoyancyType == BuoyancyType.ALL;
    }

    public boolean isWaterDragEnabled() {
        // We check for simple drag here, but complex drag is always used for water buoyancy.
        return dragType == DragType.WATER || dragType == DragType.ALL || dragType == DragType.SIMPLE;
    }

    public boolean isAirDragEnabled() {
        return dragType == DragType.AIR || dragType == DragType.ALL;
    }

    public void updateBoundingBox() {
        this.currentBoundingBox = this.boundingBox(this.currentBoundingBox);
        this.currentMinecraftBoundingBox = Convert.toMinecraft(this.currentBoundingBox);
    }

    public AABB getCurrentMinecraftBoundingBox() {
        return currentMinecraftBoundingBox;
    }

    public BoundingBox getCurrentBoundingBox() {
        return currentBoundingBox;
    }


    public enum BuoyancyType {
        NONE,
        AIR,
        WATER,
        ALL
    }

    public enum DragType {
        NONE,
        AIR,
        WATER,
        SIMPLE,
        ALL
    }
}