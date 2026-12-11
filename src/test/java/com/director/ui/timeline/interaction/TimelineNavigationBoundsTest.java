package com.director.ui.timeline.interaction;
import com.director.timeline.model.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class TimelineNavigationBoundsTest {
    @Test void viewportWidthIsDeductedFromScrollLimit() throws Exception {
        var viewport=new TimelineViewportState();var model=new TimelineModel(viewport,false);model.setDuration(10);
        var handler=new TimelineNavigationHandler(model,viewport);
        var width=TimelineNavigationHandler.class.getDeclaredField("contentWidth");width.setAccessible(true);width.setFloat(handler,500);
        var set=TimelineNavigationHandler.class.getDeclaredMethod("setScrollXClamped",float.class);set.setAccessible(true);set.invoke(handler,100000f);
        assertEquals(Math.max(0,model.getDuration()*viewport.getPixelsPerSecond()+200-500),viewport.getScrollX(),.001);
    }
    @Test void realNavigationEntrypointsRefreshViewportWidth() throws Exception {
        var viewport=new TimelineViewportState();var model=new TimelineModel(viewport,false);model.setDuration(10);
        var handler=new TimelineNavigationHandler(model,viewport);
        var set=TimelineNavigationHandler.class.getDeclaredMethod("setScrollXClamped",float.class);set.setAccessible(true);
        handler.fitToView(500);set.invoke(handler,100000f);
        assertEquals(Math.max(0,10*viewport.getPixelsPerSecond()+200-500),viewport.getScrollX(),.001);
        handler.ensurePlayheadVisible(0,300,10);set.invoke(handler,100000f);
        assertEquals(Math.max(0,10*viewport.getPixelsPerSecond()+200-300),viewport.getScrollX(),.001);
    }
    @Test void wheelZoomAndMiddlePanMoveTheViewport() {
        var viewport=new TimelineViewportState();var model=new TimelineModel(viewport,false);model.setDuration(20);
        var handler=new TimelineNavigationHandler(model,viewport);
        handler.pan(-80f,-40f);
        assertEquals(80f,viewport.getScrollX(),.001);
        assertEquals(40f,viewport.getScrollY(),.001);
        float before=viewport.getPixelsPerSecond();
        handler.zoomByWheel(1f,0f,0f);
        assertTrue(viewport.getPixelsPerSecond()>before);
    }
}
