package com.director.ui.properties.adapters;
import com.director.lighting.PointLight;
import com.director.ui.lighting.*;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.IPropertyAdapter;
public final class PointLightPropertyAdapter implements IPropertyAdapter<PointLight> {
    private final LightParameterControls controls=new LightParameterControls();
    private final LightRigControls rigControls=new LightRigControls();
    @Override public Class<PointLight> getTargetType() { return PointLight.class; }
    @Override public String getAdapterName() { return LightsPanel.tr("properties"); }
    @Override public boolean renderProperties(PointLight target) {
        var model=PointLightEditor.model();if(model==null) return false;
        var current=model.getPointLight(target.id());if(current==null) {PointLightParameterEditing.finish();return false;}
        boolean gizmoDragging = com.director.client.gizmo.GizmoManager.get().isDraggingHandle();
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean locked = gizmoDragging || exporting;
        if (locked) {
            com.director.ui.feedback.InlineNotice.drawReason(exporting ? "视频导出进行中，当前不可编辑" : "正在拖拽场景 Gizmo 手柄");
        }
        controls.render(current,locked,value -> PointLightParameterEditing.preview(model,value),PointLightParameterEditing::finish);
        rigControls.render(model.getPointLight(target.id()),locked);
        return false;
    }
}
