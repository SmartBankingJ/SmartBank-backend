package ma.bankdirect.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

public final class AppConfig {
    private static final Properties PROPERTIES = new Properties();
    private static final Properties LOCAL_PROPERTIES = new Properties();
    private static final Map<String, String> DOTENV = new HashMap<>();

    private AppConfig() {}

    static {
        try (InputStream in = AppConfig.class.getResourceAsStream("/app.properties")) {
            if (in == null) {
                throw new IllegalStateException("Fichier app.properties introuvable dans le classpath");
            }
            PROPERTIES.load(in);
        } catch (Exception e) {
            throw new ExceptionInInitializerError("Impossible d'initialiser AppConfig: " + e.getMessage());
        }
        loadLocalProperties();
        loadDotEnv();
    }

    private static void loadLocalProperties() {
        try (InputStream in = AppConfig.class.getResourceAsStream("/app.local.properties")) {
            if (in != null) {
                LOCAL_PROPERTIES.load(in);
            }
        } catch (IOException ignored) {
            // Optional local override
        }
        for (Path file : new Path[] { Path.of("app.local.properties"), Path.of("SmartBank-backend", "app.local.properties") }) {
            if (Files.isRegularFile(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    LOCAL_PROPERTIES.load(in);
                    break;
                } catch (IOException ignored) {
                    // Optional local override
                }
            }
        }
    }

    private static void loadDotEnv() {
        for (Path candidate : new Path[] { Path.of(".env"), Path.of("SmartBank-backend", ".env"), Path.of("..", ".env") }) {
            if (!Files.isRegularFile(candidate)) continue;
            try {
                for (String raw : Files.readAllLines(candidate, StandardCharsets.UTF_8)) {
                    String line = raw.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String key = line.substring(0, eq).trim();
                    String val = line.substring(eq + 1).trim();
                    if (val.length() >= 2 && ((val.startsWith("\"") && val.endsWith("\""))
                            || (val.startsWith("'") && val.endsWith("'")))) {
                        val = val.substring(1, val.length() - 1);
                    }
                    DOTENV.putIfAbsent(key, val);
                }
            } catch (IOException ignored) {
                // Optional local override
            }
        }
    }

    public static String get(String key) {
        String override = System.getProperty("smartbank." + key);
        if (override != null) return override;
        String envKey = "SMARTBANK_" + key.toUpperCase(Locale.ROOT).replace('.', '_');
        String environment = System.getenv(envKey);
        if (environment != null) return environment;
        String local = LOCAL_PROPERTIES.getProperty(key);
        if (local != null) return local;
        String dotenv = DOTENV.get(envKey);
        return dotenv != null ? dotenv : PROPERTIES.getProperty(key);
    }

    public static String getOrDefault(String key, String defaultValue) {
        String value = get(key);
        return value == null ? defaultValue : value;
    }
}
