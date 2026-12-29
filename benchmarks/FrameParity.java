import dev.waterdog.waterdogpe.network.connection.codec.batch.BedrockBatchEncoder;
import dev.waterdog.waterdogpe.network.connection.codec.batch.RakNetFrameCodec;
import dev.waterdog.waterdogpe.network.connection.codec.compression.ProxiedCompressionCodec;

import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;

import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.*;
import org.cloudburstmc.protocol.common.util.Zlib;

import java.security.MessageDigest;
import java.util.*;

public final class FrameParity {
    public static void main(String[] args) throws Exception {
        for (BatchCompression compression :
                List.of(
                        new ZlibCompression(Zlib.RAW),
                        new SnappyCompression(),
                        new NoopCompression())) {
            Random random = new Random(31652);
            int[] sizes = {1, 2, 63, 126, 127, 128, 255, 256, 1412, 16383, 16384, 102400};
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int count = 0;
            long total = 0;
            EmbeddedChannel channel =
                    new EmbeddedChannel(
                            new RakNetFrameCodec(),
                            new ProxiedCompressionCodec(
                                    new SimpleCompressionStrategy(compression), true),
                            new BedrockBatchEncoder());
            try {
                for (int i = 0; i < 960; i++) {
                    int size = sizes[i % sizes.length];
                    int reserved = 5;
                    ByteBuf data = channel.alloc().directBuffer(reserved + size);
                    data.setIndex(reserved, reserved);
                    byte[] content = new byte[size];
                    if ((i / sizes.length) % 2 == 0) random.nextBytes(content);
                    data.writeBytes(content);
                    var packet = BedrockPacketWrapper.create();
                    packet.setPacketBuffer(data);
                    packet.setReservedPrefixBytes((byte) reserved);
                    var batch = BedrockBatchWrapper.newInstance();
                    batch.addPacket(packet);
                    if (!channel.writeOutbound(batch)) throw new AssertionError("no batch");
                    ByteBuf wire = channel.readOutbound();
                    try {
                        int length = wire.readableBytes();
                        if (wire.getUnsignedByte(wire.readerIndex()) != 0xfe)
                            throw new AssertionError("frame");
                        byte[] bytes = new byte[length];
                        wire.getBytes(wire.readerIndex(), bytes);
                        for (int shift = 0; shift < 32; shift += 8)
                            digest.update((byte) (length >>> shift));
                        digest.update(bytes);
                        total += length;
                        count++;
                    } finally {
                        wire.release();
                    }
                    if (data.refCnt() != 0 || packet.refCnt() != 0 || batch.refCnt() != 0)
                        throw new AssertionError("ownership");
                    if (channel.readOutbound() != null) throw new AssertionError("extra packet");
                }
            } finally {
                channel.finishAndReleaseAll();
            }
            System.out.printf(
                    "%s count=%d total=%d trace=%s%n",
                    compression.getClass().getSimpleName(),
                    count,
                    total,
                    HexFormat.of().formatHex(digest.digest()));
        }
    }
}
