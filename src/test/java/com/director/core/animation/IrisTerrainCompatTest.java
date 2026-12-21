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
        assertFalse(IrisTerrainCompat.diagnostics().shaderPackActive());
        assertFalse(IrisTerrainCompat.diagnostics().recoveryPending());
        int callsAfterFailure = Api.INSTANCE.queryCalls;
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(callsAfterFailure, Api.INSTANCE.queryCalls, "must not re-poll every frame while failed");

        // DIR-063-R01: After lifecycle reset but BEFORE next query, state must NOT falsely report SHADER_ACTIVE
        Api.INSTANCE.throwOnQuery = false;
        Api.INSTANCE.enabled = false;
        IrisTerrainCompat.onRendererLifecycleReset();
        assertTrue(IrisTerrainCompat.diagnostics().recoveryPending());
        assertEquals(IrisTerrainCompat.CompatState.TRANSIENT_QUERY_FAILURE, IrisTerrainCompat.computeCompatState(true));
        assertFalse(IrisTerrainCompat.diagnostics().shaderPackActive());

        // First real query after reset succeeds -> recovery confirmed with real shaderPack=false
        assertFalse(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertFalse(IrisTerrainCompat.diagnostics().recoveryPending());
        assertEquals(IrisTerrainCompat.CompatState.SHADER_DISABLED, IrisTerrainCompat.computeCompatState(true));
        var diag1 = IrisTerrainCompat.diagnostics();
        assertEquals(1, diag1.shaderQueryFailures());
        assertEquals(1, diag1.compatibilityRecoveries());

        // DIR-063-R05 #3: Second transient failure after recovery -> recovers again cleanly (recoveries == 2)
        Api.INSTANCE.throwOnQuery = true;
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(IrisTerrainCompat.CompatState.TRANSIENT_QUERY_FAILURE, IrisTerrainCompat.computeCompatState(true));
        Api.INSTANCE.throwOnQuery = false;
        Api.INSTANCE.enabled = true;
        IrisTerrainCompat.onRendererLifecycleReset();
        assertTrue(IrisTerrainCompat.diagnostics().recoveryPending());
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(IrisTerrainCompat.CompatState.SHADER_ACTIVE, IrisTerrainCompat.computeCompatState(true));
        var diag2 = IrisTerrainCompat.diagnostics();
        assertEquals(2, diag2.shaderQueryFailures());
        assertEquals(2, diag2.compatibilityRecoveries());
    }

    @Test void exhaustedRecoveriesLockPermanentIncompatibleFallback() throws Exception {
        var bridge = new IrisTerrainCompat.Bridge(Api.class, Pipelines.class);
        Api.INSTANCE.throwOnQuery = true;
        for (int i = 0; i <= IrisTerrainCompat.MAX_RECOVERY_ATTEMPTS; i++) {
            assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
            IrisTerrainCompat.onRendererLifecycleReset();
        }
        assertEquals(IrisTerrainCompat.CompatState.INCOMPATIBLE, IrisTerrainCompat.computeCompatState(true));
        assertFalse(IrisTerrainCompat.diagnostics().recoveryPending());
        int callsWhenLocked = Api.INSTANCE.queryCalls;
        Api.INSTANCE.throwOnQuery = false;
        IrisTerrainCompat.onRendererLifecycleReset();
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertEquals(callsWhenLocked, Api.INSTANCE.queryCalls, "permanently incompatible bridge must stop retrying");
    }

    @Test void mappingDiagnosticsDistinguishAllPartialAndAllFailed() throws Exception {
        var goodBridge = new IrisTerrainCompat.Bridge(Api.class, Pipelines.class);
        var brokenBridge = new IrisTerrainCompat.Bridge(Api.class, BrokenPipelines.class);

        // 1. Both FADED and FADED_NO_DEPTH succeed -> ALL_MAPPED
        IrisTerrainCompat.terrain(pipeline(true), goodBridge);
        IrisTerrainCompat.terrain(pipeline(false), goodBridge);
        var allOk = IrisTerrainCompat.diagnostics();
        assertEquals(IrisTerrainCompat.PipelineMappingStatus.ALL_MAPPED, allOk.pipelineMappingStatus());
        assertTrue(allOk.terrainPipelineMapped());
        assertTrue(allOk.shadowPipelineMapped());
        assertEquals(2, allOk.pipelineMappingSuccesses());
        assertEquals(0, allOk.pipelineMappingFailures());

        // 2. DIR-063-R02: FADED succeeds, FADED_NO_DEPTH fails -> PARTIAL_MAPPED (never claims full mapping!)
        IrisTerrainCompat.resetStateForTest();
        IrisTerrainCompat.terrain(pipeline(true), goodBridge);
        assertSame(RenderPipelines.TRANSLUCENT, IrisTerrainCompat.terrain(pipeline(false), brokenBridge));
        var partial = IrisTerrainCompat.diagnostics();
        assertEquals(IrisTerrainCompat.PipelineMappingStatus.PARTIAL_MAPPED, partial.pipelineMappingStatus());
        assertFalse(partial.terrainPipelineMapped());
        assertFalse(partial.shadowPipelineMapped());
        assertEquals(1, partial.pipelineMappingSuccesses());
        assertEquals(1, partial.pipelineMappingFailures());

        // 3. Both fail -> ALL_FAILED
        IrisTerrainCompat.resetStateForTest();
        assertSame(RenderPipelines.TRANSLUCENT, IrisTerrainCompat.terrain(pipeline(true), brokenBridge));
        assertSame(RenderPipelines.TRANSLUCENT, IrisTerrainCompat.terrain(pipeline(false), brokenBridge));
        var allFailed = IrisTerrainCompat.diagnostics();
        assertEquals(IrisTerrainCompat.PipelineMappingStatus.ALL_FAILED, allFailed.pipelineMappingStatus());
        assertFalse(allFailed.terrainPipelineMapped());
        assertFalse(allFailed.shadowPipelineMapped());
        assertEquals(0, allFailed.pipelineMappingSuccesses());
        assertEquals(2, allFailed.pipelineMappingFailures());
    }

    @Test void simulatedIrisPresentDiagnosticsVerifyPositiveActiveAndRecoveryTransitions() throws Exception {
        var bridge = new IrisTerrainCompat.Bridge(Api.class, Pipelines.class);
        // DIR-064-01 / DIR-066-01: Before any real query, state is UNOBSERVED (never falsely SHADER_DISABLED)
        assertFalse(IrisTerrainCompat.hasObservedQuery());
        var preQuery = IrisTerrainCompat.diagnostics(true, true);
        assertTrue(preQuery.irisPresent());
        assertFalse(preQuery.shaderPackActive());
        assertEquals(IrisTerrainCompat.CompatState.UNOBSERVED, preQuery.compatibilityState());

        // Real query returning false -> SHADER_DISABLED
        Api.INSTANCE.enabled = false;
        assertFalse(IrisTerrainCompat.queryShaderPackInUse(bridge));
        assertTrue(IrisTerrainCompat.hasObservedQuery());
        var disabled = IrisTerrainCompat.diagnostics(true, true);
        assertFalse(disabled.shaderPackActive());
        assertEquals(IrisTerrainCompat.CompatState.SHADER_DISABLED, disabled.compatibilityState());

        // DIR-064-02: Real query returning true -> diagnostics(true, true).shaderPackActive() is positively true
        Api.INSTANCE.enabled = true;
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        var active = IrisTerrainCompat.diagnostics(true, true);
        assertTrue(active.shaderPackActive());
        assertEquals(IrisTerrainCompat.CompatState.SHADER_ACTIVE, active.compatibilityState());

        // Failure -> conservative fallback suppresses confirmed shaderPackActive
        Api.INSTANCE.throwOnQuery = true;
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        var failed = IrisTerrainCompat.diagnostics(true, true);
        assertFalse(failed.shaderPackActive());
        assertEquals(IrisTerrainCompat.CompatState.TRANSIENT_QUERY_FAILURE, failed.compatibilityState());

        // Lifecycle reset -> recoveryPending=true, still not claiming SHADER_ACTIVE before next query
        Api.INSTANCE.throwOnQuery = false;
        IrisTerrainCompat.onRendererLifecycleReset();
        var recovering = IrisTerrainCompat.diagnostics(true, true);
        assertTrue(recovering.recoveryPending());
        assertFalse(recovering.shaderPackActive());
        assertEquals(IrisTerrainCompat.CompatState.TRANSIENT_QUERY_FAILURE, recovering.compatibilityState());

        // Verified query succeeds -> positively back to SHADER_ACTIVE
        assertTrue(IrisTerrainCompat.queryShaderPackInUse(bridge));
        var recovered = IrisTerrainCompat.diagnostics(true, true);
        assertFalse(recovered.recoveryPending());
        assertTrue(recovered.shaderPackActive());
        assertEquals(IrisTerrainCompat.CompatState.SHADER_ACTIVE, recovered.compatibilityState());
    }
}
