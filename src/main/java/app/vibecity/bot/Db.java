package app.vibecity.bot;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The bot's own small database (SQLite, one file, nothing to install): battles, votes, ratings, Vibe Points, quests,
 * shop purchases and seasons. One connection, used by one thread at a time ({@code synchronized}), which is plenty
 * for a Discord bot and keeps every change atomic. Rows come back as plain maps.
 */
public class Db implements AutoCloseable {

    private final Connection conn;

    public Db(String jdbcUrl) {
        try {
            conn = DriverManager.getConnection(jdbcUrl);
            try (Statement s = conn.createStatement()) {
                s.execute("PRAGMA foreign_keys = ON");
                s.execute("PRAGMA busy_timeout = 5000");
                if (!jdbcUrl.contains(":memory:")) s.execute("PRAGMA journal_mode = WAL");
            }
            schema();
        } catch (SQLException e) {
            throw new IllegalStateException("Couldn't open the bot database " + jdbcUrl + ": " + e.getMessage(), e);
        }
    }

    /** A database file, e.g. {@code bot.db}. */
    public static Db file(String path) {
        return new Db("jdbc:sqlite:" + path);
    }

    /** For tests. */
    public static Db memory() {
        return new Db("jdbc:sqlite::memory:");
    }

    private void schema() throws SQLException {
        String[] ddl = {
            // a person who battled, voted or checked in. Points, streak and shop items live here.
            """
            CREATE TABLE IF NOT EXISTS players (
              discord_id TEXT PRIMARY KEY, name TEXT, points INTEGER NOT NULL DEFAULT 0,
              streak INTEGER NOT NULL DEFAULT 0, last_daily TEXT, shields INTEGER NOT NULL DEFAULT 0,
              title TEXT, title_season TEXT, flair TEXT, flair_season TEXT,
              strikes INTEGER NOT NULL DEFAULT 0, banned INTEGER NOT NULL DEFAULT 0, home_guild TEXT)""",
            // the monthly ladder (Elo), one row per player per season
            """
            CREATE TABLE IF NOT EXISTS ratings (
              season TEXT NOT NULL, discord_id TEXT NOT NULL, rating INTEGER NOT NULL DEFAULT 1000,
              wins INTEGER NOT NULL DEFAULT 0, losses INTEGER NOT NULL DEFAULT 0, draws INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY (season, discord_id))""",
            """
            CREATE TABLE IF NOT EXISTS songs (
              id INTEGER PRIMARY KEY AUTOINCREMENT, discord_id TEXT NOT NULL, title TEXT NOT NULL, sha256 TEXT,
              fingerprint BLOB, duration REAL, judge INTEGER NOT NULL DEFAULT 0, judge_notes TEXT, file TEXT,
              voided INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)""",
            // QUEUED (waiting for an opponent) -> LIVE (10 minutes of voting) -> DONE; or EXPIRED / VOID
            """
            CREATE TABLE IF NOT EXISTS battles (
              id INTEGER PRIMARY KEY AUTOINCREMENT, guild_id TEXT NOT NULL, channel_id TEXT, message_id TEXT,
              season TEXT NOT NULL, day TEXT NOT NULL, status TEXT NOT NULL,
              a_player TEXT NOT NULL, a_song INTEGER NOT NULL, b_player TEXT, b_song INTEGER, b_day TEXT,
              target TEXT, created_at INTEGER NOT NULL, starts_at INTEGER, ends_at INTEGER,
              a_votes INTEGER NOT NULL DEFAULT 0, b_votes INTEGER NOT NULL DEFAULT 0,
              a_score INTEGER, b_score INTEGER, winner TEXT, a_delta INTEGER, b_delta INTEGER)""",
            """
            CREATE TABLE IF NOT EXISTS votes (
              battle_id INTEGER NOT NULL, voter_id TEXT NOT NULL, side TEXT NOT NULL, at INTEGER NOT NULL,
              PRIMARY KEY (battle_id, voter_id))""",
            // one row per person per day (Eastern time): quest progress and battles used
            """
            CREATE TABLE IF NOT EXISTS days (
              day TEXT NOT NULL, discord_id TEXT NOT NULL, votes INTEGER NOT NULL DEFAULT 0,
              fought INTEGER NOT NULL DEFAULT 0, checked_in INTEGER NOT NULL DEFAULT 0,
              battles_used INTEGER NOT NULL DEFAULT 0, extra_battles INTEGER NOT NULL DEFAULT 0,
              paid INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (day, discord_id))""",
            """
            CREATE TABLE IF NOT EXISTS weeks (
              week TEXT NOT NULL, discord_id TEXT NOT NULL, PRIMARY KEY (week, discord_id))""",
            // every Vibe Points change, for support questions
            """
            CREATE TABLE IF NOT EXISTS ledger (
              id INTEGER PRIMARY KEY AUTOINCREMENT, discord_id TEXT NOT NULL, delta INTEGER NOT NULL,
              reason TEXT NOT NULL, at INTEGER NOT NULL)""",
            """
            CREATE TABLE IF NOT EXISTS purchases (
              id INTEGER PRIMARY KEY AUTOINCREMENT, discord_id TEXT NOT NULL, item TEXT NOT NULL, month TEXT NOT NULL,
              price INTEGER NOT NULL, detail TEXT, at INTEGER NOT NULL)""",
            // OPEN -> REVIEW (waiting for #mod-review) -> APPROVED (prize pending link) -> PAID; or NO_WINNER
            """
            CREATE TABLE IF NOT EXISTS seasons (
              season TEXT PRIMARY KEY, status TEXT NOT NULL, candidate TEXT, review_message_id TEXT,
              passed TEXT NOT NULL DEFAULT '', announced INTEGER NOT NULL DEFAULT 0)""",
            // roles the bot gave for a while (name colors) or as a title (champions), so it can take them back
            """
            CREATE TABLE IF NOT EXISTS given_roles (
              guild_id TEXT NOT NULL, role_name TEXT NOT NULL, discord_id TEXT NOT NULL, until INTEGER,
              PRIMARY KEY (guild_id, role_name, discord_id))""",
            """
            CREATE TABLE IF NOT EXISTS spotlights (
              id INTEGER PRIMARY KEY AUTOINCREMENT, discord_id TEXT NOT NULL, song_id INTEGER NOT NULL,
              until INTEGER NOT NULL)""",
            // pinned posts the bot keeps editing (the ladder in each server)
            """
            CREATE TABLE IF NOT EXISTS posts (
              guild_id TEXT NOT NULL, key TEXT NOT NULL, channel_id TEXT, message_id TEXT,
              PRIMARY KEY (guild_id, key))""",
            // /drop: one song a day per person, posted in #premieres. featured = picked as Featured Drop of the Day.
            """
            CREATE TABLE IF NOT EXISTS drops (
              id INTEGER PRIMARY KEY AUTOINCREMENT, discord_id TEXT NOT NULL, day TEXT NOT NULL, week TEXT NOT NULL,
              song_id INTEGER NOT NULL, judge INTEGER NOT NULL DEFAULT 0, social_ok INTEGER NOT NULL DEFAULT 0,
              channel_id TEXT, message_id TEXT, featured INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL,
              UNIQUE (day, discord_id))""",
            // one row per day once its Featured Drop was picked (drop_id null: no drop qualified)
            """
            CREATE TABLE IF NOT EXISTS drop_featured (day TEXT PRIMARY KEY, drop_id INTEGER)""",
            // the "drop on 5 days in a week" bonus, paid once a week
            """
            CREATE TABLE IF NOT EXISTS drop_weeks (week TEXT NOT NULL, discord_id TEXT NOT NULL, PRIMARY KEY (week, discord_id))""",
            "CREATE INDEX IF NOT EXISTS ledger_reason ON ledger (discord_id, reason)",
            "CREATE INDEX IF NOT EXISTS ledger_at ON ledger (at)",
            "CREATE INDEX IF NOT EXISTS battles_status ON battles (status, guild_id)",
            "CREATE INDEX IF NOT EXISTS songs_owner ON songs (discord_id)",
        };
        try (Statement s = conn.createStatement()) {
            for (String d : ddl) s.execute(d);
        }
    }

    /** Runs several statements as one change: all or nothing. */
    public synchronized <T> T tx(Supplier<T> work) {
        try {
            boolean auto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T result = work.get();
                conn.commit();
                return result;
            } catch (RuntimeException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(auto);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** INSERT/UPDATE/DELETE; returns the rows changed. */
    public synchronized int update(String sql, Object... args) {
        try (PreparedStatement ps = prepare(sql, args)) {
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    /** INSERT; returns the new row's id. */
    public synchronized long insert(String sql, Object... args) {
        try (PreparedStatement ps = prepare(sql, args)) {
            ps.executeUpdate();
            try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery("SELECT last_insert_rowid()")) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    public synchronized List<Map<String, Object>> query(String sql, Object... args) {
        try (PreparedStatement ps = prepare(sql, args); ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData md = rs.getMetaData();
            List<Map<String, Object>> out = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i), rs.getObject(i));
                out.add(row);
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    public Optional<Map<String, Object>> one(String sql, Object... args) {
        List<Map<String, Object>> rows = query(sql, args);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** The first column of the first row as a number (0 if there's no row or it's null). */
    public long number(String sql, Object... args) {
        return one(sql, args).map(r -> r.values().iterator().next()).map(v -> v instanceof Number n ? n.longValue() : 0L).orElse(0L);
    }

    private PreparedStatement prepare(String sql, Object... args) throws SQLException {
        PreparedStatement ps = conn.prepareStatement(sql);
        for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
        return ps;
    }

    // small helpers for rows
    public static String str(Map<String, Object> row, String col) {
        Object v = row.get(col);
        return v == null ? null : v.toString();
    }

    public static long num(Map<String, Object> row, String col) {
        Object v = row.get(col);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    @Override
    public synchronized void close() {
        try {
            conn.close();
        } catch (SQLException ignored) {
            // closing on shutdown
        }
    }
}
