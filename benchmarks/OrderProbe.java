import dev.waterdog.waterdogpe.network.connection.codec.batch.BatchFlags;
import dev.waterdog.waterdogpe.network.connection.codec.client.ClientPacketQueue;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;

import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;

import java.util.*;
import java.util.concurrent.TimeUnit;

public class OrderProbe {
    static int queued, forwarded, flushes, tails;

    static void check(boolean yes) {
        if (!yes) throw new AssertionError("sequence " + queued);
    }

    static void drain(EmbeddedChannel c, List<BedrockPacketWrapper> pending) {
        if (pending.isEmpty()) return;
        BedrockBatchWrapper output = c.readOutbound();
        check(output != null && output.getPackets().size() == pending.size());
        check(!output.hasFlag(BatchFlags.SKIP_QUEUE));
        for (int i = 0; i < pending.size(); i++)
            check(output.getPackets().get(i) == pending.get(i));
        output.release();
        for (var p : pending) check(p.refCnt() == 0);
        pending.clear();
        flushes++;
    }

    public static void main(String[] args) {
        Random random = new Random(792079);
        for (int session = 0; session < 100; session++) {
            var c = new EmbeddedChannel();
            c.freezeTime();
            c.pipeline().addLast(new ClientPacketQueue());
            c.pipeline().fireChannelActive();
            int clock = 0;
            List<BedrockPacketWrapper> pending = new ArrayList<>();
            for (int step = 0; step < 500; step++) {
                int op = random.nextInt(10);
                if (op < 6) {
                    var p = BedrockPacketWrapper.create();
                    p.setPacketBuffer(Unpooled.buffer(4).writeInt(++queued));
                    pending.add(p);
                    c.write(p);
                    p.release();
                } else if (op < 8) {
                    var batch = BedrockBatchWrapper.newInstance();
                    batch.setFlag(BatchFlags.SKIP_QUEUE);
                    c.writeAndFlush(batch);
                    drain(c, pending);
                    check(c.readOutbound() == batch);
                    batch.release();
                    forwarded++;
                } else {
                    int delta = random.nextInt(101);
                    c.advanceTimeBy(delta, TimeUnit.MILLISECONDS);
                    c.runScheduledPendingTasks();
                    if ((clock + delta) / 50 != clock / 50) drain(c, pending);
                    clock += delta;
                }
                check(c.readOutbound() == null);
            }
            c.close().syncUninterruptibly();
            c.advanceTimeBy(150, TimeUnit.MILLISECONDS);
            c.runScheduledPendingTasks();
            check(c.readOutbound() == null);
            for (var p : pending) {
                check(p.refCnt() == 0);
                tails++;
            }
            c.finishAndReleaseAll();
        }
        System.out.printf(
                "sessions=100 steps=50000 queued=%d forwarded=%d flushes=%d releasedOnClose=%d%n",
                queued, forwarded, flushes, tails);
    }
}
