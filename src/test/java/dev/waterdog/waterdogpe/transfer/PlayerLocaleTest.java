package dev.waterdog.waterdogpe.transfer;

import com.google.gson.JsonObject;
import dev.waterdog.waterdogpe.command.SimpleCommandMap;
import dev.waterdog.waterdogpe.command.defaults.ServerCommand;
import dev.waterdog.waterdogpe.network.connection.codec.compression.CompressionType;
import dev.waterdog.waterdogpe.network.connection.peer.BedrockServerSession;
import dev.waterdog.waterdogpe.network.protocol.handler.downstream.ConnectedDownstreamHandler;
import dev.waterdog.waterdogpe.network.protocol.handler.ProxyBatchBridge;
import dev.waterdog.waterdogpe.network.protocol.Signals;
import org.cloudburstmc.protocol.bedrock.PacketDirection;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import dev.waterdog.waterdogpe.player.ProxiedPlayer;
import dev.waterdog.waterdogpe.utils.config.LangConfig;
import dev.waterdog.waterdogpe.utils.config.PlayerLanguage;
import dev.waterdog.waterdogpe.utils.types.TextContainer;
import dev.waterdog.waterdogpe.utils.types.TranslationContainer;
import org.cloudburstmc.protocol.bedrock.data.command.CommandData;
import org.cloudburstmc.protocol.bedrock.packet.AvailableCommandsPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.cloudburstmc.protocol.common.PacketSignal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlayerLocaleTest {
    @TempDir Path temp;

    @Test
    void sameContainerRendersPerConnectionWithoutChangingLoginDataOrPluginText() throws IOException {
        try (TransferTestHarness h = new TransferTestHarness()) {
            configure(h);
            var failure = new TranslationContainer("waterdog.downstream.transfer.failed", "private host", "private detail");
            String literal = "§ePlugin {%0} 東京";
            for (String code : PlayerLanguage.supportedCodes()) {
                var player = player(h, code);
                var session = player.getConnection();
                String expected = player.getPlayerLanguage().builtin(failure.getMessage());
                assertEquals(code, player.getPlayerLanguage().getCode());
                player.sendMessage(failure);
                player.sendMessage(literal);
                player.sendMessage(new TranslationContainer("custom.key", "Alice"));
                player.disconnect(failure);
                var sent = ArgumentCaptor.forClass(BedrockPacket.class);
                verify(session, times(3)).sendPacket(sent.capture());
                var packets = sent.getAllValues().stream().map(TextPacket.class::cast).toList();
                assertEquals(List.of(expected, literal, "Plugin Alice"), packets.stream().map(TextPacket::getMessage).toList());
                assertTrue(packets.stream().allMatch(p -> p.getType() == TextPacket.Type.RAW));
                verify(session).disconnect(expected);
                assertEquals(code, player.getLoginData().getClientData().get("LanguageCode").getAsString());
            }
            assertEquals("Connection failed", failure.getTranslated());
        }
    }

    @Test
    void disconnectHonoursPluginProvidedTranslation() throws IOException {
        try (TransferTestHarness h = new TransferTestHarness()) {
            configure(h);
            var player = player(h, "fr_FR");
            player.disconnect(new TranslationContainer("custom.key") {
                @Override
                public String getTranslated() {
                    return "Custom message";
                }
            });
            verify(player.getConnection()).disconnect("Custom message");
        }
    }

    @Test
    void commandsAreTranslatedAfterPluginsCaptureCanonicalData() throws IOException {
        try (TransferTestHarness h = new TransferTestHarness()) {
            configure(h);
            var player = player(h, "fr_FR");
            player.setAdmin(true);
            var map = new SimpleCommandMap(h.proxy, "/");
            var server = new ServerCommand();
            map.registerCommand(server);
            when(h.proxy.getCommandMap()).thenReturn(map);
            when(h.config.injectCommands()).thenReturn(true);
            var canonical = server.getCommandData();
            var other = new CommandData("server", "Backend", canonical.getFlags(), canonical.getPermission(),
                    canonical.getAliases(), canonical.getSubcommands(), canonical.getOverloads());
            var captured = new ArrayList<CommandData>();
            player.getPluginPacketHandlers().add((packet, direction) -> {
                captured.addAll(((AvailableCommandsPacket) packet).getCommands());
                return PacketSignal.UNHANDLED;
            });
            var connection = h.newDownstream(h.newServer("backend"));
            when(connection.getPlayer()).thenReturn(player);
            var handler = new ConnectedDownstreamHandler(player, connection);
            var bridge = new ProxyBatchBridge(null, null, handler, PacketDirection.SERVER_BOUND);
            var packet = new AvailableCommandsPacket();
            packet.getCommands().add(other);
            var batch = BedrockBatchWrapper.create(0, packet);
            bridge.onBedrockBatch(connection, batch);
            var display = (AvailableCommandsPacket) batch.getPackets().get(0).getPacket();
            assertEquals(List.of(other, canonical), captured);
            assertEquals(captured, packet.getCommands());
            assertSame(other, display.getCommands().get(0));
            assertSame(canonical, server.getCommandData());
            assertSame(canonical, captured.get(1));
            String expected = player.getPlayerLanguage().builtin("waterdog.command.server.description");
            assertEquals(expected, display.getCommands().get(1).getDescription());
            assertEquals("waterdog.player.transfer", server.getPermission());
            assertEquals("Transfer yourself or a player to another server", canonical.getDescription());
            assertSame(display, player.localizeCommands(display));
            assertEquals(2, packet.getCommands().size());
            var refresh = new AvailableCommandsPacket();
            refresh.getCommands().addAll(captured);
            assertEquals(display.getCommands(), player.localizeCommands(refresh).getCommands());
            assertEquals(captured, refresh.getCommands());
            assertSame(other, refresh.getCommands().get(0));
            assertEquals(expected, server.getDescriptionFor(player));
            batch.release(batch.refCnt());

            player.getPluginPacketHandlers().add((ignored, direction) -> Signals.CANCEL);
            var cancelled = new AvailableCommandsPacket();
            var dropped = BedrockBatchWrapper.create(0, cancelled);
            bridge.onBedrockBatch(connection, dropped);
            assertTrue(dropped.getPackets().isEmpty());
            assertSame(canonical, cancelled.getCommands().get(0));
            dropped.release();
        }
    }

    private void configure(TransferTestHarness h) throws IOException {
        Path path = temp.resolve("lang.ini");
        try (var source = getClass().getResourceAsStream("/lang.ini")) {
            assertNotNull(source);
            Files.copy(source, path);
        }
        var config = new LangConfig(path.toFile());
        config.getTransactionMap().put("waterdog.downstream.transfer.failed", "Connection failed");
        config.getTransactionMap().put("custom.key", "Plugin {%0}");
        when(h.proxy.getLanguageConfig()).thenReturn(config);
        doCallRealMethod().when(h.proxy).translate(any(TextContainer.class));
    }

    private ProxiedPlayer player(TransferTestHarness h, String code) {
        var client = new JsonObject();
        client.addProperty("LanguageCode", code);
        when(h.loginData.getClientData()).thenReturn(client);
        var session = mock(BedrockServerSession.class);
        var peer = h.upstream.getPeer();
        when(session.getPeer()).thenReturn(peer);
        when(session.isConnected()).thenReturn(true);
        return new ProxiedPlayer(h.proxy, session, CompressionType.ZLIB, h.loginData);
    }
}
