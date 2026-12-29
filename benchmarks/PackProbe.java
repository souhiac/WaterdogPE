import dev.waterdog.waterdogpe.packs.types.ZipResourcePack;
import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Standalone JDK 21 benchmark checking every chunk against the original ZIP bytes. */
public class PackProbe {
    private static final ThreadMXBean THREADS = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final BufferPoolMXBean DIRECT = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)
            .stream().filter(pool -> "direct".equals(pool.getName())).findFirst().orElseThrow();
    private static final int CHUNK = 100 * 1024;
    private static final class Pack extends ZipResourcePack implements AutoCloseable {
        int sizes;

        Pack(Path file) throws IOException {
            super(file);
        }

        @Override
        public long getPackSize() {
            sizes++;
            return super.getPackSize();
        }
    }

    private static void measure(String mode, Pack pack, byte[] file) throws Exception {
        int count = (file.length + CHUNK - 1) / CHUNK;
        int[] order = new int[count];
        int idx = 0;
        for (int base = 0; base < count; base += 100) {
            for (int j = base + 1; j < Math.min(base + 100, count); j++) order[idx++] = j;
            order[idx++] = base;
        }
        long[] times = new long[9], allocations = new long[9];
        for (int round = -3; round < 9; round++) {
            long elapsed = 0, bytes = 0;
            pack.sizes = 0;
            for (int chunk : order) {
                int offset = chunk * CHUNK;
                long allocated = THREADS.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                byte[] result = pack.getChunk(offset, CHUNK);
                elapsed += System.nanoTime() - start;
                bytes += THREADS.getCurrentThreadAllocatedBytes() - allocated;
                if (!Arrays.equals(file, offset, Math.min(file.length, offset + CHUNK), result, 0, result.length))
                    throw new AssertionError("Wrong chunk " + chunk);
            }
            if (round >= 0) {
                times[round] = elapsed;
                allocations[round] = bytes;
            }
        }
        Arrays.sort(times);
        Arrays.sort(allocations);
        System.out.printf(Locale.ROOT, "mode=%s fileBytes=%d chunks=%d sizeCalls=%d heapBytes=%d ms=%.3f%n",
                mode, file.length, count, pack.sizes, allocations[4], times[4] / 1e6);
    }

    public static void main(String[] args) throws Exception {
        Path path = Files.createTempFile(Path.of("."), "waterdog-pack-probe-", ".zip");
        try {
            byte[] data = new byte[8 * 1024 * 1024 + 313];
            new Random(977).nextBytes(data);
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
                zip.setLevel(0);
                ZipEntry entry = new ZipEntry("file.bin");
                entry.setTime(1_700_000_000_000L);
                zip.putNextEntry(entry);
                zip.write(data);
                zip.closeEntry();
            }
            byte[] reference = Files.readAllBytes(path);
            try (Pack pack = new Pack(path)) {
                measure("uncached", pack, reference);
                long before = DIRECT.getMemoryUsed();
                pack.saveToCache();
                System.out.printf("directBytes=%d cachedCapacity=%d%n", DIRECT.getMemoryUsed() - before, pack.getCachedPack().capacity());
                measure("cached", pack, reference);
            }
        } finally {
            Files.deleteIfExists(path);
        }
    }
}
