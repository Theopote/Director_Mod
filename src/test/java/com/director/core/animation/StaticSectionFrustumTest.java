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

    @Test void cameraTranslationAndRotationAgreeWithDrawTransform() {
        var projection=new org.joml.Matrix4f().ortho(-20,20,-20,20,-20,20);
        var camera=new org.joml.Matrix4f().translate(-160,0,0);
        var view=new org.joml.Matrix4f().rotateY(.2f);
        var origin=new net.minecraft.util.math.BlockPos(160,0,0);
        var draw=StaticSectionMeshRenderer.sectionTransform(view,camera,origin);
        var local=new org.joml.Vector4f(8,8,8,1);
        var throughDraw=new org.joml.Matrix4f(projection).mul(draw).transform(new org.joml.Vector4f(local));
        var combined=new org.joml.Matrix4f(projection).mul(view).mul(camera);
        var throughWorld=combined.transform(new org.joml.Vector4f(168,8,8,1));
        assertEquals(throughDraw.x,throughWorld.x,1e-5);
        assertEquals(throughDraw.z,throughWorld.z,1e-5);
        var frustum=new org.joml.FrustumIntersection(combined);
        assertTrue(StaticSectionMeshRenderer.sectionVisible(frustum,net.minecraft.util.math.ChunkSectionPos.asLong(10,0,0)));
        assertFalse(StaticSectionMeshRenderer.sectionVisible(frustum,net.minecraft.util.math.ChunkSectionPos.asLong(0,0,0)));
    }

    @Test void persistentFailuresBackOffToOneMinute() {
        assertEquals(5_000_000_000L,StaticSectionMeshRenderer.retryDelayNanos(1));
        assertEquals(10_000_000_000L,StaticSectionMeshRenderer.retryDelayNanos(2));
        assertEquals(60_000_000_000L,StaticSectionMeshRenderer.retryDelayNanos(100));
    }
}
