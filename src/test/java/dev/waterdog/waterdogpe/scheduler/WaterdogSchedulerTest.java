package dev.waterdog.waterdogpe.scheduler;

import dev.waterdog.waterdogpe.ProxyServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class WaterdogSchedulerTest {

    private Field instanceField;
    private Object previousInstance;
    private WaterdogScheduler scheduler;
    private int tick;

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        ProxyServer proxy = mock(ProxyServer.class, RETURNS_DEEP_STUBS);
        when(proxy.getConfiguration().getIdleThreads()).thenReturn(1);
        when(proxy.getCurrentTick()).thenAnswer(invocation -> this.tick);

        // The singleton has no reset API: set it aside and restore it afterwards
        this.instanceField = WaterdogScheduler.class.getDeclaredField("instance");
        this.instanceField.setAccessible(true);
        this.previousInstance = this.instanceField.get(null);
        this.instanceField.set(null, null);

        this.scheduler = new WaterdogScheduler(proxy);
    }

    @AfterEach
    void tearDown() throws Exception {
        try {
            if (this.scheduler != null) {
                this.scheduler.getThreadedExecutor().shutdownNow();
                assertTrue(this.scheduler.getThreadedExecutor().awaitTermination(5, TimeUnit.SECONDS));
            }
        } finally {
            if (this.instanceField != null) {
                this.instanceField.set(null, this.previousInstance);
            }
        }
    }

    @Test
    void runsTasksOnceInSubmissionOrder() {
        List<Integer> runs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            int value = i;
            this.scheduler.scheduleTask(() -> runs.add(value), false);
        }

        this.tickThrough(0, 3);

        assertEquals(List.of(0, 1, 2, 3, 4), runs);
    }

    @Test
    void runsOneShotTaskAndNotifiesCancelOnce() {
        RecordingTask task = new RecordingTask();
        TaskHandler<RecordingTask> handler = this.scheduler.scheduleTask(task, false);

        this.tickThrough(0, 3);
        handler.cancel();

        assertEquals(List.of(0), task.runs);
        assertEquals(1, task.cancels);
        assertTrue(handler.isCancelled());
    }

    @Test
    void runsDelayedTaskOnItsTick() {
        RecordingTask task = new RecordingTask();
        this.scheduler.scheduleDelayed(task, 3);

        this.tickThrough(0, 2);
        assertEquals(List.of(), task.runs);
        this.tickThrough(3, 6);

        assertEquals(List.of(3), task.runs);
        assertEquals(1, task.cancels);
    }

    @Test
    void repeatsTaskUntilCancelled() {
        RecordingTask task = new RecordingTask();
        this.scheduler.scheduleRepeating(task, 2);

        this.tickThrough(0, 4);
        assertEquals(0, task.cancels);
        task.cancel();
        task.cancel();
        this.tickThrough(5, 8);

        assertEquals(List.of(0, 2, 4), task.runs);
        assertEquals(1, task.cancels);
    }

    @Test
    void skipsTaskCancelledBeforeItsTurn() {
        RecordingTask delayed = new RecordingTask();
        RecordingTask sameTick = new RecordingTask();
        this.scheduler.scheduleDelayed(delayed, 2);
        this.scheduler.scheduleTask(sameTick::cancel, false);
        this.scheduler.scheduleTask(sameTick, false);
        this.tickThrough(0, 0);
        delayed.cancel();

        this.tickThrough(1, 4);

        assertEquals(List.of(), delayed.runs);
        assertEquals(List.of(), sameTick.runs);
        assertEquals(1, delayed.cancels);
        assertEquals(1, sameTick.cancels);
    }

    @Test
    void runsAsyncTaskOnce() throws InterruptedException {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch ran = new CountDownLatch(1);
        this.scheduler.scheduleAsync(() -> {
            runs.incrementAndGet();
            ran.countDown();
        });

        this.tickThrough(0, 3);
        assertTrue(ran.await(5, TimeUnit.SECONDS));
        this.scheduler.getThreadedExecutor().shutdown();
        assertTrue(this.scheduler.getThreadedExecutor().awaitTermination(5, TimeUnit.SECONDS));

        assertEquals(1, runs.get());
    }

    @Test
    void runsEveryTaskFromConcurrentProducersOnce() throws Exception {
        int producers = 4;
        int tasksPerProducer = 500;
        List<Integer> runs = new ArrayList<>();
        ExecutorService executor = Executors.newFixedThreadPool(producers);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int producer = 0; producer < producers; producer++) {
                int offset = producer * tasksPerProducer;
                Callable<Void> submit = () -> {
                    start.await();
                    for (int i = 0; i < tasksPerProducer; i++) {
                        int value = offset + i;
                        this.scheduler.scheduleTask(() -> runs.add(value), false);
                    }
                    return null;
                };
                futures.add(executor.submit(submit));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }

        this.tickThrough(0, 2);

        assertEquals(producers * tasksPerProducer, runs.size());
        assertEquals(producers * tasksPerProducer, runs.stream().distinct().count());
    }

    private void tickThrough(int from, int to) {
        for (int current = from; current <= to; current++) {
            this.tick = current;
            this.scheduler.onTick(current);
        }
    }

}
