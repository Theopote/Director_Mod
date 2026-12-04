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
}
