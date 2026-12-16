package dev.lazurite.rayon.impl.bullet.collision.body.shape;

import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.collision.shapes.HullCollisionShape;
import com.jme3.bullet.collision.shapes.MeshCollisionShape;
import com.jme3.bullet.collision.shapes.infos.IndexedMesh;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import dev.lazurite.rayon.impl.bullet.math.Convert;
import dev.lazurite.rayon.api.model.ModelPattern;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

public interface MinecraftShape {
    List<Triangle> getTriangles(Quaternion quaternion);
    float getVolume();

    static Box box(AABB box) {
        return MinecraftShape.box(Convert.toBullet(box));
    }

    /** Creates a box centered on the rigid body's origin using the supplied half extents. */
    static Box box(BoundingBox box) {
        return new Box(box);
    }

    static Convex convex(AABB box) {
        return MinecraftShape.convex(Convert.toBullet(box));
    }

    static Convex convex(VoxelShape voxelShape) {
        return new Convex(Triangle.getMeshOf(voxelShape));
    }

    static Convex convex(BoundingBox box) {
        return new Convex(Triangle.getMeshOf(box));
    }

    static Convex convex(ModelPattern pattern) {
        return new Convex(Triangle.getMeshOf(pattern));
    }

    static Concave concave(AABB box) {
        return MinecraftShape.concave(Convert.toBullet(box));
    }

    static Concave concave(BoundingBox box) {
        return new Concave(Triangle.getMeshOf(box));
    }

    static Concave concave(ModelPattern pattern) {
        return new Concave(Triangle.getMeshOf(pattern));
    }

    final class Box extends BoxCollisionShape implements MinecraftShape {
        private final List<Triangle> triangles;

        public Box(BoundingBox boundingBox) {
            super(boundingBox.getExtent(new Vector3f()));
            float smallestExtent = Math.min(boundingBox.getXExtent(), Math.min(boundingBox.getYExtent(), boundingBox.getZExtent()));
            setMargin(Math.min(0.01f, smallestExtent * 0.25f));
            triangles = Triangle.getMeshOf(boundingBox);
        }

        @Override
        public List<Triangle> getTriangles(Quaternion quaternion) {
            return Quaternion.IDENTITY.equals(quaternion)
                    ? triangles : triangles.stream().map(triangle -> triangle.transform(quaternion)).toList();
        }

        @Override
        public float getVolume() {
            return unscaledVolume();
        }
    }

    /** A block collision shape composed of its actual voxel boxes in block-local coordinates. */
    final class TerrainBoxes extends CompoundCollisionShape implements MinecraftShape {
        private final List<Triangle> triangles;
        private final float volume;

        public TerrainBoxes(VoxelShape voxel) {
            var boxes = voxel.toAabbs();
            float sum = 0;
            for (var part : boxes) {
                var bounds = Convert.toBullet(part);
                var box = new Box(bounds);
                var center = bounds.getCenter(new Vector3f()).subtractLocal(0.5f, 0.5f, 0.5f);
                addChildShape(box, center);
                sum += (float) (part.getXsize() * part.getYsize() * part.getZsize());
            }
            volume = sum;
            triangles = Triangle.getMeshOf(voxel);
        }

        @Override
        public List<Triangle> getTriangles(Quaternion quaternion) {
            return Quaternion.IDENTITY.equals(quaternion)
                    ? triangles : triangles.stream().map(triangle -> triangle.transform(quaternion)).toList();
        }

        @Override
        public float getVolume() {
            return volume;
        }
    }

    /* Recommended */
    final class Convex extends HullCollisionShape implements MinecraftShape {
        private final List<Triangle> triangles;

        public Convex(List<Triangle> triangles) {
            super(triangles.stream().flatMap(triangle -> Stream.of(triangle.getVertices())).toList());
            this.triangles = triangles;
        }

        @Override
        public List<Triangle> getTriangles(Quaternion quaternion) {
            return this.triangles.stream().map(triangle -> triangle.transform(quaternion)).toList();
        }

        @Override
        public float getVolume() {
            return this.aabbVolume();
        }
    }

    /* Less stable :( */
    final class Concave extends MeshCollisionShape implements MinecraftShape {
        private final List<Triangle> triangles;

        public Concave(List<Triangle> triangles) {
            super(false,
                ((Supplier<IndexedMesh>) () -> {
                    final var vertices = triangles.stream().flatMap(triangle -> Stream.of(triangle.getVertices())).toArray(Vector3f[]::new);
                    final var indices = new int[vertices.length];

                    for (var i = 0; i < vertices.length; i++) {
                        indices[i] = i;
                    }

                    return new IndexedMesh(vertices, indices);
                }
            ).get());
            this.triangles = triangles;
        }

        @Override
        public List<Triangle> getTriangles(Quaternion quaternion) {
            return this.triangles.stream().map(triangle -> triangle.transform(quaternion)).toList();
        }

        @Override
        public float getVolume() {
            final var box = boundingBox(new Vector3f(), new Quaternion(), new BoundingBox());
            return box.getXExtent() * box.getYExtent() * box.getZExtent();
        }
    }
}