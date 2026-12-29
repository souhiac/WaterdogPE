/*
 * Copyright 2023 WaterdogTEAM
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

package dev.waterdog.waterdogpe.network.connection.codec.client;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ScheduledFuture;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;

import java.util.concurrent.TimeUnit;

public class ClientPacketQueue extends ChannelDuplexHandler {
    public static final String NAME = "client-packet-queue";
    private static final int TICK_MILLIS = 50;

    // Writes, flushes and close run on the same handler executor. Only allocate a batch for queued packets.
    private BedrockBatchWrapper pending;
    private ScheduledFuture<?> tickFuture;
    private boolean closed;

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        this.tickFuture = ctx.executor().scheduleAtFixedRate(
                () -> this.onTick(ctx), TICK_MILLIS, TICK_MILLIS, TimeUnit.MILLISECONDS);
        super.channelActive(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        this.closed = true;
        if (this.tickFuture != null) { // null if the channel closed before ever going active
            this.tickFuture.cancel(false);
            this.tickFuture = null;
        }
        ReferenceCountUtil.safeRelease(this.pending);
        this.pending = null;
        super.channelInactive(ctx);
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        if (this.closed) {
            // Queue won't drain again; let Netty fail+release rather than enqueue (would leak).
            ctx.write(msg, promise);
            return;
        }
        if (msg instanceof BedrockPacket packet) {
            this.enqueue(BedrockPacketWrapper.create(0, 0, 0, ReferenceCountUtil.retain(packet), null));
        } else if (msg instanceof BedrockPacketWrapper packet) {
            this.enqueue(packet.retain());
        } else if (msg instanceof BedrockBatchWrapper) {
            this.onTick(ctx);
            ctx.write(msg, promise);
        } else {
            ctx.write(msg, promise);
        }
    }

    private void enqueue(BedrockPacketWrapper packet) {
        if (this.pending == null)
            this.pending = BedrockBatchWrapper.newInstance();

        // Preserve the original queue's flag handling. addPacket would propagate individual packet flags.
        this.pending.getPackets().add(packet);
    }

    private void onTick(ChannelHandlerContext ctx) {
        BedrockBatchWrapper batch = this.pending;
        if (batch == null)
            return;

        // Detach before writing because the outbound pipeline can re-enter this handler.
        this.pending = null;
        ctx.writeAndFlush(batch);
    }
}
