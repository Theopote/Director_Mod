package com.director.core.container.visibility;

import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import org.junit.jupiter.api.Test;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

class VisibilityTaskBudgetTest {
    @Test void waitingTasksDoNotBlockReadyTasksOrSpin() throws Exception {
        var service = new ContainerVisibilityService(null);
        var firstWaiting = new FakeTask(service, false);
        var secondWaiting = new FakeTask(service, false);
        var ready = new FakeTask(service, true);
        var enqueue = ContainerVisibilityService.class.getDeclaredMethod(
                "enqueueOrRun", ContainerVisibilityService.VisibilityTask.class);
        enqueue.setAccessible(true);
        enqueue.invoke(service, firstWaiting);
        enqueue.invoke(service, secondWaiting);
        enqueue.invoke(service, ready);

        assertEquals(4, service.processPendingTasks(5, Long.MAX_VALUE));
        assertTrue(ready.finished);
        assertEquals(1, ready.calls);
        assertEquals(2, firstWaiting.calls);
        assertEquals(2, secondWaiting.calls);
    }

    private static class FakeTask extends ContainerVisibilityService.VisibilityTask {
        final boolean ready;
        int calls;
        boolean finished;

        FakeTask(ContainerVisibilityService service, boolean ready) {
            service.super(new Container("task"), null, new BlockStore(),
                    Collections.emptyList(), ContainerVisibilityService.TaskKind.HIDE, "hide");
            this.ready = ready;
        }

        @Override boolean isForCurrentServerWorld() { return true; }
        @Override int process(int budget, long deadline) { calls++; return ready ? 1 : 0; }
        @Override boolean isComplete() { return ready && calls > 0; }
        @Override int remaining() { return isComplete() ? 0 : 1; }
        @Override void finish() { finished = true; }
    }

    @Test void permanentFailureQuarantinesTheContainerInsteadOfReportingSuccess() throws Exception {
        var service = new ContainerVisibilityService(null);
        var taskClass = Class.forName(ContainerVisibilityService.class.getName() + "$VisibilityTask");
        var kind = Class.forName(ContainerVisibilityService.class.getName() + "$TaskKind").getEnumConstants()[0];
        var constructor = taskClass.getDeclaredConstructors()[0]; constructor.setAccessible(true);
        var task = constructor.newInstance(service, new Container("failed"), null, new BlockStore(),
                java.util.List.of(net.minecraft.util.math.BlockPos.ORIGIN), kind, "hide");
        var process = taskClass.getDeclaredMethod("process", int.class, long.class); process.setAccessible(true);
        var isComplete = taskClass.getDeclaredMethod("isComplete"); isComplete.setAccessible(true);
        var finish = taskClass.getDeclaredMethod("finish"); finish.setAccessible(true);

        assertEquals(1, process.invoke(task, 1, Long.MAX_VALUE));
        assertTrue((boolean) isComplete.invoke(task));
        assertEquals(0, service.diagnostics().quarantined());

        finish.invoke(task);

        assertEquals(1, service.diagnostics().quarantined());
    }

    @Test void panelTaskRetainsItsCursorWhenDeadlineExpiresAndResumesWithinCountBudget() throws Exception {
        var service = new ContainerVisibilityService(null);
        var taskClass = Class.forName(ContainerVisibilityService.class.getName() + "$VisibilityTask");
        var kind = Class.forName(ContainerVisibilityService.class.getName() + "$TaskKind").getEnumConstants()[0];
        var constructor = taskClass.getDeclaredConstructors()[0]; constructor.setAccessible(true);
        // Null entries exercise the real task cursor without requiring a running Minecraft world.
        var task = constructor.newInstance(service, new Container("large"), null, new BlockStore(),
                Collections.nCopies(10000, null), kind, "hide");
        var process = taskClass.getDeclaredMethod("process", int.class, long.class); process.setAccessible(true);
        var remaining = taskClass.getDeclaredMethod("remaining"); remaining.setAccessible(true);
        assertEquals(0, process.invoke(task, 10000, 0L));
        assertEquals(10000, remaining.invoke(task));
        assertEquals(7, process.invoke(task, 7, Long.MAX_VALUE));
        assertEquals(9993, remaining.invoke(task));
        assertEquals(0, process.invoke(task, 10000, 0L));
        assertEquals(9993, remaining.invoke(task));
        assertEquals(9993, process.invoke(task, 10000, Long.MAX_VALUE));
        assertEquals(0, remaining.invoke(task));
    }
}
