package app.vibecity.bot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The bot's settings, from a {@code .env} file in the working folder and/or real environment variables (which win).
 * Values are never logged.
 *
 * @param token     DISCORD_TOKEN (the bot's token)
 * @param guildId   DISCORD_GUILD_ID (the VibeCity server)
 * @param apiUrl    VIBECITY_API_URL (the app, e.g. http://localhost:8081)
 * @param apiSecret BOT_API_SECRET (sent as X-Bot-Secret; the same value as in the app)
 * @param publicUrl APP_PUBLIC_URL (where links point people)
 * @param stateFile BOT_STATE_FILE (default bot-state.json)
 * @param dbFile    BOT_DB_FILE: battles, points and seasons (default bot.db)
 * @param songsDir  SONGS_DIR: battle song files, kept 70 days (default songs)
 * @param ffmpeg    FFMPEG (default ffmpeg on the PATH) and FFPROBE (default ffprobe): the free audio tools
 * @param testMode  BATTLE_TEST_MODE=true, for trying battles locally only: its own database (bot-test.db) and /battle-test-season to end the season now. Never on the live server.
 * @param contestPosts CONTEST_POSTS=false turns off the Hit of the Day posts (e.g. while testing against a demo app)
 */
public record Config(String token, String guildId, String apiUrl, String apiSecret, String publicUrl, Path stateFile,
                     Path dbFile, Path songsDir, String ffmpeg, String ffprobe, boolean testMode, boolean contestPosts) {

    static final List<String> REQUIRED = List.of("DISCORD_TOKEN", "DISCORD_GUILD_ID", "VIBECITY_API_URL", "BOT_API_SECRET", "APP_PUBLIC_URL");

    public static Config load(Path envFile, Map<String, String> environment) {
        Map<String, String> v = new HashMap<>(readEnvFile(envFile));
        environment.forEach((k, val) -> { if (val != null && !val.isBlank()) v.put(k, val); });
        List<String> missing = REQUIRED.stream().filter(k -> v.get(k) == null || v.get(k).isBlank()).toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Missing settings: " + String.join(", ", missing)
                    + ". Copy .env.example to .env and fill them in.");
        }
        return new Config(v.get("DISCORD_TOKEN"), v.get("DISCORD_GUILD_ID"), trimSlash(v.get("VIBECITY_API_URL")),
                v.get("BOT_API_SECRET"), trimSlash(v.get("APP_PUBLIC_URL")),
                Path.of(v.getOrDefault("BOT_STATE_FILE", "bot-state.json")),
                Path.of(v.getOrDefault("BOT_DB_FILE", "true".equalsIgnoreCase(v.get("BATTLE_TEST_MODE")) ? "bot-test.db" : "bot.db")), Path.of(v.getOrDefault("SONGS_DIR", "songs")),
                v.getOrDefault("FFMPEG", "ffmpeg"), v.getOrDefault("FFPROBE", "ffprobe"),
                "true".equalsIgnoreCase(v.get("BATTLE_TEST_MODE")), !"false".equalsIgnoreCase(v.get("CONTEST_POSTS")));
    }

    /** KEY=VALUE lines; blank lines and # comments are skipped; surrounding quotes are removed. Missing file = empty. */
    static Map<String, String> readEnvFile(Path file) {
        Map<String, String> out = new HashMap<>();
        if (file == null || !Files.isRegularFile(file)) return out;
        try {
            for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("export ")) line = line.substring(7).strip();
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).strip();
                String value = line.substring(eq + 1).strip();
                if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                        || value.startsWith("'") && value.endsWith("'"))) {
                    value = value.substring(1, value.length() - 1);
                }
                out.put(key, value);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Couldn't read " + file, e);
        }
        return out;
    }

    private static String trimSlash(String s) {
        return s.replaceAll("/+$", "");
    }

    /** Never prints the token or the secret. */
    @Override
    public String toString() {
        return "Config[guildId=" + guildId + ", apiUrl=" + apiUrl + ", publicUrl=" + publicUrl + ", stateFile=" + stateFile + ", dbFile=" + dbFile + ", songsDir=" + songsDir + (testMode ? ", BATTLE TEST MODE" : "") + (contestPosts ? "" : ", contest posts off") + "]";
    }
}
