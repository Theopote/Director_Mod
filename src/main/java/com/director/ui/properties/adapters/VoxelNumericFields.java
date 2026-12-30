package com.director.ui.properties.adapters;

import com.director.core.voxel.VoxelGraphic;
import com.director.ui.properties.NumericFieldReset;
import imgui.ImGui;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.ImInt;

import static com.director.ui.properties.adapters.VoxelPropertyAdapter.tr;

/** Native drag controls keep double-click text entry. Reset only the hovered component. */
final class VoxelNumericFields {
    private VoxelNumericFields() {}

    static boolean integer(String key,ImInt value,int min,int max,int fallback) {
        return integerEdit(key,value,min,max,fallback)!=Edit.NONE;
    }

    enum Edit { NONE, CHANGE, RESET }

    static Edit integerEdit(String key,ImInt value,int min,int max,int fallback) {
        int[] edit={value.get()};
        boolean changed=ImGui.dragInt(tr(key),edit,.15f,min,max,"%d");
        boolean reset=NumericFieldReset.requested();
        NumericFieldReset.hover(tr("dragHint"),Integer.toString(fallback));
        if (reset) {
            value.set(fallback);
            return Edit.RESET;
        }
        if (changed) value.set(Math.clamp(edit[0],min,max));
        return changed ? Edit.CHANGE : Edit.NONE;
    }

    static void number(String key,float[] value,float speed,float min,float max,float fallback) {
        drag(tr(key),value,speed,min,max,fallback,"%.3f");
    }

    private static void drag(String label,float[] value,float speed,float min,float max,float fallback,String format) {
        ImGui.dragFloat(label,value,speed,min,max,format,ImGuiSliderFlags.AlwaysClamp);
        NumericFieldReset.apply(value,fallback);
        NumericFieldReset.hover(tr("dragHint"),Float.toString(fallback));
    }

    static int imageSize(int side,int other) {
        return Math.max(1,(int)Math.round(side*Math.min(1d,48d/Math.max(side,other))));
    }

    static void pose(float[] xyz,float[] angleSize,float[] tilt,VoxelGraphic.Pose saved) {
        position(xyz,saved);
        rotation(angleSize,tilt);
        scaling(angleSize);
    }

    static void position(float[] xyz,VoxelGraphic.Pose saved) {
        row("position",xyz,new float[]{(float)saved.x(),(float)saved.y(),(float)saved.z()});
    }

    static void rotation(float[] angleSize,float[] tilt) {
        float[] yaw={angleSize[0]};
        row("yawOnly",yaw,new float[]{0});
        angleSize[0]=yaw[0];
        row("tilt",tilt,new float[]{0,0});
    }

    static void scaling(float[] angleSize) {
        float[] axes={angleSize[1],angleSize[2],angleSize[3]};
        row("scaleAxes",axes,new float[]{1,1,1});
        System.arraycopy(axes,0,angleSize,1,3);
    }

    static void row(String key,float[] values,float[] defaults) {
        ImGui.textWrapped(tr(key));
        float gap=ImGui.getStyle().getItemInnerSpacing().x;
        float available=ImGui.getContentRegionAvailX();
        float width=(available-gap*(values.length-1))/values.length;
        boolean stack=width<ImGui.calcTextSize(key.equals("position") ? "X -000.000" : "-000.000").x
                +2*ImGui.getStyle().getFramePadding().x;
        ImGui.pushID(key);
        try {
            float[] edit=new float[1];
            for (int i=0;i<values.length;i++) {
                if (!stack && i>0) ImGui.sameLine(0,gap);
                ImGui.setNextItemWidth(Math.max(1,stack ? available : width));
                edit[0]=values[i];
                String id="##axis"+i;
                if (key.equals("position")) {
                    drag(id,edit,.05f,-30000000,30000000,defaults[i],"XYZ".charAt(i)+" %.3f");
                } else if (key.equals("scaleAxes")) {
                    drag(id,edit,.005f,.001f,64,defaults[i],"XYZ".charAt(i)+" %.3f x");
                } else if (key.equals("pivotAxes")) {
                    drag(id,edit,.05f,-4096,4096,defaults[i],"XYZ".charAt(i)+" %.3f");
                } else {
                    drag(id,edit,.25f,-36000,36000,defaults[i],"%.2f°");
                }
                values[i]=edit[0];
            }
        } finally { ImGui.popID(); }
    }
}
