package com.director.export.video;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ExportInteractionGuardTest {
    @Test void activeActorOrPendingBoneGestureRejectsExportBeforeWorkerStarts() throws Exception {
        var actor=com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
        var bone=com.director.ui.actor.pose.ActorBoneGizmoController.getInstance();
        var drag=actor.getClass().getDeclaredField("dragging");drag.setAccessible(true);
        var pending=bone.getClass().getDeclaredField("pending");pending.setAccessible(true);
        boolean oldDrag=drag.getBoolean(actor),oldPending=pending.getBoolean(bone);
        var manager=VideoExportManager.getInstance();
        try {
            for(boolean actorGesture:new boolean[]{true,false}) {
                drag.setBoolean(actor,actorGesture);pending.setBoolean(bone,!actorGesture);
                assertTrue(VideoExportManager.hasActiveEditorInteraction());
                var messages=new java.util.ArrayList<String>();
                manager.start(new VideoExportSettings(),new VideoExportManager.ProgressListener() {
                    public void onProgress(float p,String text) {fail("No export worker should start");}
                    public void onCompleted(boolean success,String error) {assertFalse(success);messages.add(error);}
                });
                assertEquals(java.util.List.of(com.director.i18n.DirectorI18n.translate("gui.director.video_export.finish_drag")),messages);
                assertFalse(manager.isExporting());
            }
        } finally {drag.setBoolean(actor,oldDrag);pending.setBoolean(bone,oldPending);}
    }
}
