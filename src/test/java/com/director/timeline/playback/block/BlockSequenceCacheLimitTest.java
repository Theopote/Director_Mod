package com.director.timeline.playback.block;
import com.director.timeline.model.TimelineClip;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class BlockSequenceCacheLimitTest {
    @Test void evictsLeastRecentlyUsedWhenTotalBlockCountExceedsBudget() throws Exception {
        com.director.core.DirectorServices.initialize();
        var type=TimelineClipBlockController.class;
        var constructor=type.getDeclaredConstructor(); constructor.setAccessible(true);
        var controller=constructor.newInstance();
        var field=type.getDeclaredField("sequenceCacheByClip");field.setAccessible(true);
        @SuppressWarnings("unchecked") var map=(java.util.Map<TimelineClip,Object>)field.get(controller);
        var cacheType=Class.forName(type.getName()+"$ClipSequenceCache");
        var ctor=cacheType.getDeclaredConstructor();ctor.setAccessible(true);
        var entries=cacheType.getDeclaredField("entries");entries.setAccessible(true);
        var a=new TimelineClip("a",0,1,0);var b=new TimelineClip("b",0,1,0);var c=new TimelineClip("c",0,1,0);
        for(var clip:java.util.List.of(a,b,c)) {
            var cache=ctor.newInstance();entries.set(cache,java.util.Collections.nCopies(400_000,null));map.put(clip,cache);
        }
        map.get(a);
        var enforce=type.getDeclaredMethod("enforceClipCacheLimit");enforce.setAccessible(true);enforce.invoke(controller);
        assertEquals(2,map.size());assertTrue(map.containsKey(a));assertTrue(map.containsKey(c));assertFalse(map.containsKey(b));
    }
}
