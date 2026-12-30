package com.director.client.renderer.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DirectorRendererRegistryExportFilterTest {

    @Test
    void exportPassSkipsAllSelectionAndEditorHelpers() {
        for (String helper : new String[] {
                "SelectionOutline",
                "SelectionPreviewOutline",
                "SelectionReplacementPreview",
                "SelectionFill",
                "SelectionOverlay",
                "ToolPreview",
                "HoverHighlight",
                "InteractionHints",
                "ContainerBounds",
                "ContainerHighlight",
                "BlockVisualOverlay",
                "CameraPath",
                "Gizmo",
                "ActorPath",
                "ActorLookAtVisualizer",
                "ActorBoneOverlay",
                "PointLights"
        }) {
            assertTrue(DirectorRendererRegistry.shouldSkipInExport(helper),
                    "editor/selection helper must be suppressed during video export: " + helper);
        }
    }

    @Test
    void exportPassPreservesSceneContentRenderers() {
        for (String content : new String[] {
                "BlockAnimationsOpaque",
                "BlockAnimations",
                "SeasonVirtualSnowOpaque",
                "SeasonVirtualSnow",
                "LightEmitters",
                "VoxelGraphics"
        }) {
            assertFalse(DirectorRendererRegistry.shouldSkipInExport(content),
                    "scene content renderer must remain enabled during video export: " + content);
            assertFalse(DirectorRendererRegistry.shouldSkipInPerfMode(content),
                    "scene content renderer must remain enabled during playback/export: " + content);
        }
    }
}
