/*
 * Copyright 2022 WaterdogTEAM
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

import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageEncoder;
import org.cloudburstmc.netty.channel.TransportChannel;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.common.util.VarInts;

import java.nio.ByteOrder;
import java.util.List;

import static org.cloudburstmc.protocol.bedrock.netty.codec.batch.BedrockBatchEncoder.addPrefixed;
import static org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec.MAX_LENGTH_PREFIX_BYTES;

public class BedrockBatchEncoder extends MessageToMessageEncoder<BedrockBatchWrapper> {
    public static final String NAME = "bedrock-batch-encoder";

    // Plugins can install Netty handlers before compression and expect a CompositeByteBuf.
    private static final boolean FAST_SINGLE_PACKET_BATCHES = Boolean.parseBoolean(System.getProperty(
            "waterdog.fastSinglePacketBatches", System.getenv("WATERDOG_FAST_SINGLE_PACKET_BATCHES")));
    private final boolean fastSinglePacketBatches;

    public BedrockBatchEncoder() {
        this(FAST_SINGLE_PACKET_BATCHES);
    }

    BedrockBatchEncoder(boolean fastSinglePacketBatches) {
        this.fastSinglePacketBatches = fastSinglePacketBatches;
    }

    @Override
    protected void encode(ChannelHandlerContext ctx, BedrockBatchWrapper msg, List<Object> out) {
        if (!msg.isModified() && (msg.getCompressed() != null || msg.getUncompressed() != null)) {
            out.add(msg.retain());
            return;
        }

        List<BedrockPacketWrapper> packets = msg.getPackets();
        int maxBatchSize = maxBatchSize(ctx);
        int start = 0;
        int size = 0;
        for (int i = 0; i < packets.size(); i++) {
            int length = encodedLength(packets.get(i));
            if (i > start && size + length > maxBatchSize) {
                out.add(split(ctx, msg, packets.subList(start, i)));
                start = i;
                size = 0;
            }
            size += length;
        }

        if (start == 0) {
            msg.setUncompressed(this.fastSinglePacketBatches && packets.size() == 1
                    ? single(ctx, packets) : concat(ctx, packets));
            out.add(msg.retain());
        } else {
            out.add(split(ctx, msg, packets.subList(start, packets.size())));
        }
    }

    /**
     * Encoded bytes a batch may hold before the remaining packets go out in another, or {@link Integer#MAX_VALUE} for
     * no limit. A batch travels as one message, which may be no larger than the transport allows, so this leaves a
     * little room for compression and encryption to grow it. A larger single packet still goes alone.
     */
    private static int maxBatchSize(ChannelHandlerContext ctx) {
        if (!(ctx.channel() instanceof TransportChannel channel)) {
            return Integer.MAX_VALUE;
        }
        int maxMessageSize = channel.maxMessageSize();
        return maxMessageSize - maxMessageSize / 64;
    }

    // A batch of its own for some of the packets, keeping the flags of the batch they came in
    private static BedrockBatchWrapper split(ChannelHandlerContext ctx, BedrockBatchWrapper msg,
                                             List<BedrockPacketWrapper> packets) {
        BedrockBatchWrapper batch = BedrockBatchWrapper.newInstance();
        try {
            // Frame before retaining the wrappers for the child batch, while local packets are still exclusive.
            batch.setUncompressed(concat(ctx, packets));
            for (BedrockPacketWrapper packet : packets)
                batch.addPacket(packet.retain());

            batch.getFlags().addAll(msg.getFlags());
            return batch.retain();
        } finally {
            batch.release();
        }
    }

    // Keep split and forwarded batches on the same path as the released encoder.
    private static ByteBuf single(ChannelHandlerContext ctx, List<BedrockPacketWrapper> packets) {
        BedrockPacketWrapper packet = packets.get(0);
        ByteBuf buffer = packet.getPacketBuffer();
        int reserved = packet.getReservedPrefixBytes();
        if (reserved > 0 && buffer.readerIndex() == reserved && buffer.isDirect() && !buffer.isReadOnly()
                && buffer.refCnt() == 1 && packet.refCnt() == 1 && buffer.order() == ByteOrder.BIG_ENDIAN) {
            int length = buffer.readableBytes();
            int prefix = VarInts.sizeOfUnsignedInt(length);
            if (prefix <= reserved) {
                int offset = reserved - prefix;
                VarInts.setUnsignedInt(buffer, offset, length);
                return buffer.retainedSlice(offset, prefix + length);
            }
        }
        return concat(ctx, packets);
    }

    private static ByteBuf concat(ChannelHandlerContext ctx, List<BedrockPacketWrapper> packets) {
        CompositeByteBuf buf = ctx.alloc().compositeDirectBuffer(packets.size() * 2);
        try {
            for (int i = 0; i < packets.size(); i++) {
                BedrockPacketWrapper packet = packets.get(i);
                ByteBuf message = packet.getPacketBuffer();
                int reserved = packet.getReservedPrefixBytes();
                if (reserved > 0 && !message.isReadOnly() && message.refCnt() == 1 && packet.refCnt() == 1) {
                    addPrefixed(ctx, buf, message, reserved);
                    continue;
                }

                // A forwarded slice may start inside another packet. Keep its header and indices independent.
                ByteBuf header = ctx.alloc().ioBuffer(MAX_LENGTH_PREFIX_BYTES);
                VarInts.writeUnsignedInt(header, message.readableBytes());
                buf.addComponent(true, header);
                buf.addComponent(true, message.retainedSlice());
            }
            return buf.retain();
        } finally {
            buf.release();
        }
    }

    private static int encodedLength(BedrockPacketWrapper packet) {
        ByteBuf message = packet.getPacketBuffer();
        if (message == null) {
            throw new IllegalArgumentException("BedrockPacket is not encoded");
        }
        return VarInts.sizeOfUnsignedInt(message.readableBytes()) + message.readableBytes();
    }
}
