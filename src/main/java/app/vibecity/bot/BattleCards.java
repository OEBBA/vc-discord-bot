package app.vibecity.bot;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

/**
 * The battle posts: a live battle with its vote buttons, the result, the ladder board, the champion's review and the
 * champion's news. Pure (no Discord calls), like {@link Cards}.
 */
public final class BattleCards {

    private BattleCards() {}

    static final String SCORE_RULE = "Score = VibeCity Judge (up to 10) + 1 point per crowd vote · equal = draw";

    static final List<String> FIGHT_LINES = List.of(
            "Two songs. Ten minutes. One crowd. 🥊",
            "Headphones on. Pick a side before the bell. 🔔",
            "The ring's lit and the speakers are warm. Who takes it? 🔥",
            "Run both back, then vote with your chest. 🎧",
            "No names on the scorecards yet. Just the music. 🎚️");

    static final List<String> WIN_LINES = List.of(
            "takes the belt this round! 🏆",
            "walks out with the win! 🔥",
            "had the room on its feet! 🙌",
            "wins it by the crowd and the craft! 💥");

    /** One side of a battle, ready to show. */
    public record Side(String playerId, String name, String songTitle) {}

    /** A live battle in #battles: both songs, the countdown, how many votes are in (not who's ahead). */
    public static Cards.Card live(long battleId, Side a, Side b, Instant endsAt, long votes) {
        EmbedBuilder e = new EmbedBuilder().setColor(Cards.NEON.get((int) Math.floorMod(battleId, (long) Cards.NEON.size())))
                .setTitle("🥊 Battle #" + battleId + ": " + Cards.md(a.songTitle()) + " vs " + Cards.md(b.songTitle()))
                .setDescription(Cards.pick(FIGHT_LINES, "b" + battleId) + "\n\n"
                        + "🅰️ **" + Cards.md(a.songTitle()) + "** by " + a.name() + "\n"
                        + "🅱️ **" + Cards.md(b.songTitle()) + "** by " + b.name() + "\n\n"
                        + "🗳️ Voting closes " + Cards.relative(endsAt) + " · **" + votes + "** vote" + (votes == 1 ? "" : "s") + " in so far\n"
                        + "🎧 Both songs are attached below. Listen, then vote.")
                .setFooter(SCORE_RULE + " · Battle #" + battleId);
        List<Button> buttons = List.of(
                Button.primary("vote:" + battleId + ":A", trim("Vote " + a.songTitle(), 80)).withEmoji(Emoji.fromUnicode("🅰️")),
                Button.danger("vote:" + battleId + ":B", trim("Vote " + b.songTitle(), 80)).withEmoji(Emoji.fromUnicode("🅱️")));
        return new Cards.Card(null, e.build(), buttons, null);
    }

    /** The same post once the bell rings: one score per side and the ladder change. */
    public static Cards.Card finished(long battleId, Side a, Side b, Game.Result r) {
        boolean draw = "DRAW".equals(r.winner());
        Side w = "A".equals(r.winner()) ? a : b;
        int hi = Math.max(r.aScore(), r.bScore()), lo = Math.min(r.aScore(), r.bScore());
        String headline = draw ? "🤝 It's a draw, " + r.aScore() + "–" + r.bScore() + "!"
                : "🏆 **" + Cards.md(w.songTitle()) + "** " + Cards.pick(WIN_LINES, "w" + battleId) + " **" + hi + "–" + lo + "**";
        EmbedBuilder e = new EmbedBuilder().setColor(draw ? Cards.CYAN : Cards.GOLD)
                .setTitle("🔔 Battle #" + battleId + " is over")
                .setDescription(headline + "\n\n"
                        + "🅰️ **" + Cards.md(a.songTitle()) + "** by " + a.name() + ": **" + r.aScore() + "** " + delta(r.aDelta()) + "\n"
                        + "🅱️ **" + Cards.md(b.songTitle()) + "** by " + b.name() + ": **" + r.bScore() + "** " + delta(r.bDelta()))
                .setFooter(SCORE_RULE + " · Battle #" + battleId);
        return new Cards.Card(null, e.build(), List.of(), null);
    }

    /** A battle that was voided (someone else's song). */
    public static Cards.Card voided(long battleId) {
        return new Cards.Card(null, new EmbedBuilder().setColor(Cards.RED).setTitle("🚫 Battle #" + battleId + " was voided")
                .setDescription("A song in this battle wasn't the uploader's own. The result doesn't count on the ladder.").build(),
                List.of(), null);
    }

    static String delta(int d) {
        return "(" + (d >= 0 ? "+" : "") + d + " rating)";
    }

    // ---------- the ladder ----------

    /** The pinned board in #battle-ladder: the top 10, the season's end and any Fan Spotlight. */
    public static MessageEmbed board(String season, List<Map<String, Object>> top, int players,
                                     List<Map<String, Object>> spotlights, Instant now) {
        EmbedBuilder e = new EmbedBuilder().setColor(Cards.DEEP_BLUE)
                .setTitle("🏆 Battle Ladder · " + Game.seasonName(season))
                .setDescription(rows(top, season, null) + "\n\n⏳ Season ends " + Cards.relative(Game.seasonEnds(now))
                        + ". The #1 (with " + Game.MIN_BATTLES_FOR_CHAMPION + "+ battles) wins **a month of VibeCity Premium**. 👑\n"
                        + "🥊 Start a battle with **/battle** · see everything with **/vibecity**")
                .setFooter(players + " player" + (players == 1 ? "" : "s") + " this season · updated")
                .setTimestamp(now);
        if (!spotlights.isEmpty()) {
            StringBuilder s = new StringBuilder();
            for (var sp : spotlights.subList(0, Math.min(3, spotlights.size()))) {
                s.append("🔦 **").append(Cards.md(Db.str(sp, "title"))).append("** by ").append(Cards.md(Db.str(sp, "name")))
                        .append(" · until ").append(Cards.relative(Instant.ofEpochMilli(Db.num(sp, "until")))).append('\n');
            }
            e.addField("Fan Spotlight", s.toString().strip(), false);
        }
        return e.build();
    }

    /** Ladder lines, one per player; {@code me} is bolded with an arrow. */
    static String rows(List<Map<String, Object>> rows, String season, String me) {
        if (rows.isEmpty()) return "*Nobody's battled yet this season. First win puts you on top.* 🥇";
        StringBuilder sb = new StringBuilder();
        for (var r : rows) {
            int place = (int) Db.num(r, "place");
            boolean mine = Db.str(r, "discord_id").equals(me);
            sb.append(place <= 3 ? Cards.medal(place) : "`#" + place + "`").append(' ')
                    .append(mine ? "**▶ " : "").append(Game.decorated(r, season)).append(mine ? "**" : "")
                    .append(" · **").append(Db.num(r, "rating")).append("** · ")
                    .append(Db.num(r, "wins")).append("W ").append(Db.num(r, "losses")).append("L ").append(Db.num(r, "draws")).append("D\n");
        }
        return sb.toString().strip();
    }

    // ---------- the season champion ----------

    /** #mod-review: the season's #1, their songs, and Approve / Stolen. */
    public static Cards.Card review(String season, String candidateId, String name, Map<String, Object> record,
                                    List<Map<String, Object>> songs) {
        StringBuilder s = new StringBuilder();
        for (var song : songs) s.append("• **").append(Cards.md(Db.str(song, "title"))).append("** (song ").append(Db.num(song, "id")).append(")\n");
        EmbedBuilder e = new EmbedBuilder().setColor(Cards.GOLD)
                .setTitle("🔎 Review the " + Game.seasonName(season) + " battle champion")
                .setDescription("<@" + candidateId + "> (" + Cards.md(name) + ") finished #1: rating **" + Db.num(record, "rating")
                        + "**, " + Db.num(record, "wins") + "W " + Db.num(record, "losses") + "L " + Db.num(record, "draws") + "D.\n\n"
                        + "Their songs this season (attached where the files are still here):\n" + (s.length() == 0 ? "(none)" : s)
                        + "\nAre these their own songs? **Approve** sends the prize (a month of Premium). "
                        + "**Stolen** voids those songs, gives a strike and moves the review to #2.")
                .setFooter("Season " + season);
        List<Button> buttons = List.of(
                Button.success("review:" + season + ":ok:" + candidateId, "Approve").withEmoji(Emoji.fromUnicode("✅")),
                Button.danger("review:" + season + ":stolen:" + candidateId, "Stolen").withEmoji(Emoji.fromUnicode("🚫")));
        return new Cards.Card(null, e.build(), buttons, null);
    }

    /** The champion's news in #battle-ladder. */
    public static MessageEmbed championNews(String season, String championId, String name) {
        return new EmbedBuilder().setColor(Cards.GOLD)
                .setTitle("👑 " + Game.seasonName(season) + " Battle Champion")
                .setDescription("<@" + championId + "> (" + Cards.md(name) + ") ran the ladder and wins **a month of VibeCity Premium**! 🏆\n\n"
                        + "A new season has started and everyone's back to " + Game.START_RATING + ". The belt is up for grabs. 🥊")
                .build();
    }

    /** The champion's DM: what Premium is, what it gives, the tickets, and how to claim it. */
    public static MessageEmbed championDm(String season, List<String> perks, int monthlyTickets, boolean delivered, String publicUrl) {
        StringBuilder p = new StringBuilder();
        for (String perk : perks) p.append("• ").append(perk).append('\n');
        String how = delivered
                ? "✅ It's already on your VibeCity account, for one month. Log in and enjoy: " + publicUrl + "/affiliate"
                : "🔗 To claim it, connect this Discord account to VibeCity: run **/link** (sign up free if you're new). "
                        + "The moment it's linked, the bot delivers your month. Nothing else to do.";
        return new EmbedBuilder().setColor(Cards.GOLD)
                .setTitle("👑 You're the " + Game.seasonName(season) + " Battle Champion!")
                .setDescription("You beat everyone on the ladder. Your prize is **one month of VibeCity Premium**.\n\n"
                        + "**What's VibeCity Premium?** VibeCity's paid membership for artists. For your month you get:\n" + p
                        + "\n🎟️ **Premium Entry Tickets**: " + monthlyTickets + " this month. Each one enters a VibeCity contest "
                        + "(like the nightly Hit of the Day) free. A ticket entry adds $0 to the prize pot.\n\n" + how
                        + "\n\nWhen the month ends you go back to the free plan, with an option to keep Premium.")
                .build();
    }

    /** A /drop in #premieres (the song file is attached to the same message, so it plays right there). */
    public static MessageEmbed drop(String title, String ownerId) {
        return new EmbedBuilder().setColor(Cards.CYAN)
                .setTitle("🎧 New drop: " + Cards.md(title))
                .setDescription("Fresh from <@" + ownerId + ">. Press play below. 🔊\n\n"
                        + "Got one of your own? Run **/drop** (one a day, +" + Game.DROP_POINTS + " Vibe Points).")
                .build();
    }

    /** Announces the Featured Drop of the Day in #premieres. */
    public static MessageEmbed featuredDrop(String title, String ownerId, String link) {
        return new EmbedBuilder().setColor(Cards.GOLD)
                .setTitle("⭐ Featured Drop of the Day: " + Cards.md(title))
                .setDescription("By <@" + ownerId + ">. Pinned here and in the Fan Spotlight for 24 hours. [Listen](" + link + ")\n\n"
                        + "Picked at random from yesterday's drops that scored " + Game.FEATURED_MIN_JUDGE
                        + "+ with the VibeCity Judge. Drop a song with **/drop** for your shot tomorrow.")
                .build();
    }

    /** The points board: earned this season, highest first. */
    public static String pointsRows(List<Map<String, Object>> rows, int offset, String season, String me) {
        if (rows.isEmpty()) return "*No points earned yet this season. Enter Hit of the Day, /drop a song or check in with /daily.*";
        StringBuilder sb = new StringBuilder();
        int place = offset;
        for (var r : rows) {
            place++;
            sb.append(place <= 3 ? Cards.medal(place) : "`#" + place + "`").append(' ')
                    .append(Game.decorated(r, season)).append(" · **").append(Db.num(r, "earned")).append("**")
                    .append(me.equals(Db.str(r, "discord_id")) ? " ◀ you" : "").append('\n');
        }
        return sb.toString().strip();
    }

    /** /vibecity → How to climb: every way to earn, in one screen. */
    public static String guide() {
        return "There are **two boards**, both reset on the 1st of the month:\n"
                + "🥊 **Battle ladder**: your battle rating. Win battles to climb. **#1 wins a month of VibeCity Premium.**\n"
                + "💰 **Points board**: Vibe Points you earned this season. Spending them in the shop doesn't lower it.\n\n"
                + "**Earn Vibe Points**\n"
                + "🎤 Enter Hit of the Day · **+" + Game.HIT_ENTRY_POINTS + "** (+" + Game.HIT_WIN_POINTS + " more if you win)\n"
                + "🎧 **/drop** a song · **+" + Game.DROP_POINTS + "** a day · **+" + Game.DROP_WEEK_BONUS + "** for "
                + Game.DROP_WEEK_DAYS + " drop days in a week\n"
                + "⭐ Featured Drop of the Day · **+" + Game.FEATURED_DROP_POINTS + "**\n"
                + "🥊 Battle · win **+" + Game.WIN_POINTS + "**, draw **+" + Game.DRAW_POINTS + "**\n"
                + "🎯 Daily quests · up to **+" + (Game.QUEST_VOTES + Game.QUEST_FIGHT + Game.QUEST_CHECK_IN) + "** a day, **+"
                + Game.WEEKLY_BONUS + "** for all 3 on " + Game.WEEKLY_DAYS + " days\n"
                + "📅 **/daily** check-in · **+" + Game.QUEST_CHECK_IN + "**, +" + Game.STREAK_BONUS_PER_DAY + " per streak day (up to +"
                + Game.STREAK_BONUS_MAX + ")\n\n"
                + "**Fastest way up:** enter Hit of the Day (it's worth more than a month of check-ins), /drop every day, "
                + "and don't break your /daily streak.\n"
                + "🔗 Hit of the Day points need your Discord linked to VibeCity: run **/link** once.";
    }

    /** /vibecity → Premium: what it is and where to get it. */
    public static String premium(List<String> perks, String publicUrl) {
        StringBuilder sb = new StringBuilder("**VibeCity Premium** is VibeCity's paid membership for artists. It gives you:\n");
        for (String p : perks) sb.append("• ").append(p).append('\n');
        sb.append("\n**Ways to get it**\n")
                .append("💳 Subscribe: ").append(publicUrl).append("/subscription\n")
                .append("🥊 Finish **#1 on the battle ladder** this month: a free month\n")
                .append("🛒 **1 Week of Premium** in the Vibe Shop: ").append(Game.Item.PREMIUM_WEEK.price)
                .append(" Vibe Points (once a month)");
        return sb.toString();
    }

    /** What Premium gives, if the app can't be asked (kept in line with the app's PremiumPerks). */
    static final List<String> PREMIUM_FALLBACK = List.of(
            "🎟️ 5 Premium Entry Tickets every month: free entries into Hit of the Day and every contest",
            "🎬 Unlimited Creator Studio videos (Basic: 3 a month)",
            "🎤 Unlimited gig applications (Basic: 3 a month)",
            "🚀 More crowdfunding campaigns, and you can delete campaigns");

    static String trim(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

}
