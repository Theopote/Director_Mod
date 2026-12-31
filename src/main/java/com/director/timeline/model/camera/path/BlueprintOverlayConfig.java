package com.director.timeline.model.camera.path;

import java.util.Objects;

/**
 * 建筑图纸叠加层配置（比例尺、指北针、图框与标题栏）。
 *
 * <p>同时驱动编辑期 ImGui 实时预览与 {@code PngStillEncoder} 导出合成，
 * 内置浅色图纸（{@link Theme#LIGHT_DRAFT}）与深色蓝图（{@link Theme#DARK_BLUEPRINT}）两套主题。</p>
 */
public final class BlueprintOverlayConfig {

    public enum Theme {
        /** 浅色建筑制图（白/浅灰图框 + 深炭黑文字与标尺） */
        LIGHT_DRAFT,
        /** 深色工程蓝图（深蓝半透明图框 + 亮白/青色线条与文字） */
        DARK_BLUEPRINT
    }

    private boolean enabled = true;
    private boolean showBorder = true;
    private boolean showScaleBar = true;
    private boolean showNorthArrow = true;
    private boolean showTitleBlock = true;
    private Theme theme = Theme.LIGHT_DRAFT;
    private String customTitle = "";
    private String subtitle = "";

    public BlueprintOverlayConfig() {}

    public BlueprintOverlayConfig copy() {
        BlueprintOverlayConfig c = new BlueprintOverlayConfig();
        c.enabled = this.enabled;
        c.showBorder = this.showBorder;
        c.showScaleBar = this.showScaleBar;
        c.showNorthArrow = this.showNorthArrow;
        c.showTitleBlock = this.showTitleBlock;
        c.theme = this.theme;
        c.customTitle = this.customTitle;
        c.subtitle = this.subtitle;
        return c;
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public boolean isShowBorder() { return showBorder; }
    public void setShowBorder(boolean showBorder) { this.showBorder = showBorder; }

    public boolean isShowScaleBar() { return showScaleBar; }
    public void setShowScaleBar(boolean showScaleBar) { this.showScaleBar = showScaleBar; }

    public boolean isShowNorthArrow() { return showNorthArrow; }
    public void setShowNorthArrow(boolean showNorthArrow) { this.showNorthArrow = showNorthArrow; }

    public boolean isShowTitleBlock() { return showTitleBlock; }
    public void setShowTitleBlock(boolean showTitleBlock) { this.showTitleBlock = showTitleBlock; }

    public Theme getTheme() { return theme != null ? theme : Theme.LIGHT_DRAFT; }
    public void setTheme(Theme theme) { this.theme = theme != null ? theme : Theme.LIGHT_DRAFT; }

    public String getCustomTitle() { return customTitle != null ? customTitle : ""; }
    public void setCustomTitle(String customTitle) { this.customTitle = customTitle != null ? customTitle : ""; }

    public String getSubtitle() { return subtitle != null ? subtitle : ""; }
    public void setSubtitle(String subtitle) { this.subtitle = subtitle != null ? subtitle : ""; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof BlueprintOverlayConfig that)) return false;
        return enabled == that.enabled
                && showBorder == that.showBorder
                && showScaleBar == that.showScaleBar
                && showNorthArrow == that.showNorthArrow
                && showTitleBlock == that.showTitleBlock
                && getTheme() == that.getTheme()
                && Objects.equals(getCustomTitle(), that.getCustomTitle())
                && Objects.equals(getSubtitle(), that.getSubtitle());
    }

    @Override
    public int hashCode() {
        return Objects.hash(enabled, showBorder, showScaleBar, showNorthArrow, showTitleBlock,
                getTheme(), getCustomTitle(), getSubtitle());
    }
}
