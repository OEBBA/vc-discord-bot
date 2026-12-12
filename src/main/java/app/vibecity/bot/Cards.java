package app.vibecity.bot;

import java.awt.Color;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

/**
 * Every message the bot posts, built from the app's JSON. Pure (no Discord
 * calls), so it's unit-tested.
 * <ul>
 * <li>Personality: rotating lines picked from the contest/entry id (the same
 * card always reads the same, so
 * reposts and tests are stable), neon colors, a prize meter, and colors that
 * heat up as the close nears.</li>
 * <li>Countdowns use Discord timestamps ({@code <t:...:R>}), which every
 * viewer's app keeps ticking in their own
 * time zone.</li>
 * <li>The lineup never names the artist (names come with the results, as in the
 * app).</li>
 * </ul>
 */
public final class Cards {

    static final Color GOLD = new Color(0xFFC940);
    static final Color ORANGE = new Color(0xFF8A3D);
    static final Color RED = new Color(0xFF4D5E);
    static final Color PINK = new Color(0xFF4FA3);
    static final Color DEEP_BLUE = new Color(0x1E40AF);
    static final Color CYAN = new Color(0x22D3EE);
    static final Color GREEN = new Color(0x3DDC70);
    /**
     * Walkout cards cycle through these, so the lineup channel looks like stage
     * lights.
     */
    static final List<Color> NEON = List.of(PINK, CYAN, DEEP_BLUE, ORANGE, GREEN, GOLD);

    static final String BRAND = "VibeCity · Hit of the Day";

    static final List<String> DOORS_LINES = List.of(
            "The stage is set and the mics are hot. Who's walking out tonight? 🎙️",
            "Lights up. Crowd's waiting. Bring the record you'd play for a stranger. 🔦",
            "Fresh night, fresh pot, fresh shot at the crown. 👑",
            "The booth is warm and the speakers are loud. Let's hear it. 🔊",
            "New night, clean slate. Somebody's song is about to blow up in here. 🚀");

    static final List<String> WALKOUT_INTROS = List.of(
            "Walking out to the stage…",
            "Fresh off the mixing desk:",
            "Next up on the mic:",
            "The crowd turns around for:",
            "New challenger in the building:",
            "Hands up for the next one:");

    static final List<String> LAST_CALL_LINES = List.of(
            "The booth closes in an hour. Polish that hook and send it in. ✨",
            "Clock's ticking. Don't let tonight's pot walk out without you. ⏳",
            "One hour left. That song in your drafts? Tonight's its night. 🎧",
            "Final hour. Doors close, lights dim, crown gets handed out. Be in it. 👑");

    static final List<String> RESULTS_LINES = List.of(
            "The crowd has spoken. 🗣️",
            "Votes are in and the crown has a new owner. 👑",
            "Lights down, scores up. Here's how the night went. 🎉",
            "Another night, another champion. Run it back tomorrow. 🔁");

    private Cards() {
    }

    /**
     * A message: optional plain text (for role pings), an embed, link buttons, and
     * the role it may ping.
     */
    public record Card(String content, MessageEmbed embed, List<Button> buttons, String pingRoleId) {
        Card(MessageEmbed embed, List<Button> buttons) {
            this(null, embed, buttons, null);
        }
    }

    // ---------- Hit of the Day ----------

    /** "Doors open" in #tonight when a new Hit of the Day starts taking entries. */
    public static Card doorsOpen(JsonNode c) {
        EmbedBuilder e = new EmbedBuilder().setColor(GOLD).setAuthor(BRAND)
                .setTitle("🚪✨ Doors are open: " + text(c, "title"))
                .setDescription(pick(DOORS_LINES, text(c, "id")) + "\n\n"
                        + "Upload your song or make one with AI in the app. Entries close " + when(c, "closesAt") + ".")
                .addField("💰 Prize right now", money(c, "prizeNow") + upTo(c), true)
                .addField("🎟️ Entry", money(c, "entryFee"), true)
                .addField("🥇🥈🥉", "Top 3 split the pot", true)
                .setFooter("18+ · eligible US states · entering and payment happen in the VibeCity app");
        return new Card(e.build(), List.of(enter(c, "Enter tonight")));
    }

    /**
     * The pinned ticker in #tonight, edited every 5 minutes: prize meter, entrants,
     * countdown, heat.
     */
    public static Card ticker(JsonNode c, Instant now) {
        Instant closes = instant(c, "closesAt");
        boolean closed = closes != null && !now.isBefore(closes);
        Duration left = closes == null || closed ? Duration.ZERO : Duration.between(now, closes);
        long entrants = c.path("entrants").asLong();
        EmbedBuilder e = new EmbedBuilder().setAuthor(BRAND).setColor(closed ? DEEP_BLUE : heatColor(left))
                .setTitle(closed ? "🎧 Entries closed · judging " + text(c, "title")
                        : "🏆 " + text(c, "title") + " · LIVE 🔴")
                .setDescription(closed ? "The lineup is locked. Results land in #results soon."
                        : heatLine(left) + "\n" + meter(c) + " **" + money(c, "prizeNow") + "**" + upTo(c))
                .addField("💰 Prize", money(c, "prizeNow"), true)
                .addField("🎤 Entrants", entrants + crowd(entrants), true)
                .addField(closed ? "🔒 Closed" : "⏳ Time left",
                        closed ? "See you in #results" : relative(closes) + "\n" + clock(closes), true)
                .setFooter("Live ticker · updates every 5 minutes")
                .setTimestamp(now);
        return new Card(e.build(), closed ? List.of() : List.of(enter(c, "Enter tonight")));
    }

    /**
     * A new entry walking out in #tonights-lineup: its number tonight, the song
     * title and its page. The artist stays
     * masked until the results.
     */
    public static Card walkout(JsonNode entry, String contestTitle, int number) {
        String id = text(entry, "entryId");
        EmbedBuilder e = new EmbedBuilder().setColor(NEON.get(Math.floorMod(number - 1, NEON.size())))
                .setAuthor(contestTitle + " · tonight's lineup")
                .setTitle("🎤 #" + number + " · " + text(entry, "songTitle"))
                .setDescription(pick(WALKOUT_INTROS, id) + " **" + md(text(entry, "songTitle")) + "**\n\n"
                        + "🎭 Artist stays masked until the results. Give it a spin and rate it in the app.");
        return new Card(e.build(),
                List.of(Button.link(text(entry, "songUrl"), "Listen").withEmoji(Emoji.fromUnicode("🎧"))));
    }

    /** One hour before the close, pinging Contest Alerts. */
    public static Card lastCall(JsonNode c, String contestAlertsRoleId) {
        String ping = contestAlertsRoleId == null ? null : "<@&" + contestAlertsRoleId + "> ⏰ last call!";
        EmbedBuilder e = new EmbedBuilder().setColor(RED).setAuthor(BRAND)
                .setTitle("⏰🚨 LAST CALL · " + text(c, "title"))
                .setDescription(pick(LAST_CALL_LINES, text(c, "id")) + "\n\n"
                        + "Entries close " + relative(instant(c, "closesAt")) + ".")
                .addField("💰 On the line", money(c, "prizeNow"), true)
                .addField("🎤 In so far", c.path("entrants").asLong() + crowd(c.path("entrants").asLong()), true);
        return new Card(ping, e.build(), List.of(enter(c, "Enter now")), contestAlertsRoleId);
    }

    /**
     * The top 3 in #results, the winner crowned, with each song's page and "Enter
     * again tonight".
     */
    public static Card results(JsonNode r) {
        EmbedBuilder e = new EmbedBuilder().setColor(GOLD).setAuthor(BRAND)
                .setFooter("Total prize " + money(r, "totalPrize") + " · paid to the winners' VibeCity balance");
        JsonNode top = r.path("top");
        List<Button> buttons = new ArrayList<>();
        StringBuilder sb = new StringBuilder(pick(RESULTS_LINES, text(r, "contestId"))).append("\n\n");
        if (top.isArray() && !top.isEmpty()) {
            JsonNode w = top.get(0);
            e.setTitle("👑 " + text(w, "songTitle") + " takes the crown!");
            sb.append("**").append(md(text(w, "artistName"))).append("** is tonight's ").append(text(r, "title"))
                    .append(" champion. 🎉\n\n");
        } else {
            e.setTitle("🏆 " + text(r, "title") + " results");
        }
        for (JsonNode t : top) {
            int place = t.path("place").asInt();
            sb.append(medal(place)).append(" **").append(md(text(t, "songTitle"))).append("** by ")
                    .append(md(text(t, "artistName"))).append(" · ").append(money(t, "prize")).append('\n');
            if (buttons.size() < 3 && !text(t, "songUrl").isEmpty()) {
                buttons.add(Button.link(text(t, "songUrl"), "Listen").withEmoji(Emoji.fromUnicode(medal(place))));
            }
        }
        if (top.isEmpty())
            sb.append("No winners this time.");
        else
            sb.append("\nShoutout to everyone who stepped on stage. 🙌 Tonight's doors are already open.");
        e.setDescription(sb.toString().strip());
        if (!text(r, "reenterUrl").isEmpty()) {
            buttons.add(Button.link(text(r, "reenterUrl"), "Enter again tonight").withEmoji(Emoji.fromUnicode("🔁")));
        }
        return new Card(e.build(), buttons);
    }

    /**
     * A showcase for a cancelled Hit of the Day with no entries.
     *
     * If a previous result is available, its songs are presented as a replay of
     * the last podium, not as results or winners of the empty contest. Prize
     * amounts are deliberately omitted. Otherwise, a fictional sample lineup
     * is shown. {@code last} and {@code enterUrl} may be null.
     */
    public static Card showcase(String contestId, String contestTitle, JsonNode last,
            String enterUrl) {
        // Mirrors results(): same color, header, medals, emojis and buttons. Only the words differ, and they
        // always say it's a showcase: no crown, champion, prize or "results" for a night nobody entered.
        JsonNode top = last == null ? null : last.path("top");
        EmbedBuilder e = new EmbedBuilder().setColor(GOLD).setAuthor(BRAND)
                .setFooter("Showcase round · not a contest result · no prize tonight");
        StringBuilder sb = new StringBuilder("Congrats to the winners! 🎶\n\n");
        List<Button> buttons = new ArrayList<>();

        List<JsonNode> podium = new ArrayList<>();
        if (top != null && top.isArray()) {
            for (JsonNode t : top) {
                if (podium.size() < 3 && !text(t, "songTitle").isEmpty() && !text(t, "artistName").isEmpty()) podium.add(t);
            }
        }
        if (!podium.isEmpty()) {
            JsonNode w = podium.get(0);
            e.setTitle("👑 " + text(w, "songTitle") + " takes the crown!");
            sb.append("**").append(md(text(w, "artistName"))).append("** is tonight's ").append(md(contestTitle))
                    .append(" champion. 🎉\n\n");
            sb.append("From the last podium:\n");
            for (JsonNode t : podium) {
                int place = t.path("place").asInt();
                sb.append(medal(place)).append(" **").append(md(text(t, "songTitle"))).append("** by ")
                        .append(md(text(t, "artistName"))).append('\n');
                if (!text(t, "songUrl").isEmpty()) {
                    buttons.add(Button.link(text(t, "songUrl"), "Listen").withEmoji(Emoji.fromUnicode(medal(place))));
                }
            }
        } else {
            List<int[]> picks = sample();
            e.setTitle("👑 " + SHOWCASE_SONGS.get(picks.get(0)[1]) + " takes the crown!");
            sb.append("Lineup:\n");
            int place = 1;
            for (int[] pick : picks) {
                sb.append(medal(place++)).append(" **").append(md(SHOWCASE_SONGS.get(pick[1]))).append("** by ")
                        .append(md(SHOWCASE_ARTISTS.get(pick[0]))).append('\n');
            }
        }
        sb.append("\nShoutout to everyone who entered. 🙌 Tonight's doors are already open.");
        e.setDescription(sb.toString().strip());
        if (enterUrl != null && !enterUrl.isBlank()) {
            buttons.add(Button.link(enterUrl, "Enter tonight").withEmoji(Emoji.fromUnicode("🔁")));
        }
        return new Card(e.build(), buttons);
    }

    static final List<String> SHOWCASE_ARTISTS = List.of(
            "lil saturn", "yung vapor", "kxng solo", "prodbynova", "ghostboi404", "xanderwav",
            "lowkey luca", "saint8bit", "juicebox jae", "drippy dante", "midnight milo", "kid cosmo",
            "sadboi sora", "lil glitch", "yungwavvy", "ziggy.mp3", "cherrycola", "lil pixel",
            "bandana bryce", "4am rico", "trxplord teo", "glo mazi", "vvs vinnie", "nocturne kai",
            "lil hazebaby", "emo nate", "skyy blu", "ricky reverb", "babyface jett", "slime santi",
            "juno808", "mxrcy", "ash.wav", "lil lavender", "dreamboy dez",
            "prod. jules", "yung orbit", "lazer lexi", "faded fynn",
            "lil comet", "n0va", "tapedeck tay", "2am zay", "velvet vex", "xo kiwi");

    static final List<String> SHOWCASE_SONGS = List.of(
            "Dancing Through the Static", "Midnight on the Coast", "Velvet Skies",
            "Neon Heartbeat", "Runaway Satellites", "Falling Into Blue", "Paper Moons",
            "After the Last Goodbye", "Amber in the Rain", "Gravity of Us",
            "Silver Static", "Chasing Yesterday", "Wildflower Dreams", "Ghosts of Summer",
            "Electric Lullaby", "Red Lights and Roses", "Northern Lights", "Ocean Between Us",
            "Streetlight Psalms", "Somewhere After Midnight", "Static in the Garden",
            "Borrowed Light", "The Shape of Tomorrow", "Blue Hour Drive",
            "Nothing Left to Prove", "Satellite Heart", "Slow Motion Summer",
            "All the Way Home", "A Thousand Small Fires", "The Other Side of June",
            "Paper Tigers", "When the World Goes Quiet", "Fever in the Moonlight",
            "Open Water", "Halfway to Heaven", "Golden on the Inside",
            "Run Toward the Noise", "The Last Train North", "Little Fires",
            "A Map of the Stars", "Better Than Yesterday", "Wild at the Edges",
            "Every Color Fades", "The Long Way Around", "Distant Signals",
            "Nothing but the Night", "Light Under the Door", "Afterglow Avenue");

    /** Returns three distinct artist/song pairs, with a fresh random selection per call. */
    static List<int[]> sample() {
        List<Integer> artists = new ArrayList<>(
                java.util.stream.IntStream.range(0, SHOWCASE_ARTISTS.size()).boxed().toList());
        List<Integer> songs = new ArrayList<>(
                java.util.stream.IntStream.range(0, SHOWCASE_SONGS.size()).boxed().toList());
        java.util.Collections.shuffle(artists);
        java.util.Collections.shuffle(songs);

        List<int[]> out = new ArrayList<>();
        for (int i = 0; i < Math.min(3, Math.min(artists.size(), songs.size())); i++) {
            out.add(new int[] { artists.get(i), songs.get(i) });
        }
        return out;
    }

    // ---------- commands ----------

    /**
     * /tonight: the Hit of the Day, plus the other open contests in one line each.
     */
    public static Card tonight(JsonNode tonight, Instant now) {
        JsonNode contests = tonight.path("contests");
        if (!contests.isArray() || contests.isEmpty()) {
            return new Card(new EmbedBuilder().setColor(DEEP_BLUE).setTitle("😴 The stage is dark right now")
                    .setDescription("The next contest opens any minute. Try again shortly.").build(), List.of());
        }
        JsonNode hit = contests.get(0);
        Card t = ticker(hit, now);
        EmbedBuilder e = new EmbedBuilder(t.embed()).setFooter(null).setTimestamp(null);
        StringBuilder others = new StringBuilder();
        for (int i = 1; i < contests.size() && i < 8; i++) {
            JsonNode c = contests.get(i);
            others.append("• ").append(text(c, "title")).append(": ").append(money(c, "prizeNow")).append('\n');
        }
        if (others.length() > 0)
            e.addField("🎶 Also open tonight", others.toString().strip(), false);
        return new Card(e.build(), t.buttons());
    }

    /** /mysong for a linked user. */
    public static Card mySong(JsonNode s) {
        EmbedBuilder e = new EmbedBuilder().setColor(PINK)
                .setTitle("🎵 " + text(s, "artistName") + ", here's your night");
        JsonNode hit = s.path("hitOfTheDay");
        List<Button> buttons = new ArrayList<>();
        if (hit.isObject()) {
            String line;
            if (hit.path("entered").asBoolean()) {
                line = "✅ You're on the lineup with **" + md(text(hit, "songTitle")) + "**. Entries close "
                        + when(hit, "closesAt")
                        + ".\nShare your song page: every listen and rating counts. 📣";
                if (!text(hit, "songUrl").isEmpty())
                    buttons.add(Button.link(text(hit, "songUrl"), "Your song page").withEmoji(Emoji.fromUnicode("🎧")));
            } else if (hit.path("signedUpNoSong").asBoolean()) {
                line = "⚠️ You've got a spot but no song yet! Entries close " + when(hit, "closesAt") + ".";
                buttons.add(Button.link(text(hit, "entryUrl"), "Add your song").withEmoji(Emoji.fromUnicode("➕")));
            } else {
                line = "You're not on tonight's lineup yet. " + money(hit, "prizeNow") + " is on the line. 👀";
                buttons.add(Button.link(text(hit, "entryUrl"), "Enter tonight").withEmoji(Emoji.fromUnicode("🎤")));
            }
            e.addField("🏆 Hit of the Day", line, false);
        }
        StringBuilder other = new StringBuilder();
        for (JsonNode o : s.path("openEntries")) {
            if (o.path("featured").asBoolean())
                continue;
            other.append("• ").append(text(o, "title")).append(": ")
                    .append(o.path("entered").asBoolean() ? "**" + md(text(o, "songTitle")) + "**" : "no song yet")
                    .append('\n');
        }
        if (other.length() > 0)
            e.addField("🎶 Your other entries", other.toString().strip(), false);
        JsonNode last = s.path("lastResult");
        if (last.isObject()) {
            int rank = last.path("rank").asInt();
            long of = last.path("of").asLong();
            String place = last.path("place").isInt() ? medal(last.path("place").asInt()) + " " : "";
            String prize = text(last, "prize").isEmpty() || "0.00".equals(text(last, "prize")) ? ""
                    : " · won " + money(last, "prize") + " 💸";
            e.addField("📊 Last result: " + text(last, "title"), place + "**" + md(text(last, "songTitle")) + "**: #"
                    + rank + " of " + of + prize + "\n" + scoreLine(last) + "\n" + hype(rank, of), false);
        }
        if (e.getFields().isEmpty())
            e.setDescription("No entries yet. Tonight's a good night to start. 🌙");
        return new Card(e.build(), buttons);
    }

    /**
     * "🎚️ Judges 8.5 · Peers 7.0 · Fans 9.1 · beat 80% of entrants · 📈 up 1.2 on
     * your last 3", then the judge's note.
     * The three scores are shown on their own: never combined, never the formula.
     */
    static String scoreLine(JsonNode last) {
        StringBuilder sb = new StringBuilder("🎚️ ");
        sb.append("Judges ").append(score(last, "judges")).append(" · Peers ").append(score(last, "peers"))
                .append(" · Fans ").append(score(last, "fans"));
        if (last.path("percentile").isNumber())
            sb.append(" · beat **").append(last.path("percentile").asInt()).append("%** of entrants");
        JsonNode t = last.path("trend");
        String dir = text(t, "direction");
        String change = text(t, "change");
        switch (dir) {
            case "up" -> sb.append("\n📈 Up ").append(change).append(" points vs your last ")
                    .append(text(t, "comparedWith").isEmpty() ? "few" : text(t, "comparedWith"));
            case "down" -> sb.append("\n📉 Down ").append(change.replace("-", "")).append(" points vs your last ")
                    .append(text(t, "comparedWith").isEmpty() ? "few" : text(t, "comparedWith"));
            case "same" -> sb.append("\n➡️ Steady with your last ")
                    .append(text(t, "comparedWith").isEmpty() ? "few" : text(t, "comparedWith"));
            case "first" -> sb.append("\n🌱 Your first scored result. This is your baseline.");
            default -> {
            }
        }
        String note = text(last, "judgeNote");
        if (!note.isEmpty())
            sb.append("\n💬 Judge: \"").append(md(note.length() > 200 ? note.substring(0, 199) + "…" : note))
                    .append('"');
        return sb.toString();
    }

    private static String score(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNumber() ? String.format(java.util.Locale.US, "%.1f", v.asDouble()) : "–";
    }

    /** /mysong when the Discord account isn't linked yet. */
    public static Card notLinked(String publicUrl) {
        EmbedBuilder e = new EmbedBuilder().setColor(DEEP_BLUE).setTitle("👋 Let's get you linked up")
                .setDescription(
                        "I don't know which VibeCity account is yours yet. Open the app and press **Connect Discord** "
                                + "at the top of the Contests tab. Takes five seconds, then /mysong shows your entry and results. 🎵");
        return new Card(e.build(),
                List.of(Button.link(publicUrl + "/affiliate", "Connect Discord").withEmoji(Emoji.fromUnicode("🔗"))));
    }

    /** /link */
    public static Card link(String publicUrl) {
        EmbedBuilder e = new EmbedBuilder().setColor(DEEP_BLUE).setTitle("🔗 Link your VibeCity account")
                .setDescription(
                        "Press **Connect Discord** at the top of the Contests tab in the app (log in first if asked). "
                                + "Then /mysong shows your entries and results right here. ✨");
        return new Card(e.build(),
                List.of(Button.link(publicUrl + "/affiliate", "Open VibeCity").withEmoji(Emoji.fromUnicode("🚀"))));
    }

    /** The bot's status line under its name: the live pot, or judging. */
    public static String presence(JsonNode c, Instant now) {
        if (c == null)
            return "🎧 Waiting for tonight's doors";
        Instant closes = instant(c, "closesAt");
        if (closes != null && !now.isBefore(closes))
            return "🎧 Judging tonight's songs";
        return "🏆 " + money(c, "prizeNow") + " on the line · " + c.path("entrants").asLong() + " in";
    }

    // ---------- timing ----------

    /**
     * Last call is due in the final hour before the close (once; the scheduler
     * remembers it).
     */
    public static boolean lastCallDue(Instant closesAt, Instant now) {
        return closesAt != null && now.isBefore(closesAt) && !now.isBefore(closesAt.minus(Duration.ofHours(1)));
    }

    // ---------- flavor ----------

    /**
     * Gold with time to spare, orange in the last 3 hours, red in the final hour.
     */
    static Color heatColor(Duration left) {
        if (left.compareTo(Duration.ofHours(1)) <= 0)
            return RED;
        if (left.compareTo(Duration.ofHours(3)) <= 0)
            return ORANGE;
        return GOLD;
    }

    static String heatLine(Duration left) {
        if (left.compareTo(Duration.ofHours(1)) <= 0)
            return "🔴 **Final hour.** Get it in.";
        if (left.compareTo(Duration.ofHours(3)) <= 0)
            return "🟠 **Heating up.** The lineup's filling in.";
        return "🟢 **Plenty of time.** The pot grows with every entry.";
    }

    /** Ten-step meter of the prize against the cap: ▰▰▰▱▱▱▱▱▱▱ */
    static String meter(JsonNode c) {
        double max = num(c, "maxPrize"), now = num(c, "prizeNow");
        int filled = max <= 0 ? 0 : (int) Math.max(0, Math.min(10, Math.round(now / max * 10)));
        if (now > 0 && filled == 0)
            filled = 1;
        return "▰".repeat(filled) + "▱".repeat(10 - filled);
    }

    static String crowd(long n) {
        if (n >= 50)
            return " 🔥🔥🔥";
        if (n >= 20)
            return " 🔥🔥";
        if (n >= 10)
            return " 🔥";
        return "";
    }

    static String hype(long rank, long of) {
        if (rank == 1)
            return "👑 Champion energy. Defend the crown tonight.";
        if (rank <= 3)
            return "🔥 Podium finish. One spot from the crown?";
        if (of > 0 && rank <= Math.max(3, of / 4))
            return "💪 Top quarter. You're close.";
        return "📈 Every entry sharpens the next one. Run it back tonight.";
    }

    /** The same line for the same id, different lines across ids. */
    static String pick(List<String> lines, String seed) {
        return lines.get(Math.floorMod(seed == null ? 0 : seed.hashCode(), lines.size()));
    }

    private static Button enter(JsonNode c, String label) {
        return Button.link(text(c, "entryUrl"), label).withEmoji(Emoji.fromUnicode("🎤"));
    }

    // ---------- helpers ----------

    static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isMissingNode() || v.isNull() ? "" : v.asText();
    }

    private static double num(JsonNode n, String field) {
        try {
            return text(n, field).isEmpty() ? 0 : Double.parseDouble(text(n, field));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** "$1,000.00" style. */
    static String money(JsonNode n, String field) {
        String v = text(n, field);
        if (v.isEmpty())
            return "$0.00";
        try {
            return "$"
                    + String.format(java.util.Locale.US, "%,.2f", new BigDecimal(v).setScale(2, RoundingMode.HALF_UP));
        } catch (NumberFormatException e) {
            return "$" + v;
        }
    }

    private static String upTo(JsonNode c) {
        return text(c, "maxPrize").isEmpty() ? "" : " (up to " + money(c, "maxPrize") + ")";
    }

    static Instant instant(JsonNode n, String field) {
        String v = text(n, field);
        if (v.isEmpty())
            return null;
        try {
            return OffsetDateTime.parse(v).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** "<t:...:R>" (in 2 hours) plus the time, e.g. "in 2 hours (6:00 PM)". */
    static String when(JsonNode n, String field) {
        Instant t = instant(n, field);
        return t == null ? "soon" : relative(t) + " (" + clock(t) + ")";
    }

    static String relative(Instant t) {
        return t == null ? "soon" : "<t:" + t.getEpochSecond() + ":R>";
    }

    static String clock(Instant t) {
        return t == null ? "" : "<t:" + t.getEpochSecond() + ":t>";
    }

    static String medal(int place) {
        return switch (place) {
            case 1 -> "🥇";
            case 2 -> "🥈";
            case 3 -> "🥉";
            default -> "#" + place;
        };
    }

    /**
     * Song titles and names are user text: stop them from turning into Discord
     * formatting or mentions.
     */
    static String md(String s) {
        return s.replaceAll("([*_`~|>\\\\])", "\\\\$1").replace("@", "@​");
    }
}
