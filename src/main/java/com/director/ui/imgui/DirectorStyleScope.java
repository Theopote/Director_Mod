package com.director.ui.imgui;

import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiStyleVar;

/**
 * Director ImGui 样式隔离作用域（仿 Treefactory 实现）。
 * <p>
 * 确保 Director 的 ImGui 界面与其他模组相互隔离：
 * - 其他模组的样式不会影响 Director 界面
 * - Director 的样式不会影响其他模组的界面（如 Treefactory）
 * <p>
 * 通过 pushStyleVar / pushStyleColor 在渲染时临时应用样式，渲染结束后 pop，不永久修改共享上下文。
 * <p>
 * 用法：在 ImGui.newFrame() 之后、所有 Director UI 渲染之前创建此 scope，
 * 在 ImGui.render() 之前关闭（使用 try-with-resources）。
 */
public final class DirectorStyleScope implements AutoCloseable {

    private static final int STYLE_VAR_COUNT = 22;
    private static final int STYLE_COLOR_COUNT = 46;

    private DirectorStyleScope() {
        pushDirectorStyle();
    }

    /**
     * 创建样式隔离作用域。在 Director 的 ImGui 渲染开始时调用。
     */
    public static DirectorStyleScope enter() {
        return new DirectorStyleScope();
    }

    /**
     * 推送 Director 的样式（StyleVar + StyleColor），覆盖可能被其他模组修改的值。
     */
    private void pushDirectorStyle() {
        float s = UITheme.getUiScale();
        // StyleVars（按当前界面缩放倍率等比缩放，与热重载后的字号保持一致）
        ImGui.pushStyleVar(ImGuiStyleVar.Alpha, 1.0f);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, Math.round(UITheme.Spacing.PANEL_PADDING * s), Math.round(UITheme.Spacing.PANEL_PADDING * s));
        ImGui.pushStyleVar(ImGuiStyleVar.WindowRounding, UITheme.Rounding.NORMAL * s);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowBorderSize, 0.0f);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowMinSize, Math.round(32f * s), Math.round(32f * s));
        ImGui.pushStyleVar(ImGuiStyleVar.WindowTitleAlign, 0.0f, 0.5f);
        ImGui.pushStyleVar(ImGuiStyleVar.ChildRounding, UITheme.Rounding.SMALL * s);
        ImGui.pushStyleVar(ImGuiStyleVar.ChildBorderSize, 0.0f);
        ImGui.pushStyleVar(ImGuiStyleVar.PopupRounding, UITheme.Rounding.NORMAL * s);
        ImGui.pushStyleVar(ImGuiStyleVar.PopupBorderSize, 1.0f);
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, Math.round(UITheme.Spacing.BUTTON_PADDING_X * s), Math.round(UITheme.Spacing.BUTTON_PADDING_Y * s));
        ImGui.pushStyleVar(ImGuiStyleVar.FrameRounding, UITheme.Rounding.SMALL * s);
        ImGui.pushStyleVar(ImGuiStyleVar.FrameBorderSize, 1.0f);
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, Math.round(UITheme.Spacing.ELEMENT_SPACING * s), Math.round(UITheme.Spacing.ELEMENT_SPACING * s));
        ImGui.pushStyleVar(ImGuiStyleVar.ItemInnerSpacing, Math.round(UITheme.Spacing.SMALL * s), Math.round(UITheme.Spacing.SMALL * s));
        ImGui.pushStyleVar(ImGuiStyleVar.IndentSpacing, Math.round(UITheme.Spacing.LARGE * s));
        ImGui.pushStyleVar(ImGuiStyleVar.ScrollbarSize, Math.round(12.0f * s));
        ImGui.pushStyleVar(ImGuiStyleVar.ScrollbarRounding, UITheme.Rounding.SMALL * s);
        ImGui.pushStyleVar(ImGuiStyleVar.GrabMinSize, Math.round(10.0f * s));
        ImGui.pushStyleVar(ImGuiStyleVar.GrabRounding, UITheme.Rounding.SMALL * s);
        ImGui.pushStyleVar(ImGuiStyleVar.TabRounding, UITheme.Rounding.SMALL * s);
        ImGui.pushStyleVar(ImGuiStyleVar.ButtonTextAlign, 0.5f, 0.5f);

        // StyleColors（Director 深色主题）
        float[] c;
        c = toFloat(UITheme.DarkTheme.TEXT);
        ImGui.pushStyleColor(ImGuiCol.Text, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TEXT_DISABLED);
        ImGui.pushStyleColor(ImGuiCol.TextDisabled, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.HIGHLIGHT);
        ImGui.pushStyleColor(ImGuiCol.TextSelectedBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.WINDOW_BG);
        ImGui.pushStyleColor(ImGuiCol.WindowBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.CHILD_BG);
        ImGui.pushStyleColor(ImGuiCol.ChildBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.POPUP_BG);
        ImGui.pushStyleColor(ImGuiCol.PopupBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.BORDER);
        ImGui.pushStyleColor(ImGuiCol.Border, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.BORDER_SHADOW);
        ImGui.pushStyleColor(ImGuiCol.BorderShadow, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.FRAME_BG);
        ImGui.pushStyleColor(ImGuiCol.FrameBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.FRAME_BG_HOVERED);
        ImGui.pushStyleColor(ImGuiCol.FrameBgHovered, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.FRAME_BG_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.FrameBgActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TITLE_BG);
        ImGui.pushStyleColor(ImGuiCol.TitleBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TITLE_BG_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.TitleBgActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TITLE_BG_COLLAPSED);
        ImGui.pushStyleColor(ImGuiCol.TitleBgCollapsed, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TITLE_BG);
        ImGui.pushStyleColor(ImGuiCol.MenuBarBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SCROLLBAR_BG);
        ImGui.pushStyleColor(ImGuiCol.ScrollbarBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SCROLLBAR_GRAB);
        ImGui.pushStyleColor(ImGuiCol.ScrollbarGrab, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SCROLLBAR_GRAB_HOVERED);
        ImGui.pushStyleColor(ImGuiCol.ScrollbarGrabHovered, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SCROLLBAR_GRAB_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.ScrollbarGrabActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.CHECK_MARK);
        ImGui.pushStyleColor(ImGuiCol.CheckMark, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SLIDER_GRAB);
        ImGui.pushStyleColor(ImGuiCol.SliderGrab, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SLIDER_GRAB_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.SliderGrabActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.BUTTON);
        ImGui.pushStyleColor(ImGuiCol.Button, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.BUTTON_HOVERED);
        ImGui.pushStyleColor(ImGuiCol.ButtonHovered, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.BUTTON_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.ButtonActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.HEADER);
        ImGui.pushStyleColor(ImGuiCol.Header, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.HEADER_HOVERED);
        ImGui.pushStyleColor(ImGuiCol.HeaderHovered, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.HEADER_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.HeaderActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SEPARATOR);
        ImGui.pushStyleColor(ImGuiCol.Separator, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SEPARATOR_HOVERED);
        ImGui.pushStyleColor(ImGuiCol.SeparatorHovered, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SEPARATOR_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.SeparatorActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.RESIZE_GRIP);
        ImGui.pushStyleColor(ImGuiCol.ResizeGrip, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.RESIZE_GRIP_HOVERED);
        ImGui.pushStyleColor(ImGuiCol.ResizeGripHovered, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.RESIZE_GRIP_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.ResizeGripActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TAB);
        ImGui.pushStyleColor(ImGuiCol.Tab, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TAB_HOVERED);
        ImGui.pushStyleColor(ImGuiCol.TabHovered, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TAB_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.TabActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TAB_UNFOCUSED);
        ImGui.pushStyleColor(ImGuiCol.TabUnfocused, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TAB_UNFOCUSED);
        ImGui.pushStyleColor(ImGuiCol.TabUnfocusedActive, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.TITLE_BG_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.TableHeaderBg, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SEPARATOR);
        ImGui.pushStyleColor(ImGuiCol.TableBorderStrong, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.BORDER_SHADOW);
        ImGui.pushStyleColor(ImGuiCol.TableBorderLight, c[0], c[1], c[2], c[3]);
        ImGui.pushStyleColor(ImGuiCol.TableRowBgAlt, 1f, 1f, 1f, 8f / 255f);
        c = toFloat(UITheme.DarkTheme.SLIDER_GRAB_ACTIVE);
        ImGui.pushStyleColor(ImGuiCol.DragDropTarget, c[0], c[1], c[2], c[3]);
        c = toFloat(UITheme.DarkTheme.SLIDER_GRAB);
        ImGui.pushStyleColor(ImGuiCol.NavHighlight, c[0], c[1], c[2], c[3]);
        ImGui.pushStyleColor(ImGuiCol.ModalWindowDimBg, 0f, 0f, 0f, 120f / 255f);
    }

    private static float[] toFloat(int rgba) {
        float r = ((rgba >> 24) & 0xFF) / 255.0f;
        float g = ((rgba >> 16) & 0xFF) / 255.0f;
        float b = ((rgba >> 8) & 0xFF) / 255.0f;
        float a = (rgba & 0xFF) / 255.0f;
        return new float[]{r, g, b, a};
    }

    @Override
    public void close() {
        ImGui.popStyleColor(STYLE_COLOR_COUNT);
        ImGui.popStyleVar(STYLE_VAR_COUNT);
    }
}
