package dev.waterdog.waterdogpe.utils.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.buffer.Unpooled;
import dev.waterdog.waterdogpe.network.protocol.ProtocolVersion;
import org.cloudburstmc.protocol.bedrock.data.DisconnectFailReason;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class PlayerLanguageTest {
    private static final String FAILURE = "waterdog.downstream.transfer.failed";
    private static final String KICK = "waterdog.downstream.kicked";
    private static final List<String> CONNECTION_KEYS = List.of("waterdog.server.shutdown",
            "waterdog.downstream.initial.connect", "waterdog.downstream.connected", "waterdog.downstream.connecting",
            FAILURE, "waterdog.downstream.transfer.cancelled", KICK, "waterdog.downstream.down",
            "waterdog.no.initial.server", "waterdog.connected.fallback");
    private static final Pattern TOKENS = Pattern.compile("\\{%\\d+}|§.");

    @Test
    void exactBedrockVariantsAndDeliberateFallbacks() {
        assertEquals(29, PlayerLanguage.supportedCodes().size());
        for (String code : PlayerLanguage.supportedCodes()) {
            assertEquals(code, select(code).getCode());
        }
        var aliases = Map.of("FR-ca", "fr_CA", "Fr-Be", "fr_FR", " pt-pt ", "pt_PT", "es-MX", "es_MX",
                "zh_hk", "zh_TW", "zh-CN", "zh_CN", "en_gb", "en_GB", "fr", "fr_FR", "ja", "ja_JP", "de-AT", "de_DE");
        aliases.forEach((code, expected) -> assertSame(select(expected), select(code)));
        assertSame(PlayerLanguage.ENGLISH, PlayerLanguage.from(null));
        for (String json : List.of("null", "true", "42", "{}", "[]")) {
            JsonObject data = new JsonObject();
            data.add("LanguageCode", JsonParser.parseString(json));
            assertSame(PlayerLanguage.ENGLISH, PlayerLanguage.from(data));
        }
        for (String value : List.of("", " ", "../fr_FR", "fr_FR.ini", "xx_XY", "1a_US", "a".repeat(4096))) {
            assertSame(PlayerLanguage.ENGLISH, select(value));
        }
    }

    @Test
    void everyCataloguePreservesKeysFormattingCommandNamesAndManagedPrivacy() throws IOException {
        var english = resource("en_US");
        assertEquals(134, english.size());
        for (String code : PlayerLanguage.supportedCodes()) {
            var language = select(code);
            var messages = resource(code);
            assertEquals(english.keySet(), messages.keySet(), code);
            for (String key : english.stringPropertyNames()) {
                String value = messages.getProperty(key);
                String reference = english.getProperty(key);
                String context = code + " " + key;
                assertFalse(value.isBlank(), context);
                assertFalse(key.endsWith(".permission") || key.endsWith(".permission.other"), context);
                assertEquals(tokens(reference), tokens(value), context);
                if (key.endsWith(".usage") && reference.contains("<")) {
                    assertEquals(reference.split(" ")[0], value.split(" ")[0], context);
                }
                if (PlayerLanguage.isEnabled()) {
                    assertEquals(value, language.builtin(key), context);
                }
            }
            for (String key : CONNECTION_KEYS) {
                String template = messages.getProperty(key);
                if (KICK.equals(key)) {
                    assertEquals("{%0}", template);
                } else {
                    assertFalse(template.contains("{%"), key);
                }
            }
        }
    }

    @Test
    void templatesAreSinglePassAndGlobalOverridesWin(@TempDir Path temp) throws IOException {
        Path config = temp.resolve("lang.ini");
        Files.writeString(config, FAILURE + "=Connection failed\n" + KICK + "={%0}\n");
        var global = new LangConfig(config.toFile());
        var french = select("fr_FR");
        String expected = PlayerLanguage.isEnabled() ? "Échec de la connexion" : "Connection failed";
        assertEquals(expected, french.render(global, FAILURE, "internal", "details"));
        assertEquals("§c{%1} $\\東京\nÀ bientôt", french.render(global, KICK, "§c{%1} $\\東京\nÀ bientôt", "details"));
        assertEquals("B|{%1}|B", PlayerLanguage.format("{%1}|{%0}|{%1}", "{%1}", "B"));
        global.getTransactionMap().put(FAILURE, "Custom outage notice");
        assertEquals("Custom outage notice", french.render(global, FAILURE));
        global.getTransactionMap().remove(FAILURE);
        assertEquals(expected, french.render(global, FAILURE, "internal", "details"));
        assertEquals("plugin.unknown", french.render(global, "plugin.unknown"));
        global.getTransactionMap().put("plugin.user", "Hello {%0}");
        assertEquals("Hello Ana", french.render(global, "plugin.user", "Ana"));
    }

    @Test
    void concurrentPlayersShareOnlyImmutableTranslations() {
        var codes = PlayerLanguage.supportedCodes();
        var expected = codes.stream().map(code -> select(code).builtin(FAILURE)).toList();
        IntStream.range(0, 29000).parallel().forEach(i -> {
            int index = i % codes.size();
            assertEquals(expected.get(index), select(codes.get(index)).builtin(FAILURE));
        });
    }

    @Test
    void connectionMessagesRoundTripAcrossAllBundledCodecs() throws Exception {
        var buffer = Unpooled.buffer();
        try {
            for (var version : ProtocolVersion.values()) {
                var codec = version.getDefaultCodec();
                var writer = codec.createHelper();
                var reader = codec.createHelper();
                int textId = codec.getPacketDefinition(TextPacket.class).getId();
                int kickId = codec.getPacketDefinition(DisconnectPacket.class).getId();
                for (String code : PlayerLanguage.supportedCodes()) {
                    var language = select(code);
                    for (String key : CONNECTION_KEYS) {
                        String value = language.builtin(key, "§eMaintenance {%1} — 東京\nÀ bientôt", "internal");
                        var chat = new TextPacket();
                        chat.setType(TextPacket.Type.RAW);
                        chat.setXuid("");
                        chat.setMessage(value);
                        codec.tryEncode(writer, buffer.clear(), chat);
                        var text = (TextPacket) codec.tryDecode(reader, buffer, textId, PacketRecipient.CLIENT);
                        assertEquals(TextPacket.Type.RAW, text.getType());
                        assertEquals(value, text.getMessage());
                        assertFalse(buffer.isReadable());
                        var kick = new DisconnectPacket();
                        kick.setKickMessage(value);
                        kick.setReason(DisconnectFailReason.DISCONNECTED);
                        codec.tryEncode(writer, buffer.clear(), kick);
                        var result = (DisconnectPacket) codec.tryDecode(reader, buffer, kickId, PacketRecipient.CLIENT);
                        assertEquals(value, result.getKickMessage());
                        assertFalse(buffer.isReadable());
                    }
                }
            }
        } finally {
            buffer.release();
        }
    }

    private static PlayerLanguage select(String tag) {
        var data = new JsonObject();
        data.addProperty("LanguageCode", tag);
        return PlayerLanguage.from(data);
    }

    private static Properties resource(String code) throws IOException {
        var values = new Properties();
        try (var input = PlayerLanguage.class.getResourceAsStream("/waterdog/lang/" + code + ".ini")) {
            assertNotNull(input);
            values.load(new InputStreamReader(input, StandardCharsets.UTF_8));
        }
        return values;
    }

    private static List<String> tokens(String text) {
        return TOKENS.matcher(text).results().map(MatchResult::group).sorted().toList();
    }
}
