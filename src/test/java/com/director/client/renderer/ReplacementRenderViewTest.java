package com.director.client.renderer;

import java.lang.reflect.Proxy;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.LightType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplacementRenderViewTest {
    @Test void masksPlannedBlockEntitiesAndDelegatesNeighborsLightAndColor() {
        var pos=new BlockPos(25000001,64,-25000001);
        var world=(BlockRenderView) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{BlockRenderView.class},(proxy,method,args)->switch(method.getName()) {
                    case "getBlockState", "getBlockEntity" -> {
                        assertEquals(pos.up(),args[0]);
                        yield null;
                    }
                    case "getLightLevel" -> 7;
                    case "getColor" -> 0x123456;
                    default -> throw new AssertionError(method);
                });
        // Presence alone masks block entities. No registry bootstrap required.
        var view=new ReplacementRenderView(world,java.util.Collections.<BlockPos,BlockState>singletonMap(pos,null));
        assertNull(view.getBlockEntity(pos.mutableCopy()));
        assertNull(view.getBlockEntity(pos.up()));
        assertNull(view.getBlockState(pos.up()));
        assertEquals(7,view.getLightLevel(LightType.BLOCK,pos));
        assertEquals(0x123456,view.getColor(pos,null));
    }
}
