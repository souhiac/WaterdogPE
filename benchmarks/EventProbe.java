import com.sun.management.ThreadMXBean;
import dev.waterdog.waterdogpe.event.Event;
import dev.waterdog.waterdogpe.event.EventHandler;
import dev.waterdog.waterdogpe.event.EventPriority;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;

/** Standalone JDK 21 benchmark for synchronous dispatch with a reused event. */
public class EventProbe {
    private static final int ITERATIONS = 200_000;
    private static volatile int sink;

    private static final class Sample extends Event {
        int calls;
    }

    public static void main(String[] args) {
        ThreadMXBean meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        EventHandler handler = new EventHandler(Sample.class, null);
        measure(meter, handler, 0);
        handler.subscribe(event -> ((Sample) event).calls++, EventPriority.NORMAL);
        measure(meter, handler, 1);
        for (EventPriority priority : EventPriority.values()) {
            if (priority != EventPriority.NORMAL) {
                handler.subscribe(event -> ((Sample) event).calls++, priority);
            }
        }
        measure(meter, handler, EventPriority.values().length);
    }

    private static void measure(ThreadMXBean meter, EventHandler handler, int listeners) {
        Sample sample = new Sample();
        long[] times = new long[9];
        long[] allocations = new long[9];
        for (int round = -8; round < times.length; round++) {
            sample.calls = 0;
            long bytes = meter.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int i = 0; i < ITERATIONS; i++) {
                handler.handle(sample);
            }
            long elapsed = System.nanoTime() - start;
            bytes = meter.getCurrentThreadAllocatedBytes() - bytes;
            sink = sample.calls;
            if (sample.calls != ITERATIONS * listeners) {
                throw new AssertionError("Unexpected callback count");
            }
            if (round >= 0) {
                times[round] = elapsed;
                allocations[round] = bytes;
            }
        }
        Arrays.sort(times);
        Arrays.sort(allocations);
        System.out.printf(Locale.ROOT, "listeners=%d bytes=%.2f ns=%.2f%n", listeners,
                allocations[4] / (double) ITERATIONS, times[4] / (double) ITERATIONS);
    }
}
