package app.vibecity.bot;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

/** Which new entries to walk out this minute, and where to ask from next time (pure, unit-tested). */
public final class Lineup {

    /** At most this many walkout cards per minute, so a rush of entries doesn't flood the channel or hit rate limits. */
    public static final int MAX_PER_MINUTE = 8;

    private Lineup() {}

    /**
     * @param post  entries to walk out now, oldest first
     * @param since the submittedAt to ask from next time (moves past entries already posted, e.g. a replaced song,
     *              but not past ones held back by the per-minute limit)
     */
    public record Plan(List<JsonNode> post, String since) {}

    public static Plan plan(JsonNode entries, Set<String> alreadyPosted, int max, String since) {
        List<JsonNode> post = new ArrayList<>();
        String next = since;
        for (JsonNode e : entries) {
            String id = e.path("entryId").asText("");
            if (!id.isEmpty() && !alreadyPosted.contains(id)) {
                if (post.size() >= max) break;
                post.add(e);
            }
            String at = e.path("submittedAt").asText("");
            if (!at.isEmpty()) next = at;
        }
        return new Plan(post, next);
    }
}
