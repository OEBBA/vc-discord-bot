package app.vibecity.bot;

import static app.vibecity.bot.CardsTest.all;
import static app.vibecity.bot.CardsTest.json;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import net.dv8tion.jda.api.interactions.components.buttons.Button;

class ShowcaseTest {

    @Test
    void onlyACancelledContestWithNoEntryAtAllGetsAShowcase() throws Exception {
        assertThat(Scheduler.showcaseFor(json("{'status':'CANCELLED','anyEntries':false,'entries':[]}")))
                .isEqualTo(Scheduler.Showcase.YES);
    }

    @Test
    void aCancelWithEvenOneEntryRefundedGetsNothing() throws Exception {
        // 1 to 9 entrants cancels Hit of the Day too; their refunded entries still count as entries
        assertThat(Scheduler.showcaseFor(json("{'status':'CANCELLED','anyEntries':true,'entries':[]}")))
                .isEqualTo(Scheduler.Showcase.NO);
    }

    @Test
    void aRealFinishedContestNeverGetsAShowcase() throws Exception {
        assertThat(Scheduler.showcaseFor(json("{'status':'COMPLETE','anyEntries':false,'entries':[]}")))
                .isEqualTo(Scheduler.Showcase.NO);
        assertThat(Scheduler.showcaseFor(json("{'status':'COMPLETE','anyEntries':true,'entries':[]}")))
                .isEqualTo(Scheduler.Showcase.NO);
    }

    @Test
    void openOrJudgingContestsAreCheckedAgainLater() throws Exception {
        for (String s : new String[] {"SIGNUP", "OPEN", "JUDGING", "NEEDS_REVIEW"}) {
            assertThat(Scheduler.showcaseFor(json("{'status':'" + s + "','anyEntries':false}")))
                    .as(s).isEqualTo(Scheduler.Showcase.WAIT);
        }
    }

    @Test
    void noClearAnswerMeansNoShowcase() throws Exception {
        // an app without the anyEntries field, or a garbled one: never risk covering a real contest
        assertThat(Scheduler.showcaseFor(json("{'status':'CANCELLED','entries':[]}"))).isEqualTo(Scheduler.Showcase.NO);
        assertThat(Scheduler.showcaseFor(json("{'status':'CANCELLED','anyEntries':'false'}"))).isEqualTo(Scheduler.Showcase.NO);
        assertThat(Scheduler.showcaseFor(json("{}"))).isEqualTo(Scheduler.Showcase.NO);
    }

    @Test
    void theCardIsLabelledAShowcaseWithNoPrizeAndReplaysTheLastPodium() throws Exception {
        String last = "{'contestId':'c0','title':'Vibe City Hit of the Day','totalPrize':'60.00','top':["
                + "{'place':1,'artistName':'Kairo','songTitle':'Midnight Static','songUrl':'https://vibecity.app/s/1','prize':'30.00'},"
                + "{'place':2,'artistName':'Luna','songTitle':'Glass Hearts','songUrl':'https://vibecity.app/s/2','prize':'20.00'}]}";
        Cards.Card c = Cards.showcase("c1", "Vibe City Hit of the Day", json(last), "https://vibecity.app/contest/HIT/enter");
        String text = all(c.embed());
        assertThat(text).contains("leads the showcase").contains("No entries tonight")
                .contains("Midnight Static").contains("Kairo").contains("Glass Hearts")
                .doesNotContain("$").doesNotContain("champion").doesNotContain("crown");
        assertThat(c.embed().getFooter().getText()).contains("not a contest result").contains("no prize")
                .doesNotContain("paid");
        assertThat(c.embed().getTitle()).isEqualTo("🎧 Midnight Static leads the showcase!");
        assertThat(c.embed().getColor()).isEqualTo(Cards.GOLD);   // looks like the results card
        assertThat(c.buttons()).extracting(Button::getLabel).containsExactly("Listen", "Listen", "Enter tonight");
    }

    @Test
    void withNoPastPodiumItShowsThreeSampleNamesFromTheLists() throws Exception {
        Cards.Card c = Cards.showcase("c1", "Vibe City Hit of the Day", null, null);
        String text = all(c.embed());
        assertThat(text).contains("leads the showcase").contains("Sample lineup (example artists)")
                .contains("doors are already open").doesNotContain("$").doesNotContain("champion");
        long artists = Cards.SHOWCASE_ARTISTS.stream().filter(text::contains).count();
        long songs = Cards.SHOWCASE_SONGS.stream().filter(text::contains).count();
        assertThat(artists).isEqualTo(3);
        assertThat(songs).isEqualTo(3);
        assertThat(c.buttons()).isEmpty();   // no real songs, so nothing to listen to
    }

    @Test
    void theSameNightAlwaysPicksTheSameNames() {
        assertThat(Cards.sample("c1")).usingRecursiveComparison().isEqualTo(Cards.sample("c1"));
        assertThat(Cards.sample("c1")).hasSize(3);
    }
}
