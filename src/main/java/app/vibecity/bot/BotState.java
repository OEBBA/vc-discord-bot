package app.vibecity.bot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * What the bot already posted, kept in a small JSON file so a restart never posts the same card twice.
 * Written atomically (temp file, then move). A missing or unreadable file starts fresh (then {@link #seeded} is false
 * and the scheduler marks the existing results as already posted instead of reposting old news).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class BotState {

    static final int MAX_IDS = 500;
    static final int MAX_WALKOUTS = 3000;

    /** Contests whose "Doors open", "Last call" and results cards were posted. */
    public Set<String> doorsPosted = new LinkedHashSet<>();
    public Set<String> lastCallPosted = new LinkedHashSet<>();
    public Set<String> resultsPosted = new LinkedHashSet<>();
    /** Entries already walked out in #tonights-lineup. */
    public Set<String> walkoutsPosted = new LinkedHashSet<>();
    /** The lineup's place per contest: the submittedAt of the last entry posted (ISO). */
    public Map<String, String> lineupSince = new LinkedHashMap<>();
    /** How many walkouts each contest has had (the "#3" on the card). */
    public Map<String, Integer> lineupCount = new LinkedHashMap<>();
    /** The Hit of the Day contest the lineup is following (to catch its last entries after it closes). */
    public String lineupContestId;
    /** The pinned prize ticker in #tonight, and the contest it shows. */
    public String tickerMessageId;
    public String tickerContestId;
    /** /setup-server's posts, so it doesn't post them twice (and can refresh them). */
    public String rolePickerMessageId;
    public String welcomeMessageId;
    public String rulesMessageId;
    /** Hit of the Day contests seen taking entries, checked once they close for a night nobody entered. */
    public Set<String> closeWatch = new LinkedHashSet<>();
    /** Contests a showcase round was posted for (nobody entered). */
    public Set<String> showcasePosted = new LinkedHashSet<>();
    /** False on the very first run. */
    public boolean seeded;

    @JsonIgnore private Path file;
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public static BotState load(Path file) {
        BotState s = null;
        if (Files.isRegularFile(file)) {
            try {
                s = JSON.readValue(file.toFile(), BotState.class);
            } catch (IOException e) {
                org.slf4j.LoggerFactory.getLogger(BotState.class).warn("State file {} unreadable; starting fresh", file);
            }
        }
        if (s == null) s = new BotState();
        s.file = file;
        return s;
    }

    public synchronized void save() {
        if (file == null) return;
        trim(doorsPosted, MAX_IDS);
        trim(lastCallPosted, MAX_IDS);
        trim(resultsPosted, MAX_IDS);
        trim(walkoutsPosted, MAX_WALKOUTS);
        trim(closeWatch, MAX_IDS);
        trim(showcasePosted, MAX_IDS);
        while (lineupSince.size() > MAX_IDS) lineupSince.remove(lineupSince.keySet().iterator().next());
        while (lineupCount.size() > MAX_IDS) lineupCount.remove(lineupCount.keySet().iterator().next());
        try {
            Path dir = file.toAbsolutePath().getParent();
            if (dir != null) Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "bot-state", ".tmp");
            JSON.writeValue(tmp.toFile(), this);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            org.slf4j.LoggerFactory.getLogger(BotState.class).error("Couldn't save {}: {}", file, e.getMessage());
        }
    }

    /** Keeps the newest {@code max} ids (sets keep insertion order). */
    static void trim(Set<String> set, int max) {
        var it = set.iterator();
        int extra = set.size() - max;
        while (extra-- > 0 && it.hasNext()) {
            it.next();
            it.remove();
        }
    }
}
