package app.vibecity.bot;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Battles, votes, the ladder, Vibe Points, quests, the shop and seasons, on a real (in-memory) database. */
class GameTest {

    /** A clock the test moves forward. */
    static class TestClock extends Clock {
        Instant now;
        TestClock(Instant start) { now = start; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void plus(Duration d) { now = now.plus(d); }
    }

    // Tuesday 15 December 2026, 12:00 Eastern
    TestClock clock = new TestClock(Instant.parse("2026-12-15T17:00:00Z"));
    Db db = Db.memory();
    Game game = new Game(db, clock);

    @AfterEach
    void close() {
        db.close();
    }

    long song(String owner, int judge) {
        return game.addSong(owner, "Song of " + owner, "sha", new int[0], 180.0, judge, "", null);
    }

    /** Matches a and b in guild g and returns the battle id. */
    long battle(String a, int judgeA, String b, int judgeB) {
        assertThat(game.join("g", a, a, song(a, judgeA), null).outcome()).isEqualTo(Game.Joined.QUEUED);
        Game.Join j = game.join("g", b, b, song(b, judgeB), null);
        assertThat(j.outcome()).isEqualTo(Game.Joined.MATCHED);
        return j.battleId();
    }

    void votes(long battle, String side, int n) {
        for (int i = 0; i < n; i++) game.vote(battle, side + "voter" + i, "v", side);
    }

    // ---------- time ----------

    @Test
    void daysWeeksAndSeasonsAreEastern() {
        Instant lateNight = Instant.parse("2027-01-01T03:00:00Z");   // still Dec 31 in New York
        assertThat(Game.day(lateNight)).isEqualTo("2026-12-31");
        assertThat(Game.season(lateNight)).isEqualTo("2026-12");
        assertThat(Game.seasonEnds(lateNight)).isEqualTo(Instant.parse("2027-01-01T05:00:00Z"));
        assertThat(Game.week(clock.now)).isEqualTo("2026-W51");
        assertThat(Game.seasonName("2026-12")).isEqualTo("December 2026");
    }

    // ---------- matching ----------

    @Test
    void theFirstWaitsAndTheSecondStartsA10MinuteBattle() {
        long id = battle("a", 5, "b", 5);
        var b = game.battle(id).orElseThrow();
        assertThat(Db.str(b, "status")).isEqualTo("LIVE");
        assertThat(Db.num(b, "ends_at") - Db.num(b, "starts_at")).isEqualTo(Duration.ofMinutes(10).toMillis());
        assertThat(game.battlesLeft("a")).isEqualTo(2);
        assertThat(game.battlesLeft("b")).isEqualTo(2);
    }

    @Test
    void youCantWaitTwiceOrBattleYourself() {
        game.join("g", "a", "a", song("a", 5), null);
        assertThat(game.join("g", "a", "a", song("a", 5), null).outcome()).isEqualTo(Game.Joined.ALREADY_WAITING);
        assertThat(game.battlesLeft("a")).isEqualTo(2);
    }

    @Test
    void aChallengeOnlyMatchesTheOneChallenged() {
        assertThat(game.join("g", "a", "a", song("a", 5), "b").outcome()).isEqualTo(Game.Joined.CHALLENGE_SENT);
        assertThat(game.join("g", "c", "c", song("c", 5), null).outcome()).isEqualTo(Game.Joined.QUEUED);   // c can't take it
        Game.Join j = game.join("g", "b", "b", song("b", 5), null);                                        // b takes their challenge first
        assertThat(j.outcome()).isEqualTo(Game.Joined.MATCHED);
        assertThat(Db.str(game.battle(j.battleId()).orElseThrow(), "a_player")).isEqualTo("a");
    }

    @Test
    void threeBattlesADayThenTheShopsExtraBattle() {
        for (int i = 0; i < 3; i++) {
            game.join("g", "a", "a", song("a", 5), null);
            game.leaveQueue("a");   // left: the battle is given back...
        }
        assertThat(game.battlesLeft("a")).isEqualTo(3);
        for (String opp : new String[] {"x", "y", "z"}) battle("a", 5, opp, 5);
        assertThat(game.join("g", "a", "a", song("a", 5), null).outcome()).isEqualTo(Game.Joined.NO_BATTLES_LEFT);

        game.addPoints("a", 50, "test");
        assertThat(game.buy("a", Game.Item.EXTRA_BATTLE, null).outcome()).isEqualTo(Game.Bought.OK);
        assertThat(game.battlesLeft("a")).isEqualTo(1);
        clock.plus(Duration.ofDays(1));
        assertThat(game.battlesLeft("a")).isEqualTo(3);
    }

    @Test
    void aWaitThatNobodyTakesEndsAfterADayAndIsGivenBack() {
        game.join("g", "a", "a", song("a", 5), null);
        clock.plus(Duration.ofHours(23));
        assertThat(game.expireQueue()).isEmpty();
        clock.plus(Duration.ofHours(2));
        assertThat(game.expireQueue()).hasSize(1);
        assertThat(game.waitingFor("a")).isEmpty();
    }

    // ---------- votes and the bell ----------

    @Test
    void oneFinalVoteEachNotInYourOwnBattleAndNotAfterTheBell() {
        long id = battle("a", 5, "b", 5);
        assertThat(game.vote(id, "v1", "v", "A").outcome()).isEqualTo(Game.Voted.OK);
        Game.Vote again = game.vote(id, "v1", "v", "B");
        assertThat(again.outcome()).isEqualTo(Game.Voted.ALREADY);
        assertThat(again.side()).isEqualTo("A");
        assertThat(game.vote(id, "a", "a", "A").outcome()).isEqualTo(Game.Voted.OWN_BATTLE);
        clock.plus(Duration.ofMinutes(10));
        assertThat(game.vote(id, "v2", "v", "B").outcome()).isEqualTo(Game.Voted.CLOSED);
    }

    @Test
    void theScoreIsTheJudgePlusOnePerVote() {
        long id = battle("a", 9, "b", 6);
        votes(id, "A", 2);
        votes(id, "B", 7);
        clock.plus(Duration.ofMinutes(10));
        assertThat(game.due()).hasSize(1);

        Game.Result r = game.finish(id).orElseThrow();

        assertThat(r.aScore()).isEqualTo(11);
        assertThat(r.bScore()).isEqualTo(13);
        assertThat(r.winner()).isEqualTo("B");
        assertThat(r.bDelta()).isEqualTo(16);
        assertThat(r.aDelta()).isEqualTo(-16);
        assertThat(game.rating("2026-12", "b")).isEqualTo(1016);
        assertThat(game.finish(id)).isEmpty();   // only once
    }

    @Test
    void equalScoresAreADraw() {
        long id = battle("a", 8, "b", 6);
        votes(id, "B", 2);
        clock.plus(Duration.ofMinutes(10));
        Game.Result r = game.finish(id).orElseThrow();
        assertThat(r.winner()).isEqualTo("DRAW");
        assertThat(r.aDelta()).isZero();
        assertThat(Db.num(game.record("2026-12", "a").orElseThrow(), "draws")).isEqualTo(1);
        assertThat(game.points("a")).isEqualTo(Game.DRAW_POINTS + Game.QUEST_FIGHT);
    }

    @Test
    void theLadderRanksByRatingAndShowsYourPlace() {
        long id = battle("a", 9, "b", 1);
        clock.plus(Duration.ofMinutes(10));
        game.finish(id);
        var top = game.ladder("2026-12", 0, 10);
        assertThat(top).extracting(r -> Db.str(r, "discord_id")).containsExactly("a", "b");
        assertThat(game.place("2026-12", "b")).isEqualTo(2);
        assertThat(game.place("2026-12", "nobody")).isZero();
        assertThat(game.ladderSize("2026-12")).isEqualTo(2);
    }

    // ---------- points and quests ----------

    @Test
    void votingIn5BattlesPaysTheQuestOnce() {
        int paid = 0;
        for (int i = 0; i < 6; i++) {
            long id = battle("p" + i, 5, "q" + i, 5);
            paid += game.vote(id, "fan", "fan", "A").questPoints();
        }
        assertThat(paid).isEqualTo(Game.QUEST_VOTES);
        assertThat(game.quests("fan").votes()).isEqualTo(6);
    }

    @Test
    void theWinnerGetsWinPointsAndBothGetTheFightQuest() {
        long id = battle("a", 9, "b", 1);
        clock.plus(Duration.ofMinutes(10));
        game.finish(id);
        assertThat(game.points("a")).isEqualTo(Game.WIN_POINTS + Game.QUEST_FIGHT);
        assertThat(game.points("b")).isEqualTo(Game.QUEST_FIGHT);
    }

    @Test
    void dailyCheckInBuildsAStreakWithABonus() {
        Game.CheckIn first = game.checkIn("a", "a");
        assertThat(first.earned()).isEqualTo(Game.QUEST_CHECK_IN);
        assertThat(game.checkIn("a", "a").already()).isTrue();
        clock.plus(Duration.ofDays(1));
        Game.CheckIn second = game.checkIn("a", "a");
        assertThat(second.streak()).isEqualTo(2);
        assertThat(second.earned()).isEqualTo(Game.QUEST_CHECK_IN + Game.STREAK_BONUS_PER_DAY);
        assertThat(game.points("a")).isEqualTo(2L * Game.QUEST_CHECK_IN + Game.STREAK_BONUS_PER_DAY);
    }

    @Test
    void aMissedDayEndsTheStreakUnlessAShieldCoversIt() {
        game.checkIn("a", "a");
        clock.plus(Duration.ofDays(2));
        assertThat(game.checkIn("a", "a").streak()).isEqualTo(1);

        game.addPoints("a", 75, "test");
        assertThat(game.buy("a", Game.Item.STREAK_SHIELD, null).outcome()).isEqualTo(Game.Bought.OK);
        clock.plus(Duration.ofDays(2));
        Game.CheckIn c = game.checkIn("a", "a");
        assertThat(c.streak()).isEqualTo(2);
        assertThat(c.shieldsUsed()).isEqualTo(1);
    }

    @Test
    void allQuestsOnFiveDaysPaysTheWeeklyBonusOnce() {
        clock.now = Instant.parse("2026-12-14T17:00:00Z");   // Monday
        for (int d = 0; d < 6; d++) {
            game.checkIn("a", "a");
            for (int i = 0; i < 5; i++) game.vote(battle("x" + d + i, 5, "y" + d + i, 5), "a", "a", "A");
            long mine = battle("a", 5, "o" + d, 5);
            clock.plus(Duration.ofMinutes(10));
            game.finish(mine);
            for (var b : game.due()) game.finish(Db.num(b, "id"));
            clock.plus(Duration.ofDays(1));
        }
        long weekly = db.number("SELECT COUNT(*) FROM ledger WHERE discord_id = 'a' AND reason LIKE 'weekly%'");
        assertThat(weekly).isEqualTo(1);
    }

    // ---------- the shop ----------

    @Test
    void theShopTakesPointsAndKeepsItsLimits() {
        assertThat(game.buy("a", Game.Item.TICKET, null).outcome()).isEqualTo(Game.Bought.NOT_ENOUGH_POINTS);
        game.addPoints("a", 1000, "test");
        assertThat(game.buy("a", Game.Item.TICKET, null).outcome()).isEqualTo(Game.Bought.OK);
        assertThat(game.buy("a", Game.Item.TICKET, null).outcome()).isEqualTo(Game.Bought.OK);
        assertThat(game.buy("a", Game.Item.TICKET, null).outcome()).isEqualTo(Game.Bought.MONTHLY_LIMIT);
        assertThat(game.points("a")).isEqualTo(400);
        assertThat(game.buy("a", Game.Item.SPOTLIGHT, null).outcome()).isEqualTo(Game.Bought.NO_SONG);
    }

    @Test
    void aPrizeThatCantBeDeliveredIsRefunded() {
        game.addPoints("a", 300, "test");
        Game.Purchase p = game.buy("a", Game.Item.TICKET, null);
        assertThat(game.points("a")).isZero();
        game.refund(p.purchaseId());
        assertThat(game.points("a")).isEqualTo(300);
        assertThat(game.boughtThisMonth("a", Game.Item.TICKET)).isZero();
    }

    @Test
    void titleAndFlairShowOnlyInTheirSeason() {
        game.player("a", "Nova");
        game.addPoints("a", 220, "test");
        game.buy("a", Game.Item.TITLE, "Night Owl");
        game.buy("a", Game.Item.FLAIR, "🔥");
        var row = game.playerRow("a");
        assertThat(Game.decorated(row, "2026-12")).isEqualTo("🔥 Nova · *Night Owl*");
        assertThat(Game.decorated(row, "2027-01")).isEqualTo("Nova");
    }

    // ---------- copyright and seasons ----------

    @Test
    void voidingAStolenSongUndoesItsBattlesAndGivesAStrike() {
        long id = battle("thief", 9, "b", 1);
        clock.plus(Duration.ofMinutes(10));
        game.finish(id);
        long stolen = Db.num(game.battle(id).orElseThrow(), "a_song");

        Game.Voided v = game.voidSong(stolen).orElseThrow();

        assertThat(v.battles()).isEqualTo(1);
        assertThat(v.strikes()).isEqualTo(1);
        assertThat(game.rating("2026-12", "thief")).isEqualTo(1000);
        assertThat(game.rating("2026-12", "b")).isEqualTo(1000);
        assertThat(Db.num(game.record("2026-12", "b").orElseThrow(), "losses")).isZero();
        assertThat(Db.str(game.battle(id).orElseThrow(), "status")).isEqualTo("VOID");
        assertThat(game.voidSong(stolen)).isEmpty();
    }

    @Test
    void threeStrikesAndYouCantBattle() {
        for (int i = 0; i < 3; i++) game.voidSong(song("thief", 5));
        assertThat(game.join("g", "thief", "thief", song("thief", 5), null).outcome()).isEqualTo(Game.Joined.BANNED);
    }

    @Test
    void aVoidedRecordingOrAnotherAccountsCantComeBack() {
        int[] fp = new int[200];
        for (int i = 0; i < fp.length; i++) fp[i] = i * 7919;
        long s = game.addSong("artist", "Mine", "sha", fp, 180.0, 5, "", null);
        assertThat(game.sameRecording("artist", fp)).isEmpty();           // your own song again: fine
        assertThat(game.sameRecording("copycat", fp)).isPresent();        // someone else's: no
        game.voidSong(s);
        assertThat(game.sameRecording("artist", fp)).isPresent();         // voided: not even the uploader
    }

    @Test
    void theChampionNeedsFiveBattlesAndCanBePassedOver() {
        for (int i = 0; i < 5; i++) {
            long id = battle("champ", 10, "o" + i, 0);
            clock.plus(Duration.ofMinutes(10));
            game.finish(id);
            clock.plus(Duration.ofDays(1));
        }
        long one = battle("lucky", 10, "z", 0);
        clock.plus(Duration.ofMinutes(10));
        game.finish(one);

        assertThat(game.nextCandidate("2026-12")).contains("champ");
        game.seasonStatus("2026-12", "REVIEW", "champ", null);
        game.passOver("2026-12", "champ");
        assertThat(game.nextCandidate("2026-12")).isEmpty();   // nobody else has 5 battles
    }
}
