package dev.lazurite.rayon.api.model;

import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Transformed model geometry shared by client-side capture and server-side collision shapes. */
public record ModelPattern(List<Quad> quads) {
    public ModelPattern {
        quads = List.copyOf(quads);
    }

    public List<Quad> getQuads() {
        return quads;
    }

    public record Quad(Vec3 first, Vec3 second, Vec3 third, Vec3 fourth) {
        public List<Vec3> getPoints() {
            return List.of(first, second, third, fourth);
        }
    }
}

