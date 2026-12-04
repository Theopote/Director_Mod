package com.director.core.animation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class StaticSectionFrustumTest {
    @Test void activePassProjectionRejectsDistantSectionsAndKeepsIntersectingOnes() {
        var matrix=new org.joml.Matrix4f().ortho(-20,20,-20,20,-20,20);
        var frustum=new org.joml.FrustumIntersection(matrix);
        assertTrue(StaticSectionMeshRenderer.sectionVisible(frustum,net.minecraft.util.math.ChunkSectionPos.asLong(0,0,0)));
        assertFalse(StaticSectionMeshRenderer.sectionVisible(frustum,net.minecraft.util.math.ChunkSectionPos.asLong(10,0,0)));
        assertTrue(StaticSectionMeshRenderer.sectionVisible(frustum,net.minecraft.util.math.ChunkSectionPos.asLong(1,0,0)));
    }
}
