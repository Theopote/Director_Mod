package com.director.ui.actor.pose;

import com.director.actor.animation.pack.PerformanceTemplate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.director.ui.actor.pose.ActorAssetNavigation.*;

class ActorAssetNavigationTest {
    @Test void revisitingPagesPreservesEachSubpageAndResetClearsThem() {
        var nav=new ActorAssetNavigation();
        assertEquals(View.LIBRARY,nav.current());
        nav.visit(Page.PERFORMANCE);
        assertEquals(View.SOLO,nav.current());
        nav.select(View.DUET);
        nav.visit(Page.CROWD);
        assertEquals(View.STAGE,nav.current());
        nav.select(View.CAST);
        nav.visit(Page.PACKS);
        assertEquals(View.TRANSFER,nav.current());
        nav.select(View.INSTALLED);
        nav.visit(Page.PERFORMANCE);
        assertEquals(View.DUET,nav.current());
        nav.visit(Page.CROWD);
        assertEquals(View.CAST,nav.current());
        nav.visit(Page.PACKS);
        assertEquals(View.INSTALLED,nav.current());
        nav.request(View.CAST);
        nav.reset();
        nav.applyRequest();
        assertEquals(View.LIBRARY,nav.current());
        nav.visit(Page.CROWD);
        assertEquals(View.STAGE,nav.current());
    }

    @Test void loadingTemplatesDefersNavigationAndResetsScrollOnlyOnce() {
        var nav=new ActorAssetNavigation();
        for (var kind:PerformanceTemplate.Kind.values()) {
            nav.select(View.INSTALLED);
            nav.request(kind);
            assertEquals(View.INSTALLED,nav.current());
            nav.applyRequest();
            assertEquals(kind==PerformanceTemplate.Kind.ENSEMBLE?View.ENSEMBLE:kind==PerformanceTemplate.Kind.SOLO?View.SOLO:kind==PerformanceTemplate.Kind.DUET?View.DUET:kind==PerformanceTemplate.Kind.CAST?View.CAST:View.STAGE,nav.current());
            assertTrue(nav.consumeReset());
            nav.applyRequest();
            assertFalse(nav.consumeReset());
            nav.visit(Page.PACKS);
            assertEquals(View.INSTALLED,nav.current());
        }
    }

    @Test void explicitShortcutsOverrideRememberedViews() {
        var nav=new ActorAssetNavigation();
        nav.select(View.INSTALLED);
        nav.request(View.TRANSFER);
        nav.applyRequest();
        assertEquals(View.TRANSFER,nav.current());
        nav.request(View.LIBRARY);
        nav.applyRequest();
        assertEquals(View.LIBRARY,nav.current());
        nav.visit(Page.PACKS);
        assertEquals(View.TRANSFER,nav.current());
    }

    @Test void responsiveRowsAccountForLabelWidthsAndSpacing() {
        assertEquals(4,columns(304,70,8,4));
        assertEquals(2,columns(303,70,8,4));
        assertEquals(2,columns(148,70,8,4));
        assertEquals(1,columns(147,70,8,4));
        assertEquals(1,columns(0,70,8,4));
        assertEquals(2,columns(500,120,8,2));
    }
}
