import dev.waterdog.waterdogpe.network.connection.codec.batch.BatchFlags;
import dev.waterdog.waterdogpe.network.connection.codec.batch.BedrockBatchEncoder;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;

import org.cloudburstmc.netty.channel.TransportChannel;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.*;

public final class BatchParity {
    private static final class Limited extends EmbeddedChannel implements TransportChannel {
        private int limit;

        Limited() {
            super(new BedrockBatchEncoder());
        }

        public int maxMessageSize() {
            return limit;
        }

        public long getPing() {
            return 0;
        }
    }

    private static int trial;

    private static void check(boolean yes, String message) {
        if (!yes) throw new AssertionError("case " + trial + " " + message);
    }

    private static byte[] prefix(int n) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (n >= 128) {
            b.write(128 | (n & 127));
            n >>>= 7;
        }
        b.write(n);
        return b.toByteArray();
    }

    private record Packet(
            ByteBuf data, BedrockPacketWrapper wrapper, int reader, int writer, int type) {}

    public static void main(String[] args) throws Exception {
        Random random = new Random(0x5A17BEEF);
        MessageDigest trace = MessageDigest.getInstance("SHA-256");
        int[] edges = {1, 2, 126, 127, 128, 129, 255, 256, 1023, 16382, 16383, 16384, 16385};
        int[] limits = {64, 130, 512, 1024, 1472, 8192, 16640, 65536, 1024000};
        int packetCount = 0, batches = 0, splits = 0;
        long bytes = 0;
        Limited channel = new Limited();
        try {
            for (trial = 0; trial < 5000; trial++) {
                channel.limit = limits[trial % limits.length];
                int limit = channel.limit - channel.limit / 64;
                boolean skip = random.nextBoolean();
                BedrockBatchWrapper input = BedrockBatchWrapper.newInstance();
                if (skip) input.setFlag(BatchFlags.SKIP_QUEUE);
                List<Packet> packets = new ArrayList<>();
                List<byte[]> groups = new ArrayList<>();
                List<Integer> counts = new ArrayList<>();
                ByteArrayOutputStream group = new ByteArrayOutputStream();
                int count = 0;
                for (int p = 0, n = 1 + random.nextInt(14); p < n; p++) {
                    int length =
                            random.nextBoolean()
                                    ? 1 + random.nextInt(1800)
                                    : edges[random.nextInt(edges.length)];
                    byte[] data = new byte[length];
                    random.nextBytes(data);
                    byte[] size = prefix(length);
                    if (count > 0 && group.size() + length + size.length > limit) {
                        groups.add(group.toByteArray());
                        counts.add(count);
                        group.reset();
                        count = 0;
                    }
                    group.writeBytes(size);
                    group.writeBytes(data);
                    count++;
                    int type = random.nextInt(8);
                    int offset =
                            switch (type) {
                                case 0 -> 0;
                                case 6 -> 1;
                                case 7 -> 7;
                                default -> 5;
                            };
                    int reserve = type < 2 ? 0 : (type == 6 ? 1 : 5);
                    ByteBuf buffer =
                            random.nextBoolean()
                                    ? channel.alloc().directBuffer(length + offset)
                                    : Unpooled.buffer(length + offset);
                    for (int j = 0; j < offset; j++) buffer.writeByte(0xBA);
                    buffer.writeBytes(data).readerIndex(offset);
                    if (type == 3) buffer = buffer.asReadOnly();
                    if (type == 4) buffer.retain();
                    BedrockPacketWrapper packet = BedrockPacketWrapper.create();
                    packet.setPacketBuffer(buffer);
                    packet.setReservedPrefixBytes((byte) reserve);
                    if (type == 5) packet.retain();
                    input.addPacket(packet);
                    packets.add(new Packet(buffer, packet, offset, offset + length, type));
                }
                groups.add(group.toByteArray());
                counts.add(count);
                if (groups.size() > 1) splits++;
                check(channel.writeOutbound(input), "no output");
                List<BedrockBatchWrapper> outputs = new ArrayList<>();
                int index = 0;
                for (int i = 0; i < groups.size(); i++) {
                    BedrockBatchWrapper batch = channel.readOutbound();
                    check(batch != null, "batch missing");
                    outputs.add(batch);
                    check(batch.hasFlag(BatchFlags.SKIP_QUEUE) == skip, "flags");
                    check(batch.getPackets().size() == counts.get(i), "split count");
                    for (BedrockPacketWrapper p : batch.getPackets())
                        check(p == packets.get(index++).wrapper(), "packet order");
                    byte[] actual = new byte[batch.getUncompressed().readableBytes()];
                    batch.getUncompressed().readBytes(actual);
                    check(Arrays.equals(actual, groups.get(i)), "framing");
                    trace.update(prefix(actual.length));
                    trace.update((byte) (skip ? 1 : 0));
                    trace.update(actual);
                    bytes += actual.length;
                    batches++;
                }
                check(channel.readOutbound() == null, "extra batch");
                check(index == packets.size(), "packet count");
                for (Packet p : packets) {
                    check(
                            p.data.readerIndex() == p.reader && p.data.writerIndex() == p.writer,
                            "indices");
                    if (p.type != 2 && p.type != 6) {
                        for (int i = 0; i < p.reader; i++)
                            check(p.data.getUnsignedByte(i) == 0xBA, "shared prefix changed");
                    }
                }
                outputs.forEach(BedrockBatchWrapper::release);
                for (Packet p : packets) {
                    if (p.type == 4) check(p.data.release(), "buffer owner");
                    if (p.type == 5) check(p.wrapper.release(), "wrapper owner");
                    check(p.data.refCnt() == 0 && p.wrapper.refCnt() == 0, "references");
                    packetCount++;
                }
            }
        } finally {
            channel.finishAndReleaseAll();
        }
        System.out.printf(
                "cases=%d packets=%d splitCases=%d outputBatches=%d bytes=%d trace=%s%n",
                trial,
                packetCount,
                splits,
                batches,
                bytes,
                HexFormat.of().formatHex(trace.digest()));
    }
}
