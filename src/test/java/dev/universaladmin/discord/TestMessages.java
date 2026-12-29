package dev.universaladmin.discord;

import dev.universaladmin.localization.LocaleScope;
import dev.universaladmin.localization.MessageKey;
import dev.universaladmin.localization.MessageService;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.configuration.file.YamlConfiguration;

/** The extension's own language files, resolved the way UniversalAdmin does it: the scope's language first, then English. */
final class TestMessages implements MessageService {

    private final Map<String, Map<String, String>> texts = new HashMap<>();

    TestMessages() {
        texts.put("en_US", new TreeMap<>(bundled("en_US")));
        texts.put("de_DE", new TreeMap<>(bundled("de_DE")));
    }

    static Map<String, String> bundled(String locale) {
        YamlConfiguration file = YamlConfiguration.loadConfiguration(new InputStreamReader(
                TestMessages.class.getResourceAsStream("/lang/" + locale + ".yml"), StandardCharsets.UTF_8));
        Map<String, String> result = new TreeMap<>();
        file.getKeys(true).stream().filter(key -> !file.isConfigurationSection(key)).forEach(key -> result.put(key, file.getString(key)));
        return result;
    }

    TestMessages with(String locale, String key, String text) {
        texts.get(locale).put(key, text);
        return this;
    }

    @Override
    public String get(MessageKey key, Object... args) {
        String template = texts.getOrDefault(String.valueOf(LocaleScope.current()), Map.of()).get(key.value());
        if (template == null) {
            template = texts.get("en_US").getOrDefault(key.value(), "[missing: " + key + "]");
        }
        return args.length == 0 ? template : MessageFormat.format(template, Arrays.stream(args)
                .map(arg -> arg instanceof String text ? MiniMessage.miniMessage().escapeTags(text) : arg).toArray());
    }

    @Override
    public boolean has(MessageKey key) {
        return texts.get("en_US").containsKey(key.value());
    }
}
