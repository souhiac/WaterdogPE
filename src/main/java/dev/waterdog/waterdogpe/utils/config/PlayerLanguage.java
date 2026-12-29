package dev.waterdog.waterdogpe.utils.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.waterdog.waterdogpe.ProxyServer;
import dev.waterdog.waterdogpe.command.CommandSender;
import dev.waterdog.waterdogpe.player.ProxiedPlayer;
import dev.waterdog.waterdogpe.utils.types.TranslationContainer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Immutable catalogues shared by all sessions. Client input never selects a file path. */
public final class PlayerLanguage {
    private static final List<String> CODES = List.of(
            "en_US", "en_GB", "de_DE", "es_ES", "es_MX", "fr_FR", "fr_CA", "it_IT", "ja_JP", "ko_KR",
            "pt_BR", "pt_PT", "ru_RU", "zh_CN", "zh_TW", "nl_NL", "bg_BG", "cs_CZ", "da_DK", "el_GR",
            "fi_FI", "hu_HU", "id_ID", "nb_NO", "pl_PL", "sk_SK", "sv_SE", "tr_TR", "uk_UA");
    private static final Pattern CODE = Pattern.compile("[a-zA-Z]{2}([_-][a-zA-Z]{2})?");
    private static final Pattern ARGUMENT = Pattern.compile("\\{%([0-9]+)}");
    private static final Map<String, String> STOCK = read("/lang.ini");
    private static final Map<String, PlayerLanguage> LANGUAGES = load();
    public static final PlayerLanguage ENGLISH = LANGUAGES.get("en_US");
    private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("waterdog.playerLocales",
            System.getenv().getOrDefault("WATERDOG_PLAYER_LOCALES", "true")));

    private final String code;
    private final Map<String, String> messages;

    private PlayerLanguage(String code) {
        this.code = code;
        this.messages = read("/waterdog/lang/" + code + ".ini");
    }

    public static List<String> supportedCodes() {
        return CODES;
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    public String getCode() {
        return this.code;
    }

    public static PlayerLanguage from(JsonObject clientData) {
        if (clientData == null) {
            return ENGLISH;
        }
        JsonElement element = clientData.get("LanguageCode");
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            return ENGLISH;
        }
        String raw = element.getAsString();
        if (raw.length() > 24) {
            return ENGLISH;
        }
        String tag = raw.trim();
        if (!CODE.matcher(tag).matches()) {
            return ENGLISH;
        }
        String language = tag.substring(0, 2).toLowerCase(Locale.ROOT);
        if (tag.length() == 5) {
            String exact = language + "_" + tag.substring(3).toUpperCase(Locale.ROOT);
            PlayerLanguage match = LANGUAGES.get(exact);
            if (match != null) {
                return match;
            }
            if (exact.equals("zh_HK") || exact.equals("zh_MO")) {
                return LANGUAGES.get("zh_TW");
            }
        }
        // The first variant in CODES is the fallback within its language family.
        for (String code : CODES) {
            if (code.startsWith(language)) {
                return LANGUAGES.get(code);
            }
        }
        return ENGLISH;
    }

    public String diagnostic(String key, String... args) {
        return this.builtin("waterdog.diagnostic." + key, args);
    }

    public static PlayerLanguage forSender(CommandSender sender) {
        return sender instanceof ProxiedPlayer player ? player.getPlayerLanguage() : ENGLISH;
    }

    /** Resolve a built-in message for a command recipient. Console output stays in the server language. */
    public static String text(CommandSender sender, String key, String... args) {
        PlayerLanguage language = forSender(sender);
        return language.render(sender.getProxy().getLanguageConfig(), key, args);
    }

    /** Resolve only Waterdog display keys. All other containers retain the proxy's translation contract. */
    public String translate(ProxyServer proxy, TranslationContainer container) {
        String key = container.getMessage();
        if (!ENGLISH.messages.containsKey(key) || proxy.getLanguageConfig() == null) {
            return proxy.translate(container);
        }
        return this.render(proxy.getLanguageConfig(), key, container.getParams());
    }

    public String render(LangConfig config, String key, String... args) {
        String english = ENGLISH.messages.get(key);
        String configured = config == null ? null : config.getTransaction(key);
        if (english == null) {
            return configured == null ? key : config.translateString(key, args);
        }
        // Preserve the administrator's templates and live plugin overrides. The image ships the
        // short English connection messages. Its fallback must never restore backend parameters.
        if (configured != null && !configured.equals(english)
                && (!ENABLED || this.code.startsWith("en_") || !configured.equals(STOCK.get(key)))) {
            return config.translateString(key, args);
        }
        return format(ENABLED ? this.messages.getOrDefault(key, english) : english, args);
    }

    /** Resolve a language-only string without looking up any values supplied by the player. */
    public String builtin(String key, String... args) {
        String fallback = ENGLISH.messages.getOrDefault(key, key);
        return format(ENABLED ? this.messages.getOrDefault(key, fallback) : fallback, args);
    }

    static String format(String template, String... args) {
        if (args == null || args.length == 0 || !template.contains("{%")) {
            return template;
        }
        Matcher matcher = ARGUMENT.matcher(template);
        StringBuilder text = new StringBuilder(template.length());
        int offset = 0;
        while (matcher.find()) {
            int index = Integer.parseInt(matcher.group(1));
            if (index < args.length) {
                text.append(template, offset, matcher.start()).append(args[index]);
                offset = matcher.end();
            }
        }
        return text.append(template, offset, template.length()).toString();
    }

    private static Map<String, PlayerLanguage> load() {
        Map<String, PlayerLanguage> languages = new HashMap<>();
        for (String code : CODES) {
            languages.put(code, new PlayerLanguage(code));
        }
        return Map.copyOf(languages);
    }

    private static Map<String, String> read(String resource) {
        Map<String, String> messages = new HashMap<>();
        try (InputStream input = PlayerLanguage.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IllegalStateException("Missing language resource " + resource);
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                int separator = line.indexOf('=');
                if (separator <= 0 || line.substring(separator + 1).isBlank()
                        || messages.put(line.substring(0, separator), line.substring(separator + 1)) != null) {
                    throw new IllegalStateException("Invalid or duplicate entry in " + resource + ": " + line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Map.copyOf(messages);
    }
}
