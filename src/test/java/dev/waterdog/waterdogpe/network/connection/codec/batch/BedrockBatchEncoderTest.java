/*
 * Copyright 2026 WaterdogTEAM
 * Licensed under the GNU General Public License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.gnu.org/licenses/old-licenses/gpl-2.0.html
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.waterdog.waterdogpe.network.connection.codec.batch;

import dev.waterdog.waterdogpe.network.connection.codec.packet.BedrockPacketCodec;
import dev.waterdog.waterdogpe.network.connection.codec.packet.BedrockPacketCodec_v3;
import dev.waterdog.waterdogpe.network.protocol.ProtocolVersion;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.cloudburstmc.netty.channel.TransportChannel;
import org.cloudburstmc.protocol.bedrock.PacketDirection;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.UnknownPacket;
import org.cloudburstmc.protocol.common.util.VarInts;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec.MAX_LENGTH_PREFIX_BYTES;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BedrockBatchEncoderTest {

    private static BedrockBatchWrapper batch(int... lengths) {
        BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
        for (int length : lengths) {
            BedrockPacketWrapper packet = BedrockPacketWrapper.create();
            packet.setPacketBuffer(Unpooled.buffer(length).writeZero(length));
            batch.addPacket(packet);
        }
        return batch;
    }

    // A transport taking messages of up to 1,024,000 bytes, of which batches leave a 64th for compression
    private static final int MAX_MESSAGE_SIZE = 1_024_000;
    private static final int MAX_BATCH_SIZE = 1_008_000;

    private static List<BedrockBatchWrapper> encode(BedrockBatchWrapper batch) {
        return encode(new TransportEmbeddedChannel(new BedrockBatchEncoder()), batch);
    }

    private static List<BedrockBatchWrapper> encode(EmbeddedChannel channel, BedrockBatchWrapper batch) {
        channel.writeOutbound(batch);
        List<BedrockBatchWrapper> encoded = new ArrayList<>();
        BedrockBatchWrapper next;
        while ((next = channel.readOutbound()) != null) {
            encoded.add(next);
        }
        assertFalse(channel.finish());
        return encoded;
    }

    private static void assertPacketCounts(List<BedrockBatchWrapper> encoded, int maxBatchSize, int... packetCounts) {
        try {
            assertEquals(packetCounts.length, encoded.size());
            for (int i = 0; i < packetCounts.length; i++) {
                BedrockBatchWrapper batch = encoded.get(i);
                assertEquals(packetCounts[i], batch.getPackets().size());
                if (packetCounts[i] > 1) {
                    assertTrue(batch.getUncompressed().readableBytes() <= maxBatchSize);
                }
            }
        } finally {
            encoded.forEach(BedrockBatchWrapper::release);
        }
    }

    @Test
    void keepsABatchWithinTheLimitWhole() {
        assertPacketCounts(encode(batch(1, 2, 3)), MAX_BATCH_SIZE, 3);
    }

    @Test
    void splitsABatchOverTheLimit() {
        int[] lengths = new int[10];
        Arrays.fill(lengths, 300_000);
        assertPacketCounts(encode(batch(lengths)), MAX_BATCH_SIZE, 3, 3, 3, 1);
    }

    @Test
    void sendsAnOversizedPacketAlone() {
        assertPacketCounts(encode(batch(16, MAX_BATCH_SIZE + 1, 16)), MAX_BATCH_SIZE, 1, 1, 1);
    }

    @Test
    void leavesBatchesWholeWithoutATransportLimit() {
        int[] lengths = new int[10];
        Arrays.fill(lengths, 300_000);
        assertPacketCounts(encode(new EmbeddedChannel(new BedrockBatchEncoder()), batch(lengths)), Integer.MAX_VALUE, 10);
    }

    @Test
    void keepsFlagsOnSplitBatches() {
        BedrockBatchWrapper batch = batch(MAX_BATCH_SIZE, 16);
        batch.setFlag(BatchFlags.SKIP_QUEUE);
        List<BedrockBatchWrapper> encoded = encode(batch);
        try {
            assertEquals(2, encoded.size());
            encoded.forEach(split -> assertTrue(split.hasFlag(BatchFlags.SKIP_QUEUE)));
        } finally {
            encoded.forEach(BedrockBatchWrapper::release);
        }
    }

    // Encoded sizes on both sides of where the length prefix grows by a byte
    private static final int[] PREFIX_BOUNDARIES = {1, 127, 128, 16383, 16384};

    private static final BedrockCodec CODEC = ProtocolVersion.latest().getDefaultCodec();

    // A packet the proxy encoded itself, with the packet codec leaving room for the length prefix
    private static BedrockPacketWrapper localPacket(int size) {
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.attr(PacketDirection.ATTRIBUTE).set(PacketDirection.SERVER_BOUND);
        BedrockPacketCodec codec = new BedrockPacketCodec_v3();
        channel.pipeline().addLast(codec);
        codec.setCodecHelper(CODEC, CODEC.createHelper());

        // Packet id 1 takes a one byte header, the payload makes up the rest
        UnknownPacket packet = new UnknownPacket();
        packet.setPacketId(1);
        packet.setPayload(Unpooled.wrappedBuffer(filled(size - 1)));

        BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
        batch.addPacket(BedrockPacketWrapper.create(0, 0, 0, packet, null));
        channel.writeOutbound(batch);
        BedrockBatchWrapper encoded = channel.readOutbound();
        BedrockPacketWrapper wrapper = encoded.getPackets().get(0).retain();
        encoded.release();
        assertFalse(channel.finish());

        assertEquals(size, wrapper.getPacketBuffer().readableBytes());
        assertEquals(MAX_LENGTH_PREFIX_BYTES, wrapper.getPacketBuffer().readerIndex());
        assertEquals(MAX_LENGTH_PREFIX_BYTES, wrapper.getReservedPrefixBytes());
        return wrapper;
    }

    private static BedrockPacketWrapper packetOf(ByteBuf buffer) {
        BedrockPacketWrapper packet = BedrockPacketWrapper.create();
        packet.setPacketBuffer(buffer);
        return packet;
    }

    private static byte[] filled(int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++) {
            bytes[i] = (byte) (i * 31 + size);
        }
        return bytes;
    }

    // Each packet behind its length, built apart from the encoder under test
    private static byte[] framed(List<BedrockPacketWrapper> packets) {
        ByteBuf expected = Unpooled.buffer();
        for (BedrockPacketWrapper packet : packets) {
            ByteBuf message = packet.getPacketBuffer();
            VarInts.writeUnsignedInt(expected, message.readableBytes());
            expected.writeBytes(message, message.readerIndex(), message.readableBytes());
        }
        byte[] bytes = ByteBufUtil.getBytes(expected);
        expected.release();
        return bytes;
    }

    // Encodes the packets and checks the bytes, that the packet buffers are left as they were and all get freed
    private static void assertEncodes(EmbeddedChannel channel, List<BedrockPacketWrapper> packets) {
        byte[] expected = framed(packets);
        List<ByteBuf> buffers = packets.stream().map(BedrockPacketWrapper::getPacketBuffer).toList();
        List<Integer> readerIndexes = buffers.stream().map(ByteBuf::readerIndex).toList();
        List<Integer> writerIndexes = buffers.stream().map(ByteBuf::writerIndex).toList();

        BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
        packets.forEach(batch::addPacket);
        List<BedrockBatchWrapper> encoded = encode(channel, batch);
        ByteBuf actual = Unpooled.buffer();
        try {
            encoded.forEach(split -> {
                ByteBuf uncompressed = split.getUncompressed();
                actual.writeBytes(uncompressed, uncompressed.readerIndex(), uncompressed.readableBytes());
            });
            assertArrayEquals(expected, ByteBufUtil.getBytes(actual));
            for (int i = 0; i < buffers.size(); i++) {
                assertEquals(readerIndexes.get(i), buffers.get(i).readerIndex());
                assertEquals(writerIndexes.get(i), buffers.get(i).writerIndex());
            }
        } finally {
            actual.release();
            encoded.forEach(BedrockBatchWrapper::release);
        }
        buffers.forEach(buffer -> assertEquals(0, buffer.refCnt()));
    }

    @Test
    void compatibilityModeSupportsPluginsThatInspectComponentsBeforeCompression() {
        List<Integer> observed = new ArrayList<>();
        ChannelOutboundHandlerAdapter plugin = new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                BedrockBatchWrapper batch = (BedrockBatchWrapper) message;
                CompositeByteBuf data = (CompositeByteBuf) batch.getUncompressed();
                observed.add(data.numComponents());
                context.write(message, promise);
            }
        };
        assertEncodes(new EmbeddedChannel(plugin, new BedrockBatchEncoder(false)), List.of(localPacket(128)));
        assertEquals(List.of(1), observed);
    }

    @Test
    void optInKeepsTheLocalFrameAliveWhenAPluginRetainsItsBytes() {
        for (int length : PREFIX_BOUNDARIES) {
            BedrockPacketWrapper packet = localPacket(length);
            byte[] expected = framed(List.of(packet));
            ByteBuf original = packet.getPacketBuffer();
            int reader = original.readerIndex();
            BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
            batch.addPacket(packet);
            BedrockBatchWrapper encoded = encode(new EmbeddedChannel(new BedrockBatchEncoder(true)), batch).get(0);
            ByteBuf frame = encoded.getUncompressed().retain();
            try {
                assertFalse(frame instanceof CompositeByteBuf);
                assertEquals(reader, original.readerIndex());
            } finally {
                encoded.release();
            }
            try {
                assertArrayEquals(expected, ByteBufUtil.getBytes(frame));
            } finally {
                frame.release();
            }
            assertEquals(0, original.refCnt());
        }
    }

    @Test
    void optInKeepsSharedForwardedAndSplitPacketsComposite() {
        BedrockPacketWrapper shared = localPacket(128);
        shared.retain();
        try {
            BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
            batch.addPacket(shared);
            assertComposite(batch, 1);
        } finally {
            shared.release();
        }
        assertComposite(batch(128), 1);
        BedrockBatchWrapper split = BedrockBatchWrapper.newInstance();
        split.addPacket(localPacket(MAX_BATCH_SIZE));
        split.addPacket(localPacket(128));
        assertComposite(split, 2);
    }

    private static void assertComposite(BedrockBatchWrapper batch, int count) {
        var channel = new TransportEmbeddedChannel(new BedrockBatchEncoder(true));
        var results = encode(channel, batch);
        try {
            assertEquals(count, results.size());
            results.forEach(result -> assertInstanceOf(CompositeByteBuf.class, result.getUncompressed()));
        } finally {
            results.forEach(BedrockBatchWrapper::release);
        }
    }

    @Test
    void usesOneComponentForEachLocallyEncodedPacket() {
        BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
        batch.addPacket(localPacket(127));
        batch.addPacket(localPacket(128));
        BedrockBatchWrapper result = encode(batch).get(0);
        try {
            var bytes = assertInstanceOf(CompositeByteBuf.class, result.getUncompressed());
            assertEquals(2, bytes.numComponents());
        } finally {
            result.release();
        }
    }

    @Test
    void framesExclusiveLocalPacketsBeforeSharingThemWithSplitBatches() {
        BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
        batch.addPacket(localPacket(MAX_BATCH_SIZE));
        batch.addPacket(localPacket(128));
        List<BedrockBatchWrapper> results = encode(batch);
        try {
            assertEquals(2, results.size());
            for (BedrockBatchWrapper result : results) {
                var bytes = assertInstanceOf(CompositeByteBuf.class, result.getUncompressed());
                assertEquals(1, bytes.numComponents());
            }
        } finally {
            results.forEach(BedrockBatchWrapper::release);
        }
    }

    @Test
    void framesLocalPacketsByteForByte() {
        for (int size : PREFIX_BOUNDARIES) {
            assertEncodes(new EmbeddedChannel(new BedrockBatchEncoder()), List.of(localPacket(size)));
        }
        List<BedrockPacketWrapper> packets = Arrays.stream(PREFIX_BOUNDARIES)
                .mapToObj(BedrockBatchEncoderTest::localPacket)
                .toList();
        assertEncodes(new EmbeddedChannel(new BedrockBatchEncoder()), packets);
    }

    @Test
    void framesMixedBuffersWithoutTouchingUnownedPrefixes() {
        for (int size : PREFIX_BOUNDARIES) {
            byte[] bytes = filled(size + MAX_LENGTH_PREFIX_BYTES);

            ByteBuf bare = Unpooled.buffer().writeBytes(bytes, 0, size);
            ByteBuf offset = Unpooled.buffer().writeBytes(bytes).readerIndex(MAX_LENGTH_PREFIX_BYTES);
            ByteBuf readOnlySource = Unpooled.buffer().writeBytes(bytes).readerIndex(MAX_LENGTH_PREFIX_BYTES);
            BedrockPacketWrapper readOnly = packetOf(readOnlySource.asReadOnly());
            readOnly.setReservedPrefixBytes(MAX_LENGTH_PREFIX_BYTES);
            BedrockPacketWrapper shared = localPacket(size);
            ByteBuf sharedBuffer = shared.getPacketBuffer().retain();
            byte[] sharedPrefix = ByteBufUtil.getBytes(sharedBuffer, 0, MAX_LENGTH_PREFIX_BYTES);

            // Held so the prefixes can still be read once the encoder is done
            offset.retain();
            readOnlySource.retain();
            try {
                byte[] expectedPrefix = Arrays.copyOf(bytes, MAX_LENGTH_PREFIX_BYTES);
                List<BedrockPacketWrapper> packets = List.of(localPacket(size), packetOf(bare), packetOf(offset),
                        readOnly, shared, localPacket(size));
                byte[] expected = framed(packets);
                BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
                packets.forEach(batch::addPacket);

                BedrockBatchWrapper encoded = encode(new EmbeddedChannel(new BedrockBatchEncoder()), batch).get(0);
                try {
                    assertArrayEquals(expected, ByteBufUtil.getBytes(encoded.getUncompressed()));
                    assertEquals(0, bare.readerIndex());
                    assertEquals(size, bare.writerIndex());
                    for (ByteBuf buffer : List.of(offset, readOnlySource)) {
                        assertEquals(MAX_LENGTH_PREFIX_BYTES, buffer.readerIndex());
                        assertEquals(bytes.length, buffer.writerIndex());
                        assertArrayEquals(expectedPrefix, ByteBufUtil.getBytes(buffer, 0, MAX_LENGTH_PREFIX_BYTES));
                    }
                    assertEquals(MAX_LENGTH_PREFIX_BYTES, sharedBuffer.readerIndex());
                    assertEquals(MAX_LENGTH_PREFIX_BYTES + size, sharedBuffer.writerIndex());
                    assertArrayEquals(sharedPrefix, ByteBufUtil.getBytes(sharedBuffer, 0, MAX_LENGTH_PREFIX_BYTES));
                } finally {
                    encoded.release();
                }
                assertEquals(0, bare.refCnt());
                assertEquals(1, offset.refCnt());
                assertEquals(1, readOnlySource.refCnt());
                assertEquals(1, sharedBuffer.refCnt());
            } finally {
                offset.release();
                readOnlySource.release();
                sharedBuffer.release();
            }
        }
    }

    @Test
    void framesLocalPacketsByteForByteWhenSplitAtTheLimit() {
        // The two length prefixes take 3 bytes each
        int half = MAX_BATCH_SIZE / 2 - 3;
        for (int extra = -1; extra <= 1; extra++) {
            List<BedrockPacketWrapper> packets = List.of(localPacket(half), localPacket(half + extra));
            BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
            packets.forEach(packet -> batch.addPacket(packet.retain()));
            if (extra > 0)
                assertPacketCounts(encode(batch), MAX_BATCH_SIZE, 1, 1);
            else
                assertPacketCounts(encode(batch), MAX_BATCH_SIZE, 2);

            assertEncodes(new TransportEmbeddedChannel(new BedrockBatchEncoder()), packets);
        }
    }

    private static final class TransportEmbeddedChannel extends EmbeddedChannel implements TransportChannel {
        TransportEmbeddedChannel(ChannelHandler... handlers) {
            super(handlers);
        }

        @Override
        public int maxMessageSize() {
            return MAX_MESSAGE_SIZE;
        }

        @Override
        public long getPing() {
            return 0;
        }
    }
}
