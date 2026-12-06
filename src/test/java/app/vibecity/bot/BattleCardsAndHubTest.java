package app.vibecity.bot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.ItemComponent;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

/** Battle posts, the /vibecity pages, and the real ffmpeg on a generated song. */
class BattleCardsAndHubTest {

    GameTest.TestClock clock = new GameTest.TestClock(Instant.parse("2026-12-15T17:00:00Z"));
    Db db = Db.memory();
    Game game = new Game(db, clock);
    Hub hub = new Hub(game, null, null, null);

    @AfterEach
    void close() {
        db.close();
    }

    static String text(net.dv8tion.jda.api.entities.MessageEmbed e) {
        return e.getTitle() + "\n" + e.getDescription() + "\n" + (e.getFooter() == null ? "" : e.getFooter().getText())
                + e.getFields().stream().map(f -> "\n" + f.getName() + "\n" + f.getValue()).reduce("", String::concat);
    }

    static List<String> ids(List<ActionRow> rows) {
        return rows.stream().flatMap(r -> r.getComponents().stream()).map(c -> c instanceof Button b ? b.getId()
                : ((ItemComponent) c).getType().name()).toList();
    }

    BattleCards.Side a = new BattleCards.Side("1", "Nova", "Night Drive");
    BattleCards.Side b = new BattleCards.Side("2", "Kai", "Sun *Up*");

    @Test
    void aLiveBattleShowsBothSongsTheCountdownAndOnlyTheVoteTotal() {
        Cards.Card c = BattleCards.live(12, a, b, Instant.ofEpochSecond(2_000_000_000L), 7);
        String t = text(c.embed());
        assertThat(t).contains("Battle #12").contains("Night Drive").contains("Sun \\*Up\\*").contains("<t:2000000000:R>")
                .contains("**7** votes in so far").contains("VibeCity Judge (up to 10) + 1 point per crowd vote");
        assertThat(c.buttons()).extracting(Button::getId).containsExactly("vote:12:A", "vote:12:B");
    }

    @Test
    void theResultIsOneScorePerSide() {
        String t = text(BattleCards.finished(12, a, b, new Game.Result(12, "B", 11, 13, -16, 16)).embed());
        assertThat(t).contains("**Sun \\*Up\\***").contains("**13–11**").contains("(+16 rating)").contains("(-16 rating)")
                .doesNotContain("Judge 9").doesNotContain("votes:");
        assertThat(text(BattleCards.finished(3, a, b, new Game.Result(3, "DRAW", 9, 9, 0, 0)).embed())).contains("draw, 9–9");
    }

    @Test
    void theChampionsMessageExplainsPremiumTicketsAndHowToClaim() {
        String linked = BattleCards.championDm("2026-12", List.of("5 Premium Entry Tickets a month", "Unlimited gig applications"),
                5, true, "https://vibecity.app").getDescription();
        assertThat(linked).contains("one month of VibeCity Premium").contains("Unlimited gig applications")
                .contains("5 this month").contains("adds $0 to the prize").contains("already on your VibeCity account");
        String notLinked = BattleCards.championDm("2026-12", List.of(), 5, false, "x").getDescription();
        assertThat(notLinked).contains("/link").contains("delivers your month");
    }

    @Test
    void theReviewCardHasApproveAndStolen() {
        var rec = java.util.Map.<String, Object>of("rating", 1100, "wins", 6, "losses", 1, "draws", 0);
        Cards.Card c = BattleCards.review("2026-12", "99", "Nova", rec, List.of());
        assertThat(c.buttons()).extracting(Button::getId).containsExactly("review:2026-12:ok:99", "review:2026-12:stolen:99");
    }

    // ---------- the hub ----------

    @Test
    void everyPageHasTheNavigationRow() {
        for (Hub.Page p : Hub.Page.values()) {
            Hub.View v = hub.page(p, 0, "me", "g");
            assertThat(ids(v.rows())).contains("hub:LADDER", "hub:BATTLE", "hub:TUNE", "hub:QUESTS", "hub:SHOP");
            assertThat(ids(v.rows())).doesNotHaveDuplicates();
        }
    }

    @Test
    void theLeaderboardIsPaged() {
        for (int i = 0; i < 12; i++) {
            game.join("g", "p" + i, "Player " + i, game.addSong("p" + i, "s", "x", new int[0], 100.0, i, "", null), null);
            if (i % 2 == 1) {
                clock.plus(Duration.ofMinutes(10));
                for (var bt : game.due()) game.finish(Db.num(bt, "id"));
            }
        }
        Hub.View first = hub.page(Hub.Page.LADDER, 0, "p11", "g");
        assertThat(text(first.embed())).contains("Page 1 of 2").contains("You're **#");
        assertThat(ids(first.rows())).contains("hub:LADDER:1");
        Hub.View second = hub.page(Hub.Page.LADDER, 1, "p11", "g");
        assertThat(text(second.embed())).contains("Page 2 of 2").contains("#11");
    }

    @Test
    void questsAndShopExplainWhatPointsEarn() {
        String quests = text(hub.page(Hub.Page.QUESTS, 0, "me", "g").embed());
        assertThat(quests).contains("Vote in 5 battles").contains("Fight a battle").contains("/daily").contains("Weekly bonus");
        String shop = text(hub.page(Hub.Page.SHOP, 0, "me", "g").embed());
        for (Game.Item it : Game.Item.values()) assertThat(shop).contains(it.label).contains(String.valueOf(it.price));
        assertThat(ids(hub.page(Hub.Page.SHOP, 0, "me", "g").rows())).contains("STRING_SELECT");
    }

    @Test
    void theBattlePageExplainsTheRulesAndOffersToLeaveTheQueue() {
        game.join("g", "me", "Me", game.addSong("me", "s", "x", new int[0], 100.0, 5, "", null), null);
        Hub.View v = hub.page(Hub.Page.BATTLE, 0, "me", "g");
        assertThat(text(v.embed())).contains("10 minutes").contains("i_own_this").contains("month of VibeCity Premium")
                .contains("You're in the queue");
        assertThat(ids(v.rows())).contains("hub:leave");
    }

    @Test
    void titlesCantCarryMentionsOrLinks() {
        assertThat(Hub.titleProblem("Night Owl")).isNull();
        assertThat(Hub.titleProblem("@everyone")).isNotNull();
        assertThat(Hub.titleProblem("join discord.gg/x")).isNotNull();
        assertThat(Hub.titleProblem("x")).isNotNull();
    }

    // ---------- the real ffmpeg ----------

    @Test
    void ffmpegListensToARealFile(@TempDir Path dir) throws Exception {
        Audio audio = new Audio("ffmpeg", "ffprobe");
        assumeTrue(audio.available(), "ffmpeg isn't installed here");
        Path f = dir.resolve("tone.mp3");
        Process p = new ProcessBuilder("ffmpeg", "-hide_banner", "-v", "error", "-y", "-f", "lavfi", "-i",
                "sine=frequency=330:duration=40", "-f", "lavfi", "-i", "anoisesrc=d=40:a=0.2", "-filter_complex", "amix=inputs=2",
                "-metadata", "artist=Drake", f.toString()).inheritIO().start();
        assertThat(p.waitFor()).isZero();

        Audio.Analysis a = audio.analyze(f);

        assertThat(a.duration()).isBetween(39.0, 41.0);
        assertThat(a.lufs()).isNotNull();
        assertThat(a.truePeak()).isNotNull();
        assertThat(a.fingerprint().length).isGreaterThan(100);
        assertThat(a.tags()).containsEntry("artist", "Drake");
        assertThat(new Rights(List.of("Drake")).problem("my song", a.tags())).isNotNull();
        assertThat(Judge.similarity(a.fingerprint(), audio.analyze(f).fingerprint())).isEqualTo(1.0);
        assertThat(Files.size(f)).isPositive();
    }
}
