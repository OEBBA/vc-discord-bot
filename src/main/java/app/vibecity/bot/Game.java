package app.vibecity.bot;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The rules of battles and Vibe Points, on the bot's own database. No Discord calls here, so it's all unit-tested.
 * Days, weeks and seasons are in Eastern time, like the contests in the app.
 */
public class Game {

    public static final ZoneId ZONE = ZoneId.of("America/New_York");

    public static final int BATTLES_PER_DAY = 3;
    public static final int MAX_EXTRA_PER_DAY = 3;
    public static final Duration VOTING = Duration.ofMinutes(10);
    public static final Duration QUEUE_WAIT = Duration.ofHours(24);
    public static final int START_RATING = 1000;
    public static final int K = 32;
    /** Battles needed in a season to be on the champion's review (one lucky battle doesn't win a month of Premium). */
    public static final int MIN_BATTLES_FOR_CHAMPION = 5;

    // Vibe Points
    public static final int VOTES_FOR_QUEST = 5;
    public static final int QUEST_VOTES = 30;
    public static final int QUEST_FIGHT = 40;
    public static final int QUEST_CHECK_IN = 10;
    public static final int STREAK_BONUS_PER_DAY = 2;
    public static final int STREAK_BONUS_MAX = 20;
    public static final int WIN_POINTS = 20;
    public static final int DRAW_POINTS = 10;
    public static final int WEEKLY_BONUS = 150;
    public static final int WEEKLY_DAYS = 5;

    static final int PAID_VOTES = 1, PAID_FIGHT = 2, PAID_CHECK_IN = 4, PAID_ALL = 7;

    /** The Vibe Shop. {@code perMonth} 0 = no monthly limit. */
    public enum Item {
        TICKET("Premium Entry Ticket", "🎟️", 300, 2, "Enter any VibeCity contest free. Goes to your linked VibeCity account."),
        EXTRA_BATTLE("Extra Battle", "🥊", 50, 0, "One more battle today, on top of your 3."),
        STREAK_SHIELD("Streak Shield", "🛡️", 75, 0, "Miss a day and your /daily streak survives (used up automatically). Hold up to 2."),
        NAME_COLOR("Name Color", "🎨", 150, 0, "Your name glows in a color you pick, in this server, for 30 days."),
        TITLE("Leaderboard Title", "🏷️", 100, 0, "Your own short title next to your name on the ladder, for this season."),
        FLAIR("Battle Flair", "✨", 120, 0, "An emoji next to your name on battle cards and the ladder, for this season."),
        SPOTLIGHT("Fan Spotlight", "🔦", 250, 0, "Your latest battle song featured on the ladder board and the hub for 24 hours."),
        PREMIUM_WEEK("1 Week of VibeCity Premium", "👑", 2000, 1, "A week of Premium on your linked VibeCity account.");

        public final String label, emoji, about;
        public final int price, perMonth;

        Item(String label, String emoji, int price, int perMonth, String about) {
            this.label = label;
            this.emoji = emoji;
            this.price = price;
            this.perMonth = perMonth;
            this.about = about;
        }

        /** Prizes that go to the VibeCity app account (need a linked account). */
        public boolean appPrize() {
            return this == TICKET || this == PREMIUM_WEEK;
        }
    }

    public static final int MAX_SHIELDS = 2;
    public static final Duration NAME_COLOR_TIME = Duration.ofDays(30);
    public static final Duration SPOTLIGHT_TIME = Duration.ofHours(24);

    private final Db db;
    private final Clock clock;

    public Game(Db db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public Db db() {
        return db;
    }

    public Instant now() {
        return clock.instant();
    }

    // ---------- time ----------

    public static String day(Instant t) {
        return LocalDate.ofInstant(t, ZONE).toString();
    }

    public static String week(Instant t) {
        LocalDate d = LocalDate.ofInstant(t, ZONE);
        return d.get(IsoFields.WEEK_BASED_YEAR) + "-W" + String.format("%02d", d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    public static String season(Instant t) {
        return YearMonth.from(t.atZone(ZONE)).toString();
    }

    /** When the season that's on at {@code t} ends (midnight Eastern, the 1st of next month). */
    public static Instant seasonEnds(Instant t) {
        return YearMonth.from(t.atZone(ZONE)).plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant();
    }

    public static String previousSeason(String season) {
        return YearMonth.parse(season).minusMonths(1).toString();
    }

    /** "December 2026" */
    public static String seasonName(String season) {
        YearMonth ym = YearMonth.parse(season);
        return ym.getMonth().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.US) + " " + ym.getYear();
    }

    // ---------- players and points ----------

    /** Makes sure the player exists and remembers their latest display name. */
    public void player(String id, String name) {
        db.update("INSERT INTO players (discord_id, name) VALUES (?, ?) ON CONFLICT(discord_id) DO UPDATE SET "
                + "name = COALESCE(excluded.name, players.name)", id, name);
    }

    public Map<String, Object> playerRow(String id) {
        player(id, null);
        return db.one("SELECT * FROM players WHERE discord_id = ?", id).orElseThrow();
    }

    public long points(String id) {
        return db.number("SELECT points FROM players WHERE discord_id = ?", id);
    }

    public void addPoints(String id, int delta, String reason) {
        player(id, null);
        db.update("UPDATE players SET points = points + ? WHERE discord_id = ?", delta, id);
        db.insert("INSERT INTO ledger (discord_id, delta, reason, at) VALUES (?, ?, ?, ?)", id, delta, reason, now().toEpochMilli());
    }

    /**
     * Gives points once for a reason (e.g. "hit entry: contest 123"): a second call with the same reason gives nothing.
     * True if the points were given now.
     */
    public boolean awardOnce(String id, int delta, String reason) {
        return db.tx(() -> {
            if (db.number("SELECT COUNT(*) FROM ledger WHERE discord_id = ? AND reason = ?", id, reason) > 0) return false;
            addPoints(id, delta, reason);
            return true;
        });
    }

    // ---------- the points board (points earned this season) ----------

    public static Instant seasonStarts(String season) {
        return YearMonth.parse(season).atDay(1).atStartOfDay(ZONE).toInstant();
    }

    /** Earned this season: every gain counts, spending in the shop and refunds don't. */
    private static final String EARNED = "FROM ledger l JOIN players p ON p.discord_id = l.discord_id "
            + "WHERE l.delta > 0 AND l.reason NOT LIKE 'refund%' AND l.at >= ? AND l.at < ? ";

    /** The points board: name, flair/title columns and {@code earned}, highest first (ties: who got there first). */
    public List<Map<String, Object>> pointsBoard(String season, int offset, int limit) {
        return db.query("SELECT p.*, SUM(l.delta) AS earned " + EARNED + "GROUP BY l.discord_id "
                        + "ORDER BY earned DESC, MAX(l.at) ASC LIMIT ? OFFSET ?",
                seasonStarts(season).toEpochMilli(), seasonEnds(seasonStarts(season)).toEpochMilli(), limit, offset);
    }

    public int pointsBoardSize(String season) {
        return (int) db.number("SELECT COUNT(DISTINCT l.discord_id) " + EARNED,
                seasonStarts(season).toEpochMilli(), seasonEnds(seasonStarts(season)).toEpochMilli());
    }

    public long earned(String season, String id) {
        return db.number("SELECT COALESCE(SUM(l.delta), 0) " + EARNED + "AND l.discord_id = ?",
                seasonStarts(season).toEpochMilli(), seasonEnds(seasonStarts(season)).toEpochMilli(), id);
    }

    /** Place on the points board (1 = top), or 0 if nothing earned this season. */
    public int pointsPlace(String season, String id) {
        long mine = earned(season, id);
        if (mine <= 0) return 0;
        return 1 + (int) db.number("SELECT COUNT(*) FROM (SELECT SUM(l.delta) AS e " + EARNED
                        + "GROUP BY l.discord_id HAVING e > ?)",
                seasonStarts(season).toEpochMilli(), seasonEnds(seasonStarts(season)).toEpochMilli(), mine);
    }

    // ---------- Hit of the Day points ----------

    public static final int HIT_ENTRY_POINTS = 400;
    public static final int HIT_WIN_POINTS = 100;

    /**
     * Hit of the Day points for a linked entrant of a finished contest: +400 for entering, +100 more for 1st place.
     * Each is given once per contest, so a repeat (restart, re-post) gives nothing. Returns the points given now.
     */
    public int hitOfTheDay(String id, String contestId, int place) {
        int given = 0;
        if (awardOnce(id, HIT_ENTRY_POINTS, "hit entry: " + contestId)) given += HIT_ENTRY_POINTS;
        if (place == 1 && awardOnce(id, HIT_WIN_POINTS, "hit win: " + contestId)) given += HIT_WIN_POINTS;
        return given;
    }

    // ---------- /drop ----------

    public static final int DROP_POINTS = 15;
    public static final int DROP_WEEK_DAYS = 5;
    public static final int DROP_WEEK_BONUS = 50;
    public static final int FEATURED_DROP_POINTS = 40;
    /** A drop needs at least this from the Judge to be picked as Featured Drop of the Day. */
    public static final int FEATURED_MIN_JUDGE = 6;

    public boolean droppedToday(String id) {
        return db.number("SELECT COUNT(*) FROM drops WHERE day = ? AND discord_id = ?", day(now()), id) > 0;
    }

    public long addDrop(String id, long songId, int judge, boolean socialOk) {
        return db.insert("INSERT INTO drops (discord_id, day, week, song_id, judge, social_ok, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, day(now()), week(now()), songId, judge, socialOk ? 1 : 0, now().toEpochMilli());
    }

    public void dropPosted(long dropId, String channelId, String messageId) {
        db.update("UPDATE drops SET channel_id = ?, message_id = ? WHERE id = ?", channelId, messageId, dropId);
    }

    public int dropDaysThisWeek(String id) {
        return (int) db.number("SELECT COUNT(*) FROM drops WHERE week = ? AND discord_id = ?", week(now()), id);
    }

    public record DropReward(int points, int daysThisWeek, boolean weekBonus) {}

    /** The points for a posted drop: +15, and +50 the first time this week reaches 5 drop days. */
    public DropReward dropRewards(String id, long dropId) {
        int pts = awardOnce(id, DROP_POINTS, "drop: " + dropId) ? DROP_POINTS : 0;
        int days = dropDaysThisWeek(id);
        boolean bonus = false;
        if (days >= DROP_WEEK_DAYS && db.update("INSERT OR IGNORE INTO drop_weeks (week, discord_id) VALUES (?, ?)", week(now()), id) > 0) {
            addPoints(id, DROP_WEEK_BONUS, "drop week bonus: " + week(now()));
            pts += DROP_WEEK_BONUS;
            bonus = true;
        }
        return new DropReward(pts, days, bonus);
    }

    /**
     * Picks the Featured Drop of the Day for {@code day} once: at random among that day's posted drops that scored
     * {@link #FEATURED_MIN_JUDGE}+ with the Judge (no votes). The pick gets +40 and a 24-hour Fan Spotlight.
     * Empty if the day was already decided or nothing qualified. The row has the drop plus title and name.
     */
    public Optional<Map<String, Object>> pickFeatured(String day, java.util.Random random) {
        return db.tx(() -> {
            if (db.number("SELECT COUNT(*) FROM drop_featured WHERE day = ?", day) > 0) return Optional.<Map<String, Object>>empty();
            List<Map<String, Object>> pool = db.query("SELECT d.*, s.title, p.name FROM drops d JOIN songs s ON s.id = d.song_id "
                    + "LEFT JOIN players p ON p.discord_id = d.discord_id WHERE d.day = ? AND d.judge >= ? AND s.voided = 0 "
                    + "AND d.message_id IS NOT NULL ORDER BY d.id", day, FEATURED_MIN_JUDGE);
            if (pool.isEmpty()) {
                db.update("INSERT INTO drop_featured (day, drop_id) VALUES (?, NULL)", day);
                return Optional.<Map<String, Object>>empty();
            }
            Map<String, Object> pick = pool.get(random.nextInt(pool.size()));
            long dropId = Db.num(pick, "id");
            String owner = Db.str(pick, "discord_id");
            db.update("INSERT INTO drop_featured (day, drop_id) VALUES (?, ?)", day, dropId);
            db.update("UPDATE drops SET featured = 1 WHERE id = ?", dropId);
            addPoints(owner, FEATURED_DROP_POINTS, "featured drop: " + dropId);
            db.insert("INSERT INTO spotlights (discord_id, song_id, until) VALUES (?, ?, ?)", owner,
                    Db.num(pick, "song_id"), now().plus(SPOTLIGHT_TIME).toEpochMilli());
            return Optional.of(pick);
        });
    }

    private Map<String, Object> today(String id) {
        String d = day(now());
        db.update("INSERT OR IGNORE INTO days (day, discord_id) VALUES (?, ?)", d, id);
        return db.one("SELECT * FROM days WHERE day = ? AND discord_id = ?", d, id).orElseThrow();
    }

    public int battlesLeft(String id) {
        var t = today(id);
        return (int) (BATTLES_PER_DAY + Db.num(t, "extra_battles") - Db.num(t, "battles_used"));
    }

    // ---------- quests ----------

    /** Today's quests for the hub. */
    public record Quests(int votes, boolean fought, boolean checkedIn, int paid, int streak, long points,
                         int fullDaysThisWeek, boolean weeklyPaid) {}

    public Quests quests(String id) {
        var t = today(id);
        var p = playerRow(id);
        return new Quests((int) Db.num(t, "votes"), Db.num(t, "fought") > 0, Db.num(t, "checked_in") > 0,
                (int) Db.num(t, "paid"), currentStreak(p), Db.num(p, "points"), fullDays(id), weeklyPaid(id));
    }

    /** The streak as it stands (a streak whose last check-in was before yesterday is over, unless shields cover it). */
    int currentStreak(Map<String, Object> p) {
        String last = Db.str(p, "last_daily");
        if (last == null) return 0;
        long gap = LocalDate.parse(last).until(LocalDate.parse(day(now())), java.time.temporal.ChronoUnit.DAYS);
        return gap <= 1 || gap - 1 <= Db.num(p, "shields") ? (int) Db.num(p, "streak") : 0;
    }

    /** What /daily did. */
    public record CheckIn(boolean already, int streak, int earned, int shieldsUsed, int questBonus) {}

    public CheckIn checkIn(String id, String name) {
        return db.tx(() -> {
            player(id, name);
            var p = playerRow(id);
            String today = day(now());
            if (today.equals(Db.str(p, "last_daily"))) return new CheckIn(true, (int) Db.num(p, "streak"), 0, 0, 0);
            String last = Db.str(p, "last_daily");
            int streak = 1, shieldsUsed = 0;
            if (last != null) {
                long gap = LocalDate.parse(last).until(LocalDate.parse(today), java.time.temporal.ChronoUnit.DAYS);
                long missed = gap - 1;
                if (missed == 0) streak = (int) Db.num(p, "streak") + 1;
                else if (missed > 0 && missed <= Db.num(p, "shields")) {
                    shieldsUsed = (int) missed;
                    streak = (int) Db.num(p, "streak") + 1;
                }
            }
            db.update("UPDATE players SET streak = ?, last_daily = ?, shields = shields - ? WHERE discord_id = ?",
                    streak, today, shieldsUsed, id);
            today(id);
            db.update("UPDATE days SET checked_in = 1 WHERE day = ? AND discord_id = ?", today, id);
            int bonus = Math.min((streak - 1) * STREAK_BONUS_PER_DAY, STREAK_BONUS_MAX);
            int earned = QUEST_CHECK_IN + bonus;
            int extra = payQuests(id);
            return new CheckIn(false, streak, earned, shieldsUsed, extra - earned);
        });
    }

    /**
     * Pays any quest finished today that hasn't been paid yet, then the weekly bonus. Returns the points paid.
     * Safe to call any time.
     */
    int payQuests(String id) {
        var t = today(id);
        int paid = (int) Db.num(t, "paid");
        int total = 0;
        if ((paid & PAID_VOTES) == 0 && Db.num(t, "votes") >= VOTES_FOR_QUEST) {
            paid |= PAID_VOTES;
            addPoints(id, QUEST_VOTES, "quest: vote in " + VOTES_FOR_QUEST + " battles");
            total += QUEST_VOTES;
        }
        if ((paid & PAID_FIGHT) == 0 && Db.num(t, "fought") > 0) {
            paid |= PAID_FIGHT;
            addPoints(id, QUEST_FIGHT, "quest: fight a battle");
            total += QUEST_FIGHT;
        }
        if ((paid & PAID_CHECK_IN) == 0 && Db.num(t, "checked_in") > 0) {
            paid |= PAID_CHECK_IN;
            int streak = (int) Db.num(playerRow(id), "streak");
            int pts = QUEST_CHECK_IN + Math.min((streak - 1) * STREAK_BONUS_PER_DAY, STREAK_BONUS_MAX);
            addPoints(id, pts, "quest: daily check-in (streak " + streak + ")");
            total += pts;
        }
        db.update("UPDATE days SET paid = ? WHERE day = ? AND discord_id = ?", paid, day(now()), id);
        if (paid == PAID_ALL && !weeklyPaid(id) && fullDays(id) >= WEEKLY_DAYS) {
            db.update("INSERT OR IGNORE INTO weeks (week, discord_id) VALUES (?, ?)", week(now()), id);
            addPoints(id, WEEKLY_BONUS, "weekly bonus: all quests on " + WEEKLY_DAYS + " days");
            total += WEEKLY_BONUS;
        }
        return total;
    }

    /** Days this week (Monday to Sunday) with all three quests done. */
    int fullDays(String id) {
        LocalDate d = LocalDate.ofInstant(now(), ZONE);
        String mon = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString();
        String sun = d.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).toString();
        return (int) db.number("SELECT COUNT(*) FROM days WHERE discord_id = ? AND day BETWEEN ? AND ? AND paid = ?",
                id, mon, sun, PAID_ALL);
    }

    boolean weeklyPaid(String id) {
        return db.number("SELECT COUNT(*) FROM weeks WHERE week = ? AND discord_id = ?", week(now()), id) > 0;
    }

    // ---------- songs ----------

    public long addSong(String owner, String title, String sha256, int[] fingerprint, Double duration, int judge,
                        String notes, String file) {
        return db.insert("INSERT INTO songs (discord_id, title, sha256, fingerprint, duration, judge, judge_notes, file, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", owner, title, sha256,
                fingerprint == null || fingerprint.length == 0 ? null : Audio.bytes(fingerprint), duration, judge, notes, file,
                now().toEpochMilli());
    }

    public Optional<Map<String, Object>> song(long id) {
        return db.one("SELECT * FROM songs WHERE id = ?", id);
    }

    /**
     * Another account's song (or any voided song) that is the same recording as this fingerprint; empty if none.
     * The owner's own songs don't count: re-battling your song is fine.
     */
    public Optional<Map<String, Object>> sameRecording(String owner, int[] fingerprint) {
        if (fingerprint == null || fingerprint.length == 0) return Optional.empty();
        for (var s : db.query("SELECT id, discord_id, title, voided, fingerprint FROM songs WHERE fingerprint IS NOT NULL "
                + "AND (discord_id <> ? OR voided = 1)", owner)) {
            int[] other = Audio.ints((byte[]) s.get("fingerprint"));
            if (Judge.similarity(fingerprint, other) >= Judge.SAME_RECORDING) return Optional.of(s);
        }
        return Optional.empty();
    }

    // ---------- battles ----------

    public enum Joined { QUEUED, CHALLENGE_SENT, MATCHED, ALREADY_WAITING, NO_BATTLES_LEFT, BANNED }

    /** @param battleId the waiting or matched battle */
    public record Join(Joined outcome, long battleId) {}

    /**
     * Puts a song into battle in a server. With an {@code opponent}, it's a challenge: it matches that person if
     * they're waiting (or already challenged you), otherwise it waits for them. Without, it takes a challenge
     * aimed at you first, then the longest-waiting open player, otherwise it waits in the queue.
     */
    public Join join(String guildId, String player, String name, long songId, String opponent) {
        return db.tx(() -> {
            player(player, name);
            if (Db.num(playerRow(player), "banned") > 0) return new Join(Joined.BANNED, 0);
            var waiting = db.one("SELECT id FROM battles WHERE status = 'QUEUED' AND a_player = ?", player);
            if (waiting.isPresent()) return new Join(Joined.ALREADY_WAITING, Db.num(waiting.get(), "id"));
            if (battlesLeft(player) <= 0) return new Join(Joined.NO_BATTLES_LEFT, 0);

            Optional<Map<String, Object>> match;
            if (opponent != null) {
                match = db.one("SELECT * FROM battles WHERE status = 'QUEUED' AND guild_id = ? AND a_player = ? "
                        + "AND (target IS NULL OR target = ?) ORDER BY id LIMIT 1", guildId, opponent, player);
            } else {
                match = db.one("SELECT * FROM battles WHERE status = 'QUEUED' AND guild_id = ? AND target = ? "
                        + "AND a_player <> ? ORDER BY id LIMIT 1", guildId, player, player);
                if (match.isEmpty()) {
                    match = db.one("SELECT * FROM battles WHERE status = 'QUEUED' AND guild_id = ? AND target IS NULL "
                            + "AND a_player <> ? ORDER BY id LIMIT 1", guildId, player);
                }
            }
            String today = day(now());
            db.update("UPDATE days SET battles_used = battles_used + 1 WHERE day = ? AND discord_id = ?", today, player);
            if (match.isPresent()) {
                long id = Db.num(match.get(), "id");
                Instant now = now();
                db.update("UPDATE battles SET status = 'LIVE', b_player = ?, b_song = ?, b_day = ?, season = ?, "
                                + "starts_at = ?, ends_at = ? WHERE id = ? AND status = 'QUEUED'",
                        player, songId, today, season(now), now.toEpochMilli(), now.plus(VOTING).toEpochMilli(), id);
                return new Join(Joined.MATCHED, id);
            }
            long id = db.insert("INSERT INTO battles (guild_id, season, day, status, a_player, a_song, target, created_at) "
                    + "VALUES (?, ?, ?, 'QUEUED', ?, ?, ?, ?)", guildId, season(now()), today, player, songId, opponent,
                    now().toEpochMilli());
            return new Join(opponent == null ? Joined.QUEUED : Joined.CHALLENGE_SENT, id);
        });
    }

    /** Leaves the queue; the battle is given back. False if you weren't waiting. */
    public boolean leaveQueue(String player) {
        return db.tx(() -> {
            var w = db.one("SELECT * FROM battles WHERE status = 'QUEUED' AND a_player = ?", player);
            if (w.isEmpty()) return false;
            db.update("UPDATE battles SET status = 'EXPIRED' WHERE id = ?", Db.num(w.get(), "id"));
            refundBattle(player, Db.str(w.get(), "day"));
            return true;
        });
    }

    private void refundBattle(String player, String day) {
        db.update("UPDATE days SET battles_used = MAX(0, battles_used - 1) WHERE day = ? AND discord_id = ?", day, player);
    }

    /** Waits older than a day end; their battle is given back. Returns the ended ones (to tell the players). */
    public List<Map<String, Object>> expireQueue() {
        return db.tx(() -> {
            long cutoff = now().minus(QUEUE_WAIT).toEpochMilli();
            var old = db.query("SELECT * FROM battles WHERE status = 'QUEUED' AND created_at <= ?", cutoff);
            for (var b : old) {
                db.update("UPDATE battles SET status = 'EXPIRED' WHERE id = ?", Db.num(b, "id"));
                refundBattle(Db.str(b, "a_player"), Db.str(b, "day"));
            }
            return old;
        });
    }

    public Optional<Map<String, Object>> battle(long id) {
        return db.one("SELECT * FROM battles WHERE id = ?", id);
    }

    public void posted(long battleId, String channelId, String messageId) {
        db.update("UPDATE battles SET channel_id = ?, message_id = ? WHERE id = ?", channelId, messageId, battleId);
    }

    public List<Map<String, Object>> live(String guildId) {
        return db.query("SELECT * FROM battles WHERE status = 'LIVE' AND (? IS NULL OR guild_id = ?) ORDER BY ends_at",
                guildId, guildId);
    }

    public List<Map<String, Object>> due() {
        return db.query("SELECT * FROM battles WHERE status = 'LIVE' AND ends_at <= ?", now().toEpochMilli());
    }

    public Optional<Map<String, Object>> waitingFor(String player) {
        return db.one("SELECT * FROM battles WHERE status = 'QUEUED' AND a_player = ?", player);
    }

    public int queueSize(String guildId) {
        return (int) db.number("SELECT COUNT(*) FROM battles WHERE status = 'QUEUED' AND guild_id = ? AND target IS NULL", guildId);
    }

    public enum Voted { OK, ALREADY, CLOSED, OWN_BATTLE }

    /** @param side the side you voted for now, or already had */
    public record Vote(Voted outcome, String side, int questPoints) {}

    /** One vote per person per battle, final. Counts toward the "vote in 5 battles" quest. */
    public Vote vote(long battleId, String voter, String name, String side) {
        return db.tx(() -> {
            var b = battle(battleId).orElse(null);
            if (b == null || !"LIVE".equals(Db.str(b, "status")) || Db.num(b, "ends_at") <= now().toEpochMilli()) {
                return new Vote(Voted.CLOSED, null, 0);
            }
            if (voter.equals(Db.str(b, "a_player")) || voter.equals(Db.str(b, "b_player"))) {
                return new Vote(Voted.OWN_BATTLE, null, 0);
            }
            var had = db.one("SELECT side FROM votes WHERE battle_id = ? AND voter_id = ?", battleId, voter);
            if (had.isPresent()) return new Vote(Voted.ALREADY, Db.str(had.get(), "side"), 0);
            player(voter, name);
            db.update("INSERT INTO votes (battle_id, voter_id, side, at) VALUES (?, ?, ?, ?)", battleId, voter, side,
                    now().toEpochMilli());
            db.update("UPDATE battles SET " + ("A".equals(side) ? "a_votes = a_votes + 1" : "b_votes = b_votes + 1")
                    + " WHERE id = ?", battleId);
            today(voter);
            db.update("UPDATE days SET votes = votes + 1 WHERE day = ? AND discord_id = ?", day(now()), voter);
            return new Vote(Voted.OK, side, payQuests(voter));
        });
    }

    /** How a battle ended. */
    public record Result(long battleId, String winner, int aScore, int bScore, int aDelta, int bDelta) {}

    /**
     * Ends a live battle: each side's score is the VibeCity Judge's points plus one per vote; the higher wins, equal
     * is a draw. Ratings (Elo), win points and the "fight a battle" quest are settled. Empty if it already ended.
     */
    public Optional<Result> finish(long battleId) {
        return db.tx(() -> {
            var b = battle(battleId).orElse(null);
            if (b == null || !"LIVE".equals(Db.str(b, "status"))) return Optional.<Result>empty();
            String a = Db.str(b, "a_player"), bb = Db.str(b, "b_player"), season = Db.str(b, "season");
            int aScore = (int) (judge(Db.num(b, "a_song")) + Db.num(b, "a_votes"));
            int bScore = (int) (judge(Db.num(b, "b_song")) + Db.num(b, "b_votes"));
            String winner = aScore > bScore ? "A" : bScore > aScore ? "B" : "DRAW";
            int ra = rating(season, a), rb = rating(season, bb);
            double sa = "A".equals(winner) ? 1 : "B".equals(winner) ? 0 : 0.5;
            int da = eloDelta(ra, rb, sa), db2 = eloDelta(rb, ra, 1 - sa);
            applyRating(season, a, da, sa);
            applyRating(season, bb, db2, 1 - sa);
            db.update("UPDATE battles SET status = 'DONE', a_score = ?, b_score = ?, winner = ?, a_delta = ?, b_delta = ? "
                    + "WHERE id = ?", aScore, bScore, winner, da, db2, battleId);
            for (String p : List.of(a, bb)) {
                today(p);
                db.update("UPDATE days SET fought = fought + 1 WHERE day = ? AND discord_id = ?", day(now()), p);
            }
            if ("DRAW".equals(winner)) {
                addPoints(a, DRAW_POINTS, "battle #" + battleId + " draw");
                addPoints(bb, DRAW_POINTS, "battle #" + battleId + " draw");
            } else {
                addPoints("A".equals(winner) ? a : bb, WIN_POINTS, "battle #" + battleId + " win");
            }
            payQuests(a);
            payQuests(bb);
            return Optional.of(new Result(battleId, winner, aScore, bScore, da, db2));
        });
    }

    private long judge(long songId) {
        return db.number("SELECT judge FROM songs WHERE id = ?", songId);
    }

    static int eloDelta(int mine, int theirs, double scored) {
        double expected = 1.0 / (1.0 + Math.pow(10, (theirs - mine) / 400.0));
        return (int) Math.round(K * (scored - expected));
    }

    public int rating(String season, String player) {
        return db.one("SELECT rating FROM ratings WHERE season = ? AND discord_id = ?", season, player)
                .map(r -> (int) Db.num(r, "rating")).orElse(START_RATING);
    }

    private void applyRating(String season, String player, int delta, double scored) {
        db.update("INSERT OR IGNORE INTO ratings (season, discord_id, rating) VALUES (?, ?, ?)", season, player, START_RATING);
        String col = scored == 1 ? "wins" : scored == 0 ? "losses" : "draws";
        db.update("UPDATE ratings SET rating = rating + ?, " + col + " = " + col + " + 1 WHERE season = ? AND discord_id = ?",
                delta, season, player);
    }

    /** The season ladder: rating, then wins. Banned players are left out. Each row also has "place". */
    public List<Map<String, Object>> ladder(String season, int offset, int limit) {
        var rows = db.query("SELECT r.*, p.name, p.title, p.title_season, p.flair, p.flair_season, "
                + "(r.wins + r.losses + r.draws) AS battles FROM ratings r JOIN players p ON p.discord_id = r.discord_id "
                + "WHERE r.season = ? AND p.banned = 0 AND (r.wins + r.losses + r.draws) > 0 "
                + "ORDER BY r.rating DESC, r.wins DESC, r.discord_id LIMIT ? OFFSET ?", season, limit, offset);
        int place = offset;
        for (var r : rows) r.put("place", ++place);
        return rows;
    }

    public int ladderSize(String season) {
        return (int) db.number("SELECT COUNT(*) FROM ratings r JOIN players p ON p.discord_id = r.discord_id "
                + "WHERE r.season = ? AND p.banned = 0 AND (r.wins + r.losses + r.draws) > 0", season);
    }

    /** Your place on the ladder (1 = top), or 0 if you haven't battled this season. */
    public int place(String season, String player) {
        var me = db.one("SELECT rating, wins FROM ratings WHERE season = ? AND discord_id = ? AND (wins + losses + draws) > 0",
                season, player);
        if (me.isEmpty()) return 0;
        long rating = Db.num(me.get(), "rating"), wins = Db.num(me.get(), "wins");
        return 1 + (int) db.number("SELECT COUNT(*) FROM ratings r JOIN players p ON p.discord_id = r.discord_id "
                + "WHERE r.season = ? AND p.banned = 0 AND (r.wins + r.losses + r.draws) > 0 AND "
                + "(r.rating > ? OR (r.rating = ? AND r.wins > ?) OR (r.rating = ? AND r.wins = ? AND r.discord_id < ?))",
                season, rating, rating, wins, rating, wins, player);
    }

    public Optional<Map<String, Object>> record(String season, String player) {
        return db.one("SELECT * FROM ratings WHERE season = ? AND discord_id = ?", season, player);
    }

    // ---------- copyright: voiding ----------

    /** What /battle-void did. */
    public record Voided(String owner, String title, int battles, int strikes, boolean banned) {}

    public static final int STRIKES_TO_BAN = 3;

    /**
     * Someone else's song: it's voided (its fingerprint stays, so it can't come back under any account), every battle
     * it was in is undone on the ladder (both sides' rating changes and records reversed), and its owner gets a strike.
     * Three strikes and they can't battle anymore.
     */
    public Optional<Voided> voidSong(long songId) {
        return db.tx(() -> {
            var s = song(songId).orElse(null);
            if (s == null || Db.num(s, "voided") > 0) return Optional.<Voided>empty();
            db.update("UPDATE songs SET voided = 1 WHERE id = ?", songId);
            var battles = db.query("SELECT * FROM battles WHERE (a_song = ? OR b_song = ?) AND status IN ('DONE', 'LIVE', 'QUEUED')",
                    songId, songId);
            for (var b : battles) undo(b);
            String owner = Db.str(s, "discord_id");
            player(owner, null);
            db.update("UPDATE players SET strikes = strikes + 1, banned = CASE WHEN strikes + 1 >= ? THEN 1 ELSE banned END "
                    + "WHERE discord_id = ?", STRIKES_TO_BAN, owner);
            var p = playerRow(owner);
            return Optional.of(new Voided(owner, Db.str(s, "title"), battles.size(), (int) Db.num(p, "strikes"),
                    Db.num(p, "banned") > 0));
        });
    }

    private void undo(Map<String, Object> b) {
        long id = Db.num(b, "id");
        if ("DONE".equals(Db.str(b, "status"))) {
            String season = Db.str(b, "season"), winner = Db.str(b, "winner");
            unrate(season, Db.str(b, "a_player"), (int) Db.num(b, "a_delta"), "A".equals(winner) ? "wins" : "B".equals(winner) ? "losses" : "draws");
            unrate(season, Db.str(b, "b_player"), (int) Db.num(b, "b_delta"), "B".equals(winner) ? "wins" : "A".equals(winner) ? "losses" : "draws");
        } else if ("QUEUED".equals(Db.str(b, "status"))) {
            refundBattle(Db.str(b, "a_player"), Db.str(b, "day"));
        }
        db.update("UPDATE battles SET status = 'VOID' WHERE id = ?", id);
    }

    private void unrate(String season, String player, int delta, String col) {
        db.update("UPDATE ratings SET rating = rating - ?, " + col + " = MAX(0, " + col + " - 1) WHERE season = ? AND discord_id = ?",
                delta, season, player);
    }

    /** The song on one side of a battle. */
    public Optional<Long> songOf(long battleId, String side) {
        return battle(battleId).map(b -> Db.num(b, "A".equals(side) ? "a_song" : "b_song")).filter(id -> id > 0);
    }

    /** A player's songs that battled in a season (for the champion's review). */
    public List<Map<String, Object>> seasonSongs(String season, String player) {
        return db.query("SELECT DISTINCT s.* FROM songs s JOIN battles b ON (b.a_song = s.id AND b.a_player = ?) "
                + "OR (b.b_song = s.id AND b.b_player = ?) WHERE b.season = ? AND b.status = 'DONE' AND s.voided = 0 "
                + "ORDER BY s.id", player, player, season);
    }

    // ---------- seasons ----------

    /** The next champion to review for a season: the top of its ladder with enough battles, skipping anyone passed. */
    public Optional<String> nextCandidate(String season) {
        return nextCandidate(season, MIN_BATTLES_FOR_CHAMPION);
    }

    public Optional<String> nextCandidate(String season, int minBattles) {
        String passed = db.one("SELECT passed FROM seasons WHERE season = ?", season).map(r -> Db.str(r, "passed")).orElse("");
        List<String> skip = List.of(passed.split(","));
        for (var r : ladder(season, 0, 200)) {
            String id = Db.str(r, "discord_id");
            if (Db.num(r, "battles") >= minBattles && !skip.contains(id)) return Optional.of(id);
        }
        return Optional.empty();
    }

    public Optional<Map<String, Object>> seasonRow(String season) {
        return db.one("SELECT * FROM seasons WHERE season = ?", season);
    }

    public void seasonStatus(String season, String status, String candidate, String reviewMessageId) {
        db.update("INSERT INTO seasons (season, status, candidate, review_message_id) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(season) DO UPDATE SET status = excluded.status, candidate = excluded.candidate, "
                + "review_message_id = excluded.review_message_id", season, status, candidate, reviewMessageId);
    }

    public void passOver(String season, String player) {
        db.update("UPDATE seasons SET passed = passed || ? || ',' WHERE season = ?", player, season);
    }

    public List<Map<String, Object>> seasonsWaitingForPrize() {
        return db.query("SELECT * FROM seasons WHERE status = 'APPROVED'");
    }

    // ---------- the Vibe Shop ----------

    public enum Bought { OK, NOT_ENOUGH_POINTS, MONTHLY_LIMIT, HOLDING_MAX, DAILY_LIMIT, NO_SONG }

    public record Purchase(Bought outcome, long purchaseId) {}

    /** Spends the points and records the purchase; the item itself is delivered by the caller (and refunded if that fails). */
    public Purchase buy(String id, Item item, String detail) {
        return db.tx(() -> {
            var p = playerRow(id);
            if (Db.num(p, "points") < item.price) return new Purchase(Bought.NOT_ENOUGH_POINTS, 0);
            String month = season(now());
            if (item.perMonth > 0 && boughtThisMonth(id, item) >= item.perMonth) return new Purchase(Bought.MONTHLY_LIMIT, 0);
            switch (item) {
                case STREAK_SHIELD -> {
                    if (Db.num(p, "shields") >= MAX_SHIELDS) return new Purchase(Bought.HOLDING_MAX, 0);
                    db.update("UPDATE players SET shields = shields + 1 WHERE discord_id = ?", id);
                }
                case EXTRA_BATTLE -> {
                    if (Db.num(today(id), "extra_battles") >= MAX_EXTRA_PER_DAY) return new Purchase(Bought.DAILY_LIMIT, 0);
                    db.update("UPDATE days SET extra_battles = extra_battles + 1 WHERE day = ? AND discord_id = ?", day(now()), id);
                }
                case TITLE -> db.update("UPDATE players SET title = ?, title_season = ? WHERE discord_id = ?", detail, month, id);
                case FLAIR -> db.update("UPDATE players SET flair = ?, flair_season = ? WHERE discord_id = ?", detail, month, id);
                case SPOTLIGHT -> {
                    var song = db.one("SELECT id FROM songs WHERE discord_id = ? AND voided = 0 ORDER BY id DESC LIMIT 1", id);
                    if (song.isEmpty()) return new Purchase(Bought.NO_SONG, 0);
                    db.insert("INSERT INTO spotlights (discord_id, song_id, until) VALUES (?, ?, ?)", id,
                            Db.num(song.get(), "id"), now().plus(SPOTLIGHT_TIME).toEpochMilli());
                }
                default -> { }
            }
            addPoints(id, -item.price, "shop: " + item.label);
            long pid = db.insert("INSERT INTO purchases (discord_id, item, month, price, detail, at) VALUES (?, ?, ?, ?, ?, ?)",
                    id, item.name(), month, item.price, detail, now().toEpochMilli());
            return new Purchase(Bought.OK, pid);
        });
    }

    public int boughtThisMonth(String id, Item item) {
        return (int) db.number("SELECT COUNT(*) FROM purchases WHERE discord_id = ? AND item = ? AND month = ?",
                id, item.name(), season(now()));
    }

    /** Gives the points back when the item couldn't be delivered (e.g. no linked VibeCity account yet). */
    public void refund(long purchaseId) {
        db.tx(() -> {
            var p = db.one("SELECT * FROM purchases WHERE id = ?", purchaseId).orElse(null);
            if (p == null) return null;
            Item item = Item.valueOf(Db.str(p, "item"));
            db.update("DELETE FROM purchases WHERE id = ?", purchaseId);
            addPoints(Db.str(p, "discord_id"), (int) Db.num(p, "price"), "refund: " + item.label);
            return null;
        });
    }

    /** The active Fan Spotlights, newest first. */
    public List<Map<String, Object>> spotlights() {
        return db.query("SELECT sp.*, s.title, p.name FROM spotlights sp JOIN songs s ON s.id = sp.song_id "
                + "JOIN players p ON p.discord_id = sp.discord_id WHERE sp.until > ? AND s.voided = 0 ORDER BY sp.id DESC",
                now().toEpochMilli());
    }

    /** Title and flair count only in the season they were bought for. */
    public static String decorated(Map<String, Object> row, String season) {
        String name = Db.str(row, "name") == null ? "someone" : Db.str(row, "name");
        String flair = season.equals(Db.str(row, "flair_season")) ? Db.str(row, "flair") : null;
        String title = season.equals(Db.str(row, "title_season")) ? Db.str(row, "title") : null;
        return (flair == null ? "" : flair + " ") + Cards.md(name) + (title == null ? "" : " · *" + Cards.md(title) + "*");
    }

    // ---------- roles the bot gave ----------

    public void gaveRole(String guildId, String role, String member, Instant until) {
        db.update("INSERT OR REPLACE INTO given_roles (guild_id, role_name, discord_id, until) VALUES (?, ?, ?, ?)",
                guildId, role, member, until == null ? null : until.toEpochMilli());
    }

    public void tookRole(String guildId, String role, String member) {
        db.update("DELETE FROM given_roles WHERE guild_id = ? AND role_name = ? AND discord_id = ?", guildId, role, member);
    }

    public List<Map<String, Object>> givenRoles(String guildId, String role) {
        return db.query("SELECT * FROM given_roles WHERE guild_id = ? AND role_name = ?", guildId, role);
    }

    public List<Map<String, Object>> expiredRoles() {
        return db.query("SELECT * FROM given_roles WHERE until IS NOT NULL AND until <= ?", now().toEpochMilli());
    }

    public List<Map<String, Object>> rolesOf(String guildId, String member) {
        return db.query("SELECT * FROM given_roles WHERE guild_id = ? AND discord_id = ?", guildId, member);
    }

    // ---------- pinned posts ----------

    public Optional<String[]> post(String guildId, String key) {
        return db.one("SELECT channel_id, message_id FROM posts WHERE guild_id = ? AND key = ?", guildId, key)
                .map(r -> new String[] {Db.str(r, "channel_id"), Db.str(r, "message_id")});
    }

    public void post(String guildId, String key, String channelId, String messageId) {
        db.update("INSERT OR REPLACE INTO posts (guild_id, key, channel_id, message_id) VALUES (?, ?, ?, ?)",
                guildId, key, channelId, messageId);
    }

    /** Servers where people battled (each gets the ladder board and champion news). */
    public List<String> battleGuilds() {
        List<String> out = new ArrayList<>();
        for (var r : db.query("SELECT DISTINCT guild_id FROM battles")) out.add(Db.str(r, "guild_id"));
        return out;
    }
}
