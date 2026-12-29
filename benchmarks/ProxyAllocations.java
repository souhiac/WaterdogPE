import com.sun.management.ThreadMXBean;
import dev.waterdog.waterdogpe.network.connection.codec.batch.BedrockBatchEncoder;
import dev.waterdog.waterdogpe.network.connection.codec.client.ClientPacketQueue;
import dev.waterdog.waterdogpe.network.connection.peer.ProxiedBedrockPeer;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.common.util.VarInts;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.IntSupplier;

import static org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec.MAX_LENGTH_PREFIX_BYTES;

/** Standalone JDK 21 microbenchmark, deliberately outside the runtime and JUnit class paths. */
public final class ProxyAllocations {
    private static final ThreadMXBean THREADS = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final int RUNS = 7;
    private static final int PACKETS = Integer.getInteger("count", 16);
    private static final int PAYLOAD = 96;
    private static volatile Object escape;
    private static String filter;

    public static void main(String[] args) {
        if (args.length > 0)
            filter = args[0];
        if (THREADS == null || !THREADS.isThreadAllocatedMemorySupported())
            throw new IllegalStateException("Thread allocation counters are required");

        THREADS.setThreadAllocatedMemoryEnabled(true);
        var channel = new EmbeddedChannel();
        var peer = new ProxiedBedrockPeer(channel, null, null, null);
        var encoder = new EmbeddedChannel(new BedrockBatchEncoder());
        try {
            measure("queue-construction", 20_000, () -> {
                escape = new ClientPacketQueue();
                return 1;
            });
            measure("empty-peer-flush", 50_000, () -> {
                BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
                peer.sendPacket(batch);
                if (channel.readOutbound() != batch)
                    throw new AssertionError("Unexpected peer output");
                batch.release();
                return 1;
            });
            measure("local-batch", 10_000, () -> encode(encoder, MAX_LENGTH_PREFIX_BYTES));
            measure("forwarded-batch", 10_000, () -> encode(encoder, (byte) 0));
        } finally {
            channel.finishAndReleaseAll();
            encoder.finishAndReleaseAll();
        }
    }

    private static int encode(EmbeddedChannel channel, byte reserved) {
        BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
        for (int i = 0; i < PACKETS; i++) {
            BedrockPacketWrapper packet = BedrockPacketWrapper.create();
            ByteBuf buffer = channel.alloc().buffer(PAYLOAD + reserved);
            buffer.setIndex(reserved, reserved);
            buffer.writeZero(PAYLOAD);
            packet.setPacketBuffer(buffer);
            packet.setReservedPrefixBytes(reserved);
            batch.addPacket(packet);
        }
        channel.writeOutbound(batch);
        BedrockBatchWrapper result = channel.readOutbound();
        try {
            ByteBuf bytes = result.getUncompressed();
            int size = bytes.readableBytes();
            if (size != PACKETS * (PAYLOAD + VarInts.sizeOfUnsignedInt(PAYLOAD)))
                throw new AssertionError("Unexpected batch length");
            return size;
        } finally {
            result.release();
        }
    }

    private static void measure(String name, int iterations, IntSupplier workload) {
        if (filter != null && !name.equals(filter))
            return;

        long[] nanos = new long[RUNS];
        long[] bytes = new long[RUNS];
        for (int run = -3; run < RUNS; run++) {
            long sum = 0;
            long allocated = THREADS.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int i = 0; i < iterations; i++)
                sum += workload.getAsInt();

            long elapsed = System.nanoTime() - start;
            long used = THREADS.getCurrentThreadAllocatedBytes() - allocated;
            if (run >= 0) {
                bytes[run] = used;
                nanos[run] = elapsed;
            }
            if (sum == 0)
                throw new AssertionError("No work performed");
        }
        Arrays.sort(nanos);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT, "%s,%.1f,%.1f%n", name,
                (double) nanos[RUNS / 2] / iterations, (double) bytes[RUNS / 2] / iterations);
    }
}
