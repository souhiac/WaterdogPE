package dev.waterdog.waterdogpe.network.connection.codec.client;

import dev.waterdog.waterdogpe.network.connection.codec.batch.BatchFlags;
import dev.waterdog.waterdogpe.network.connection.peer.ProxiedBedrockPeer;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.NetworkStackLatencyPacket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

final class ClientPacketQueueTest {
    private final EmbeddedChannel channel = new EmbeddedChannel();

    @AfterEach
    void close() {
        this.channel.finishAndReleaseAll();
    }

    @Test
    void sendsPendingPacketsBeforeTheForwardedBatchWithoutCopyingItsFlags() {
        this.channel.pipeline().addLast(new ClientPacketQueue());
        var probe = new NetworkStackLatencyPacket();
        BedrockPacketWrapper packet = BedrockPacketWrapper.create();
        packet.getFlags().add(BatchFlags.SKIP_QUEUE);
        BedrockBatchWrapper forwarded = BedrockBatchWrapper.newInstance();

        this.channel.write(probe);
        this.channel.write(packet);
        packet.release();
        this.channel.writeAndFlush(forwarded);

        BedrockBatchWrapper queued = this.channel.readOutbound();
        try {
            assertEquals(2, queued.getPackets().size());
            assertSame(probe, queued.getPackets().get(0).getPacket());
            assertSame(packet, queued.getPackets().get(1));
            assertFalse(queued.hasFlag(BatchFlags.SKIP_QUEUE));
            assertFalse(queued.isModified());
            assertSame(forwarded, this.channel.readOutbound());
            assertNull(this.channel.readOutbound());
        } finally {
            queued.release();
            forwarded.release();
        }
        assertEquals(0, packet.refCnt());
    }

    @Test
    void scheduledFlushSendsOnlyPendingDataAndCloseReleasesTheTail() {
        this.channel.freezeTime();
        this.channel.pipeline().addLast(new ClientPacketQueue());
        this.channel.pipeline().fireChannelActive();
        this.channel.advanceTimeBy(50, TimeUnit.MILLISECONDS);
        this.channel.runScheduledPendingTasks();
        assertNull(this.channel.readOutbound());

        var probe = new NetworkStackLatencyPacket();
        this.channel.writeAndFlush(probe);
        this.channel.advanceTimeBy(49, TimeUnit.MILLISECONDS);
        this.channel.runScheduledPendingTasks();
        assertNull(this.channel.readOutbound());
        this.channel.advanceTimeBy(1, TimeUnit.MILLISECONDS);
        this.channel.runScheduledPendingTasks();
        BedrockBatchWrapper batch = this.channel.readOutbound();
        try {
            assertEquals(1, batch.getPackets().size());
            assertSame(probe, batch.getPackets().get(0).getPacket());
        } finally {
            batch.release();
        }

        BedrockPacketWrapper tail = BedrockPacketWrapper.create();
        tail.setPacketBuffer(Unpooled.buffer().writeByte(42));
        this.channel.write(tail);
        tail.release();
        assertEquals(1, tail.refCnt());
        this.channel.close();
        assertEquals(0, tail.refCnt());
        this.channel.advanceTimeBy(100, TimeUnit.MILLISECONDS);
        this.channel.runScheduledPendingTasks();
        assertNull(this.channel.readOutbound());
    }

    @Test
    void emptyPeerFlushDoesNotSwallowTheNextQueuedProbe() {
        this.channel.freezeTime();
        var peer = new ProxiedBedrockPeer(this.channel, null, null, null);
        BedrockBatchWrapper first = BedrockBatchWrapper.newInstance();
        peer.sendPacket(first);
        assertSame(first, this.channel.readOutbound());
        first.release();
        assertNull(this.channel.readOutbound());

        var probe = new NetworkStackLatencyPacket();
        peer.sendPacket(0, 0, probe);
        BedrockBatchWrapper next = BedrockBatchWrapper.newInstance();
        peer.sendPacket(next);
        BedrockBatchWrapper queued = this.channel.readOutbound();
        try {
            assertSame(probe, queued.getPackets().get(0).getPacket());
            assertSame(next, this.channel.readOutbound());
        } finally {
            queued.release();
            next.release();
        }
        this.channel.advanceTimeBy(100, TimeUnit.MILLISECONDS);
        this.channel.runScheduledPendingTasks();
        assertNull(this.channel.readOutbound());

        peer.sendPacket(0, 0, probe);
        this.channel.advanceTimeBy(100, TimeUnit.MILLISECONDS);
        this.channel.runScheduledPendingTasks();
        BedrockBatchWrapper last = this.channel.readOutbound();
        try {
            assertSame(probe, last.getPackets().get(0).getPacket());
        } finally {
            last.release();
        }
        assertNull(this.channel.readOutbound());
    }
}
