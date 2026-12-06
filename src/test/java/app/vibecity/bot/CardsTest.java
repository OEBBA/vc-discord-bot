package app.vibecity.bot;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

class CardsTest {

    static final ObjectMapper JSON = new ObjectMapper();

    static JsonNode json(String s) throws Exception {
        return JSON.readTree(s.replace('\'', '"'));
    }

    static final String HIT = "{'id':'hit1','category':'HIT','title':'Vibe City Hit of the Day','featured':true,"
            + "'prizeNow':'1250.5','maxPrize':'1000.00','entryFee':'5.00','entrants':14,"
            + "'closesAt':'2026-11-29T18:00-05:00','entryUrl':'https://vibecity.app/contest/HIT/enter'}";
    // 23:00 UTC = 18:00 Eastern
    static final long CLOSE_EPOCH = Instant.parse("2026-11-29T23:00:00Z").getEpochSecond();

    static String all(MessageEmbed e) {
        StringBuilder sb = new StringBuilder(String.valueOf(e.getTitle())).append('\n').append(String.valueOf(e.getDescription()));
        e.getFields().forEach(f -> sb.append('\n').append(f.getName()).append(": ").append(f.getValue()));
        return sb.toString();
    }

    @Test
    void doorsOpenShowsThePrizeTheCloseAndAnEnterButton() throws Exception {
        Cards.Card c = Cards.doorsOpen(json(HIT));
        String text = all(c.embed());
        assertThat(text).contains("Vibe City Hit of the Day").contains("$1,250.50").contains("up to $1,000.00")
                .contains("<t:" + CLOSE_EPOCH + ":R>");
        assertThat(c.buttons()).extracting(Button::getUrl).containsExactly("https://vibecity.app/contest/HIT/enter");
        assertThat(c.embed().getFooter().getText()).contains("18+");
    }

    @Test
    void tickerCountsDownWhileOpenAndSaysClosedAfter() throws Exception {
        Cards.Card open = Cards.ticker(json(HIT), Instant.parse("2026-11-29T20:00:00Z"));
        assertThat(all(open.embed())).contains("Entrants: 14").contains("<t:" + CLOSE_EPOCH + ":R>").contains("LIVE");
        assertThat(open.buttons()).hasSize(1);

        Cards.Card closed = Cards.ticker(json(HIT), Instant.parse("2026-11-29T23:00:01Z"));
        assertThat(all(closed.embed())).contains("Entries closed").contains("#results");
        assertThat(closed.buttons()).isEmpty();
    }

    @Test
    void walkoutNamesTheSongButNeverTheArtist() throws Exception {
        Cards.Card c = Cards.walkout(json("{'entryId':'e1','songTitle':'Night Drive','songUrl':'https://vibecity.app/contest/entry/e1',"
                + "'displayName':'Nova'}"), "Vibe City Hit of the Day", 3);
        assertThat(all(c.embed())).contains("Night Drive").contains("#3").doesNotContain("Nova");
        assertThat(c.embed().getColor()).isEqualTo(Cards.NEON.get(2));
        assertThat(c.buttons()).extracting(Button::getUrl).containsExactly("https://vibecity.app/contest/entry/e1");
    }

    @Test
    void lastCallPingsContestAlertsOnly() throws Exception {
        Cards.Card c = Cards.lastCall(json(HIT), "42");
        assertThat(c.content()).startsWith("<@&42>");
        assertThat(c.pingRoleId()).isEqualTo("42");
        assertThat(all(c.embed())).contains("In so far: 14").contains("$1,250.50");
    }

    @Test
    void lastCallIsDueOnlyInTheFinalHour() {
        Instant close = Instant.parse("2026-11-29T23:00:00Z");
        assertThat(Cards.lastCallDue(close, Instant.parse("2026-11-29T21:59:59Z"))).isFalse();
        assertThat(Cards.lastCallDue(close, Instant.parse("2026-11-29T22:00:00Z"))).isTrue();
        assertThat(Cards.lastCallDue(close, Instant.parse("2026-11-29T22:59:00Z"))).isTrue();
        assertThat(Cards.lastCallDue(close, close)).isFalse();
    }

    @Test
    void resultsListTheTop3WithListenButtonsAndEnterAgain() throws Exception {
        Cards.Card c = Cards.results(json("{'contestId':'c1','title':'Vibe City Hit of the Day','totalPrize':'100',"
                + "'top':[{'place':1,'artistName':'Nova','songTitle':'Gold','songUrl':'https://x/1','prize':'70'},"
                + "{'place':2,'artistName':'Kai','songTitle':'Silver','songUrl':'https://x/2','prize':'20'},"
                + "{'place':3,'artistName':'Lee','songTitle':'Bronze','songUrl':'https://x/3','prize':'10'}],"
                + "'reenterUrl':'https://vibecity.app/contest/HIT/enter?reenter=1'}"));
        String d = c.embed().getDescription();
        assertThat(d).contains("🥇 **Gold** by Nova · $70.00").contains("🥈 **Silver** by Kai").contains("🥉 **Bronze** by Lee · $10.00");
        assertThat(c.buttons()).extracting(Button::getUrl).containsExactly("https://x/1", "https://x/2", "https://x/3",
                "https://vibecity.app/contest/HIT/enter?reenter=1");
        assertThat(c.buttons().get(3).getLabel()).isEqualTo("Enter again tonight");
    }

    @Test
    void userTextCantFormatOrMention() {
        assertThat(Cards.md("**bold** @everyone")).isEqualTo("\\*\\*bold\\*\\* @​everyone");
    }

    @Test
    void mySongForSomeoneWhoEnteredAndHasAResult() throws Exception {
        Cards.Card c = Cards.mySong(json("{'artistName':'Nova','enteredTonight':true,"
                + "'hitOfTheDay':{'entered':true,'songTitle':'Night Drive','songUrl':'https://x/e','closesAt':'2026-11-29T18:00-05:00'},"
                + "'openEntries':[],'lastResult':{'title':'Hip Hop','songTitle':'Old One','rank':4,'of':12,'place':null,'judges':8.5,'peers':7,'fans':null,'percentile':73,'trend':{'direction':'up','change':2.4,'comparedWith':3},'judgeNote':'Great hook','prize':'0.00'}}"));
        String text = all(c.embed());
        assertThat(text).contains("on the lineup with **Night Drive**").contains("#4 of 12").contains("Judges 8.5 · Peers 7.0 · Fans –").contains("beat **73%**")
                .contains("Up 2.4 points vs your last 3").contains("Great hook").doesNotContain("won").doesNotContain("score");
        assertThat(c.buttons()).extracting(Button::getLabel).containsExactly("Your song page");
    }

    @Test
    void mySongForSomeoneNotEnteredTonight() throws Exception {
        Cards.Card c = Cards.mySong(json("{'artistName':'Nova','hitOfTheDay':{'entered':false,'signedUpNoSong':false,"
                + "'prizeNow':'50','entryUrl':'https://vibecity.app/contest/HIT/enter'},'openEntries':[],'lastResult':null}"));
        assertThat(all(c.embed())).contains("not on tonight's lineup yet").contains("$50.00");
        assertThat(c.buttons()).extracting(Button::getLabel).containsExactly("Enter tonight");
    }

    @Test
    void notLinkedPointsToConnectDiscord() {
        Cards.Card c = Cards.notLinked("http://localhost:8081");
        assertThat(c.buttons()).extracting(Button::getUrl).containsExactly("http://localhost:8081/affiliate");
        assertThat(c.embed().getDescription()).contains("Connect Discord");
    }

    @Test
    void tonightWithNothingOpen() throws Exception {
        Cards.Card c = Cards.tonight(json("{'contests':[]}"), Instant.now());
        assertThat(c.embed().getTitle()).contains("stage is dark");
    }

    @Test
    void resultsCrownTheWinner() throws Exception {
        Cards.Card c = Cards.results(json("{'contestId':'c1','title':'Vibe City Hit of the Day','totalPrize':'100',"
                + "'top':[{'place':1,'artistName':'Nova','songTitle':'Gold','songUrl':'https://x/1','prize':'70'}]}"));
        assertThat(c.embed().getTitle()).isEqualTo("👑 Gold takes the crown!");
        assertThat(c.embed().getDescription()).contains("**Nova** is tonight's Vibe City Hit of the Day champion");
    }

    @Test
    void thePrizeMeterFillsTowardTheCap() throws Exception {
        assertThat(Cards.meter(json("{'prizeNow':'500','maxPrize':'1000'}"))).isEqualTo("▰▰▰▰▰▱▱▱▱▱");
        assertThat(Cards.meter(json("{'prizeNow':'5','maxPrize':'1000'}"))).isEqualTo("▰▱▱▱▱▱▱▱▱▱");
        assertThat(Cards.meter(json("{'prizeNow':'2000','maxPrize':'1000'}"))).isEqualTo("▰▰▰▰▰▰▰▰▰▰");
    }

    @Test
    void theTickerHeatsUpAsTheCloseNears() {
        assertThat(Cards.heatColor(java.time.Duration.ofHours(5))).isEqualTo(Cards.GOLD);
        assertThat(Cards.heatColor(java.time.Duration.ofHours(2))).isEqualTo(Cards.ORANGE);
        assertThat(Cards.heatColor(java.time.Duration.ofMinutes(30))).isEqualTo(Cards.RED);
    }

    @Test
    void theSameCardAlwaysReadsTheSame() {
        assertThat(Cards.pick(Cards.WALKOUT_INTROS, "entry-1")).isEqualTo(Cards.pick(Cards.WALKOUT_INTROS, "entry-1"));
        long distinct = java.util.stream.IntStream.range(0, 40)
                .mapToObj(i -> Cards.pick(Cards.WALKOUT_INTROS, "e" + i)).distinct().count();
        assertThat(distinct).isGreaterThan(1);
    }

    @Test
    void statusLineShowsThePot() throws Exception {
        assertThat(Cards.presence(json(HIT), Instant.parse("2026-11-29T20:00:00Z"))).isEqualTo("🏆 $1,250.50 on the line · 14 in");
        assertThat(Cards.presence(json(HIT), Instant.parse("2026-11-29T23:30:00Z"))).contains("Judging");
        assertThat(Cards.presence(null, Instant.now())).contains("Waiting");
    }

    @Test
    void mySongCheersByPlacing() {
        assertThat(Cards.hype(1, 20)).contains("Champion");
        assertThat(Cards.hype(3, 20)).contains("Podium");
        assertThat(Cards.hype(5, 20)).contains("Top quarter");
        assertThat(Cards.hype(15, 20)).contains("Run it back");
    }

    @Test
    void whenDiscordRefusesTheButtonsTheLinksGoIntoTheText() throws Exception {
        Cards.Card c = Cards.doorsOpen(json(HIT));
        assertThat(Poster.withLinks(c).getDescription()).contains("Enter tonight: https://vibecity.app/contest/HIT/enter");
    }
}
