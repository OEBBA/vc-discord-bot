package app.vibecity.bot;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Hit of the Day points, /drop rewards, the Featured Drop pick, the points board and the guide texts. */
class DropsAndPointsTest {

    // Tuesday 15 December 2026, 12:00 Eastern
    GameTest.TestClock clock = new GameTest.TestClock(Instant.parse("2026-12-15T17:00:00Z"));
    Db db = Db.memory();
    Game game = new Game(db, clock);

    @AfterEach
    void close() {
        db.close();
    }

    long drop(String who, int judge) {
        long song = game.addSong(who, "Song of " + who, "sha", new int[0], 180.0, judge, "", null);
        long id = game.addDrop(who, song, judge, false);
        game.dropPosted(id, "chan", "msg-" + id);
        return id;
    }

    // ---------- Hit of the Day ----------

    @Test
    void enteringHitOfTheDayGives400AndWinningGives100More() {
        assertThat(game.hitOfTheDay("a", "c1", 3)).isEqualTo(400);
        assertThat(game.hitOfTheDay("w", "c1", 1)).isEqualTo(500);
        assertThat(game.points("a")).isEqualTo(400);
        assertThat(game.points("w")).isEqualTo(500);
    }

    @Test
    void hitOfTheDayPointsAreGivenOncePerContest() {
        game.hitOfTheDay("w", "c1", 1);
        assertThat(game.hitOfTheDay("w", "c1", 1)).isZero();   // the hourly check runs again: nothing more
        assertThat(game.points("w")).isEqualTo(500);
        assertThat(game.hitOfTheDay("w", "c2", 0)).isEqualTo(400);   // the next night counts again
    }

    // ---------- /drop ----------

    @Test
    void aDropGives15AndOnlyOneADayIsAllowed() {
        assertThat(game.droppedToday("a")).isFalse();
        long id = drop("a", 7);
        assertThat(game.droppedToday("a")).isTrue();
        Game.DropReward r = game.dropRewards("a", id);
        assertThat(r.points()).isEqualTo(15);
        assertThat(r.daysThisWeek()).isEqualTo(1);
        assertThat(game.dropRewards("a", id).points()).isZero();   // never paid twice
        clock.plus(Duration.ofDays(1));
        assertThat(game.droppedToday("a")).isFalse();
    }

    @Test
    void fiveDropDaysInAWeekGiveTheBonusOnce() {
        // Monday 14 Dec .. Saturday 19 Dec 2026 (one ISO week)
        clock.now = Instant.parse("2026-12-14T17:00:00Z");
        int total = 0;
        for (int d = 0; d < 6; d++) {
            total += game.dropRewards("a", drop("a", 5)).points();
            clock.plus(Duration.ofDays(1));
        }
        assertThat(total).isEqualTo(6 * 15 + 50);
        assertThat(game.points("a")).isEqualTo(140);
    }

    @Test
    void theFeaturedDropIsPickedOnlyFromJudge6PlusAndOnlyOnceADay() {
        drop("low", 5);
        long good = drop("good", 8);
        String today = Game.day(clock.instant());

        var pick = game.pickFeatured(today, new Random(1));
        assertThat(pick).isPresent();
        assertThat(Db.num(pick.get(), "id")).isEqualTo(good);   // the 5/10 drop can't be picked
        assertThat(game.points("good")).isEqualTo(40);
        assertThat(game.spotlights()).hasSize(1);

        assertThat(game.pickFeatured(today, new Random(2))).isEmpty();   // already decided
        assertThat(game.points("good")).isEqualTo(40);
    }

    @Test
    void aDayWithNoQualifyingDropIsDecidedAsNone() {
        drop("low", 3);
        String today = Game.day(clock.instant());
        assertThat(game.pickFeatured(today, new Random(1))).isEmpty();
        drop("late", 9);   // can't happen in practice (the day is over), but the day stays decided
        assertThat(game.pickFeatured(today, new Random(1))).isEmpty();
    }

    // ---------- the points board ----------

    @Test
    void thePointsBoardCountsEarningsNotSpendingOrRefunds() {
        game.hitOfTheDay("a", "c1", 1);   // 500
        game.addPoints("b", 300, "quest");
        game.addPoints("a", -2000, "shop: something");   // spending doesn't lower the board
        game.addPoints("b", 900, "refund: something");   // refunds don't count as earning
        String season = Game.season(clock.instant());

        assertThat(game.earned(season, "a")).isEqualTo(500);
        assertThat(game.earned(season, "b")).isEqualTo(300);
        assertThat(game.pointsBoard(season, 0, 10)).extracting(r -> Db.str(r, "discord_id")).containsExactly("a", "b");
        assertThat(game.pointsPlace(season, "a")).isEqualTo(1);
        assertThat(game.pointsPlace(season, "b")).isEqualTo(2);
        assertThat(game.pointsPlace(season, "nobody")).isZero();
        assertThat(game.pointsBoardSize(season)).isEqualTo(2);
    }

    @Test
    void thePointsBoardStartsOverEachMonth() {
        game.addPoints("a", 100, "quest");
        clock.now = Instant.parse("2027-01-02T17:00:00Z");
        String january = Game.season(clock.instant());
        assertThat(game.earned(january, "a")).isZero();
        assertThat(game.pointsBoard(january, 0, 10)).isEmpty();
    }

    // ---------- texts ----------

    @Test
    void theGuideListsEveryWayToEarnWithTheRealNumbers() {
        String g = BattleCards.guide();
        assertThat(g).contains("+400").contains("+100").contains("/drop").contains("+15").contains("+50")
                .contains("Featured Drop").contains("+40").contains("/daily").contains("/link")
                .contains("Battle ladder").contains("Points board");
    }

    @Test
    void thePremiumPageSaysWhatItIsAndLinksTheSubscriptionPage() {
        String p = BattleCards.premium(List.of("🎟️ 5 tickets"), "https://vibecity.app");
        assertThat(p).contains("paid membership").contains("🎟️ 5 tickets")
                .contains("https://vibecity.app/subscription").contains("#1 on the battle ladder").contains("2000");
    }

    @Test
    void theDropReplySaysWhetherTheSongCanBeFeatured() {
        String yes = Battles.dropReply("link", new Game.DropReward(15, 1, false), new Judge.Verdict(7, List.of("ok")), true);
        assertThat(yes).contains("+15").contains("in the running").contains("socials").contains("7/10");
        String no = Battles.dropReply("link", new Game.DropReward(65, 5, true), new Judge.Verdict(4, List.of("quiet")), false);
        assertThat(no).contains("+65").contains("+50").contains("needs **6/10**").doesNotContain("socials");
    }
}
