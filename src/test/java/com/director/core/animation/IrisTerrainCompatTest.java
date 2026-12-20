package com.director.core.animation;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class IrisTerrainCompatTest {
    // Separate tables model Iris 1.9.7's main and shadow mappings. Exercise the real
    // reflection bridge without making Iris mandatory for Director or its unit tests.
    public static final class Api {
        static final Api INSTANCE = new Api();
        boolean enabled;
        boolean throwOnQuery;
        int queryCalls;
        public static Api getInstance() { return INSTANCE; }
        public boolean isShaderPackInUse() {
            queryCalls++;
            if (throwOnQuery) throw new IllegalStateException("transient Iris reload error");
            return enabled;
        }
    }
    public static final class Pipelines {
        static final Map<RenderPipeline, Object> MAIN = new IdentityHashMap<>();
        static final Map<RenderPipeline, Object> SHADOW = new IdentityHashMap<>();
        public static void copyPipeline(RenderPipeline source, RenderPipeline target) {
            MAIN.put(target, MAIN.get(source));
            SHADOW.put(target, SHADOW.get(source));
        }
    }
    public static final class BrokenPipelines {
        public static void copyPipeline(RenderPipeline source, RenderPipeline target) {
            throw new IllegalStateException("unsupported Iris version");
        }
    }
    @BeforeEach void reset() {
        IrisTerrainCompat.resetStateForTest();
        Pipelines.MAIN.clear();
        Pipelines.SHADOW.clear();
        Pipelines.MAIN.put(RenderPipelines.TRANSLUCENT, new Object());
        Pipelines.SHADOW.put(RenderPipelines.TRANSLUCENT, new Object());
        Api.INSTANCE.enabled = false;
        Api.INSTANCE.throwOnQuery = false;
        Api.INSTANCE.queryCalls = 0;
    }
    @Test void mapsMainAndShadowWithoutChangingBlendDepthOrVertexFormat() throws Exception {
        var bridge = new IrisTerrainCompat.Bridge(Api.class, Pipelines.class);
        for (boolean depth : new boolean[] {true, false}) {
            var pipeline = pipeline(depth);
            assertSame(pipeline, IrisTerrainCompat.terrain(pipeline, bridge));
            assertSame(Pipelines.MAIN.get(RenderPipelines.TRANSLUCENT), Pipelines.MAIN.get(pipeline));
            assertSame(Pipelines.SHADOW.get(RenderPipelines.TRANSLUCENT), Pipelines.SHADOW.get(pipeline));
            assertNotSame(Pipelines.MAIN.get(pipeline), Pipelines.SHADOW.get(pipeline));
            assertEquals(depth, pipeline.isWriteDepth());
            assertEquals(BlendFunction.TRANSLUCENT, pipeline.getBlendFunction().orElseThrow());
            assertSame(RenderPipelines.TRANSLUCENT.getVertexFormat(), pipeline.getVertexFormat());
        }
    }
    @Test void queriesCurrentPackStateAcrossToggleAndReload() throws Exception {
        var bridge = new IrisTerrainCompat.Bridge(Api.class, Pipelines.class);
        assertFalse(bridge.shaderPackInUse());
        Api.INSTANCE.enabled = true;
        assertTrue(bridge.shaderPackInUse());
        Api.INSTANCE.enabled = false;
        assertFalse(bridge.shaderPackInUse());
        Api.INSTANCE.enabled = true;
        assertTrue(bridge.shaderPackInUse());
    }
    @Test void unsupportedMappingUsesAKnownPipeline() throws Exception {
        var bridge = new IrisTerrainCompat.Bridge(Api.class, BrokenPipelines.class);
        assertSame(RenderPipelines.TRANSLUCENT, IrisTerrainCompat.terrain(pipeline(true), bridge));
    }
    @Test void shadersNeverEmitTheCustomTiledSurfaceShader() {
        var shell = OcclusionSurfaceRenderer.prepare(null, List.of(), true);
        assertTrue(shell.handled().isEmpty());
        shell.draw(new MatrixStack(), layer -> fail("custom tiled shader used with Iris"));
    }
    private static RenderPipeline pipeline(boolean depth) {
        return RenderPipeline.builder(RenderPipelines.TERRAIN_SNIPPET)
                .withLocation(Identifier.of("director", "test_iris_terrain_" + depth))
                .withBlend(BlendFunction.TRANSLUCENT).withDepthWrite(depth)
                .withShaderDefine("ALPHA_CUTOUT", 0.01f).build();
    }

    public static class InstancePipelines {
        public void copyPipeline(RenderPipeline source, RenderPipeline target) {}
    }
    public static class ChangedApi {
        public static ChangedApi getInstance() { return new ChangedApi(); }
        public String isShaderPackInUse() { return "yes"; }
    }
    @Test void changedReflectionContractsAreRejectedDuringDiscovery() {
        assertThrows(NoSuchMethodException.class,()->new IrisTerrainCompat.Bridge(Api.class,InstancePipelines.class));
        assertThrows(NoSuchMethodException.class,()->new IrisTerrainCompat.Bridge(ChangedApi.class,Pipelines.class));
    }

    @Test void absentIrisReportsNotPresentAndNeverRequiresIrisClasses() {
        var diag = IrisTerrainCompat.diagnostics();
        assertFalse(diag.irisPresent());
        assertEquals("absent", diag.irisVersion());
        assertEquals(IrisTerrainCompat.CompatState.NOT_PRESENT, diag.compatibilityState());
        assertFalse(IrisTerrainCompat.shaderPackInUse());
    }

    @Test void transientQueryFailureRecoversOnRendererLifecycleReset() throws Exception {
        var bridge = new IrisTerrainCompat.Bridge(Api.class, Pipelines.class);
        // Normal off -> on
        assertFalse(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(IrisTerrainCompat.CompatState.SHADER_DISABLED, IrisTerrainCompat.computeCompatState(true));

        // Transient exception triggers conservative fallback (true) and stops per-frame polling
        Api.INSTANCE.throwOnQuery = true;
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(IrisTerrainCompat.CompatState.TRANSIENT_QUERY_FAILURE, IrisTerrainCompat.computeCompatState(true));
        int callsAfterFailure = Api.INSTANCE.queryCalls;
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(callsAfterFailure, Api.INSTANCE.queryCalls, "must not re-poll every frame while failed");

        // Renderer reload / world switch allows bounded recovery
        Api.INSTANCE.throwOnQuery = false;
        Api.INSTANCE.enabled = false;
        IrisTerrainCompat.onRendererLifecycleReset();
        assertFalse(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(IrisTerrainCompat.CompatState.SHADER_DISABLED, IrisTerrainCompat.computeCompatState(true));
        var diag = IrisTerrainCompat.diagnostics();
        assertEquals(1, diag.shaderQueryFailures());
        assertEquals(1, diag.compatibilityRecoveries());
    }

    @Test void exhaustedRecoveriesLockPermanentIncompatibleFallback() throws Exception {
        var bridge = new IrisTerrainCompat.Bridge(Api.class, Pipelines.class);
        Api.INSTANCE.throwOnQuery = true;
        for (int i = 0; i <= IrisTerrainCompat.MAX_RECOVERY_ATTEMPTS; i++) {
            assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
            IrisTerrainCompat.onRendererLifecycleReset();
        }
        assertEquals(IrisTerrainCompat.CompatState.INCOMPATIBLE, IrisTerrainCompat.computeCompatState(true));
        int callsWhenLocked = Api.INSTANCE.queryCalls;
        Api.INSTANCE.throwOnQuery = false;
        IrisTerrainCompat.onRendererLifecycleReset();
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(callsWhenLocked, Api.INSTANCE.queryCalls, "permanently incompatible bridge must stop retrying");
    }

    @Test void mappingDiagnosticsTrackSuccessAndFailure() throws Exception {
        var goodBridge = new IrisTerrainCompat.Bridge(Api.class, Pipelines.class);
        IrisTerrainCompat.terrain(pipeline(true), goodBridge);
        var okDiag = IrisTerrainCompat.diagnostics();
        assertTrue(okDiag.terrainPipelineMapped());
        assertTrue(okDiag.shadowPipelineMapped());
        assertEquals(0, okDiag.pipelineMappingFailures());

        var brokenBridge = new IrisTerrainCompat.Bridge(Api.class, BrokenPipelines.class);
        assertSame(RenderPipelines.TRANSLUCENT, IrisTerrainCompat.terrain(pipeline(false), brokenBridge));
        assertEquals(1, IrisTerrainCompat.diagnostics().pipelineMappingFailures());
    }
}
