package app.vibecity.bot;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The VibeCity app's bot API ({@code /api/bot/**}, with the {@code X-Bot-Secret} header). The bot never
 * touches the database, takes entries or takes payments; it only reads these and links to the app.
 */
public class VibeCityApi {

    /** The app couldn't be reached or answered with an error (not a plain "not found"). */
    public static class ApiException extends Exception {
        public ApiException(String message) { super(message); }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String base;
    private final String secret;

    public VibeCityApi(String base, String secret) {
        this.base = base;
        this.secret = secret;
    }

    /** {@code {serverNow, contests: [...]}}: open contests, Hit of the Day first. */
    public JsonNode tonight() throws ApiException {
        return get("/api/bot/contests/tonight").orElseThrow(() -> new ApiException("tonight: not found"));
    }

    /** Entries of a contest submitted after {@code sinceIso} (null = from the start). Empty if the contest is gone. */
    public Optional<JsonNode> entries(String contestId, String sinceIso) throws ApiException {
        String q = sinceIso == null ? "" : "?since=" + URLEncoder.encode(sinceIso, StandardCharsets.UTF_8);
        return get("/api/bot/contests/" + URLEncoder.encode(contestId, StandardCharsets.UTF_8) + "/entries" + q);
    }

    /** The latest finished Hit of the Day; empty if none has finished yet. */
    public Optional<JsonNode> latestResults() throws ApiException {
        return get("/api/bot/contests/results/latest");
    }

    /** A linked user's contest status; empty if that Discord account isn't linked to a VibeCity account. */
    public Optional<JsonNode> userByDiscord(String discordId) throws ApiException {
        return get("/api/bot/users/by-discord/" + URLEncoder.encode(discordId, StandardCharsets.UTF_8));
    }

    /** How a prize request ended in the app. */
    public enum Reward { GRANTED, ALREADY_GRANTED, NOT_LINKED }

    /**
     * Gives a prize to the VibeCity account linked to a Discord account. {@code rewardId} makes it safe to retry:
     * the app grants each id once. Types: TICKET (with count), PREMIUM_WEEK, PREMIUM_MONTH.
     */
    public Reward reward(String rewardId, String discordId, String type, int count, String reason) throws ApiException {
        String body;
        try {
            body = json.writeValueAsString(java.util.Map.of("rewardId", rewardId, "discordId", discordId, "type", type,
                    "count", count, "reason", reason == null ? "" : reason));
        } catch (IOException e) {
            throw new ApiException("couldn't write the request");
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/bot/rewards"))
                .timeout(Duration.ofSeconds(15))
                .header("X-Bot-Secret", secret)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> res = send(req);
        if (res.statusCode() == 404) return Reward.NOT_LINKED;
        if (res.statusCode() != 200) throw new ApiException("VibeCity API answered HTTP " + res.statusCode() + " for a reward");
        try {
            return Reward.valueOf(json.readTree(res.body()).path("outcome").asText());
        } catch (IOException | IllegalArgumentException e) {
            throw new ApiException("VibeCity API sent a bad reward answer");
        }
    }

    /** What Premium gives (for the champion's message): {@code {perks: ["..."], monthlyTickets}}. */
    public Optional<JsonNode> premiumPerks() throws ApiException {
        return get("/api/bot/premium/perks");
    }

    /** {@code {championDiscordId, streaks:[{discordId, days}]}} for linked accounts. */
    public Optional<JsonNode> hitOfTheDayRoles() throws ApiException {
        return get("/api/bot/roles/hit-of-the-day");
    }

    private HttpResponse<String> send(HttpRequest req) throws ApiException {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new ApiException("VibeCity API unreachable: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException("interrupted");
        }
    }

    Optional<JsonNode> get(String path) throws ApiException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .header("X-Bot-Secret", secret)
                .header("Accept", "application/json")
                .GET().build();
        HttpResponse<String> res = send(req);
        if (res.statusCode() == 404) return Optional.empty();
        if (res.statusCode() != 200) throw new ApiException("VibeCity API answered HTTP " + res.statusCode() + " for " + path);
        try {
            return Optional.of(json.readTree(res.body()));
        } catch (IOException e) {
            throw new ApiException("VibeCity API sent bad JSON for " + path);
        }
    }
}
