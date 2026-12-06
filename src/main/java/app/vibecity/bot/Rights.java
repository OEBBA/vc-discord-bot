package app.vibecity.bot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The quick "is this somebody else's song?" checks before a song can battle (nothing paid, no account needed):
 * the title and the file's tags against {@code content/blocked-artists.txt} (famous artists and labels, one per line,
 * editable without a rebuild), plus the marks that download sites leave in files. Fingerprints (the same recording
 * under two accounts) are checked separately, and the season champion is reviewed by a person before any prize.
 */
public class Rights {

    /** Names that download sites and rips leave in titles or tags. */
    static final List<String> RIP_SIGNS = List.of("y2mate", "ytmp3", "yt1s", "savefrom", "spotifydown", "spotdl",
            "x2download", "mp3juices", "tubidy", "youtube.com", "youtu.be", "official audio", "official video",
            "official music video", "official lyric", "lyrics video");

    private final List<String> blocked;

    public Rights(List<String> blocked) {
        this.blocked = blocked.stream().map(Rights::normalize).filter(s -> s.length() >= 2).toList();
    }

    /** Reads the list (one name per line, # comments). A missing file means only the built-in rip signs are checked. */
    public static Rights load(Path file) {
        List<String> names = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String s = line.strip();
                if (!s.isEmpty() && !s.startsWith("#")) names.add(s);
            }
        } catch (IOException e) {
            org.slf4j.LoggerFactory.getLogger(Rights.class).warn("No {}: only download-site marks will be checked", file);
        }
        return new Rights(names);
    }

    public int size() {
        return blocked.size();
    }

    /** Why this looks like someone else's song, or null if it passes. */
    public String problem(String title, Map<String, String> tags) {
        StringBuilder all = new StringBuilder(" ").append(normalize(title)).append(' ');
        for (var e : tags.entrySet()) {
            if (e.getKey().equals("purl")) return "the file came from a video site";
            if (e.getKey().startsWith("encoder") || e.getKey().equals("handler_name") || e.getKey().equals("vendor_id")) continue;
            all.append(normalize(e.getValue())).append(' ');
        }
        String text = all.toString();
        for (String sign : RIP_SIGNS) {
            if (text.contains(" " + normalize(sign) + " ")) return "it has the marks of a downloaded track (\"" + sign + "\")";
        }
        for (String name : blocked) {
            if (text.contains(" " + name + " ")) return "the title or the file's tags name **" + name + "**";
        }
        return null;
    }

    /** Lower case, accents off, anything that isn't a letter or digit becomes a space. */
    static String normalize(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase();
        n = n.replace("$", "s").replace("&", " and ");
        return n.replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }
}
