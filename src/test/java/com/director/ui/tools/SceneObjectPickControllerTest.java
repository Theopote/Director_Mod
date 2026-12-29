package com.director.ui.tools;

import com.director.lighting.LightPoint;
import com.director.lighting.PointLight;
import com.director.ui.tools.SceneObjectPickController.PickCandidate;
import com.director.ui.tools.SceneObjectPickController.PickKind;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SceneObjectPickControllerTest {

    @Test
    void closestCandidateWinsWhenSeparated() {
        PointLight light = PointLight.create(0, 5, 0);
        UUID pathId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        var cLight = PickCandidate.light(light, -1, 16.0);
        var cPath = PickCandidate.actorPath(pathId, 9.0);
        var cActor = PickCandidate.actor(actorId, 4.0);

        PickCandidate winner = SceneObjectPickController.chooseWinner(List.of(cLight, cPath, cActor));
        assertNotNull(winner);
        assertEquals(PickKind.ACTOR_ENTITY, winner.kind());
        assertEquals(actorId, winner.targetId());

        // Closer line anchor beats actor and path
        PointLight line = PointLight.createLine(List.of(new LightPoint(0, 5, 0), new LightPoint(4, 5, 0)));
        var cAnchor = PickCandidate.light(line, 1, 2.0);
        PickCandidate anchorWinner = SceneObjectPickController.chooseWinner(List.of(cActor, cPath, cAnchor));
        assertEquals(PickKind.LIGHT_OR_ANCHOR, anchorWinner.kind());
        assertEquals(1, anchorWinner.anchorIndex());
    }

    @Test
    void tieBreakerFavorsLightOrAnchorOverPathOverActor() {
        PointLight light = PointLight.create(0, 5, 0);
        UUID pathId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        // Within TIE_EPSILON_SQ (0.25): light/anchor beats path and actor even if slightly farther
        var cActor = PickCandidate.actor(actorId, 10.00);
        var cPath = PickCandidate.actorPath(pathId, 10.10);
        var cLight = PickCandidate.light(light, 0, 10.20);

        PickCandidate w1 = SceneObjectPickController.chooseWinner(List.of(cActor, cPath, cLight));
        assertEquals(PickKind.LIGHT_OR_ANCHOR, w1.kind());

        // Without light: path beats actor within tie epsilon
        PickCandidate w2 = SceneObjectPickController.chooseWinner(List.of(cActor, cPath));
        assertEquals(PickKind.ACTOR_PATH, w2.kind());
    }

    @Test
    void invalidAndEmptyCandidatesAreHandledSafely() {
        assertNull(SceneObjectPickController.chooseWinner(null));
        assertNull(SceneObjectPickController.chooseWinner(List.of()));
        assertNull(SceneObjectPickController.chooseWinner(List.of(
                PickCandidate.actor(UUID.randomUUID(), Double.NaN),
                PickCandidate.actor(UUID.randomUUID(), -1.0),
                PickCandidate.actor(UUID.randomUUID(), Double.POSITIVE_INFINITY))));
    }

    @Test
    void toolMetadataAndI18nKeysAreRegistered() throws Exception {
        ToolMetadata meta = ToolRegistry.get().getMetadata(ToolRegistry.SCENE_SELECT_TOOL_ID);
        assertNotNull(meta);
        assertEquals(ToolGroup.WORLD, meta.getGroup());

        Gson gson = new Gson();
        var mapType = new TypeToken<Map<String, String>>() {}.getType();
        Map<String, String> zh = gson.fromJson(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8), mapType);
        Map<String, String> en = gson.fromJson(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8), mapType);
        for (String key : List.of(
                "gui.director.tool.scene_select.name",
                "gui.director.tool.scene_select.desc",
                "gui.director.tool.scene_select.tip.1",
                "gui.director.tool.scene_select.tip.2")) {
            assertNotNull(zh.get(key), key + " missing in zh_cn");
            assertFalse(zh.get(key).isBlank(), key + " blank in zh_cn");
            assertNotNull(en.get(key), key + " missing in en_us");
            assertFalse(en.get(key).isBlank(), key + " blank in en_us");
        }
    }
}
