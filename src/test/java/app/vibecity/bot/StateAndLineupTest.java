package app.vibecity.bot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Restarts don't double-post (state file), the lineup's paging, and reading .env. */
class StateAndLineupTest {

    @TempDir Path dir;

    @Test
    void stateSurvivesARestart() {
        Path f = dir.resolve("bot-state.json");
        BotState s = BotState.load(f);
        assertThat(s.seeded).isFalse();
        s.doorsPosted.add("c1");
        s.walkoutsPosted.add("e1");
        s.lineupSince.put("c1", "2026-11-29T17:05-05:00");
        s.tickerMessageId = "m1";
        s.seeded = true;
        s.save();

        BotState again = BotState.load(f);
        assertThat(again.doorsPosted).containsExactly("c1");
        assertThat(again.walkoutsPosted).containsExactly("e1");
        assertThat(again.lineupSince).containsEntry("c1", "2026-11-29T17:05-05:00");
        assertThat(again.tickerMessageId).isEqualTo("m1");
        assertThat(again.seeded).isTrue();
    }

    @Test
    void aBrokenStateFileStartsFreshInsteadOfCrashing() throws Exception {
        Path f = dir.resolve("bot-state.json");
        Files.writeString(f, "{not json");
        assertThat(BotState.load(f).doorsPosted).isEmpty();
    }

    @Test
    void oldIdsAreTrimmedNewestKept() {
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < 10; i++) ids.add("id" + i);
        BotState.trim(ids, 3);
        assertThat(ids).containsExactly("id7", "id8", "id9");
    }

    static JsonNode entries(String json) throws Exception {
        return new ObjectMapper().readTree(json.replace('\'', '"'));
    }

    @Test
    void lineupPostsOnlyNewEntriesAndMovesPastReplacedOnes() throws Exception {
        JsonNode list = entries("[{'entryId':'a','submittedAt':'t1'},{'entryId':'b','submittedAt':'t2'},{'entryId':'c','submittedAt':'t3'}]");
        Lineup.Plan p = Lineup.plan(list, Set.of("b"), 8, null);
        assertThat(p.post()).extracting(n -> n.path("entryId").asText()).containsExactly("a", "c");
        assertThat(p.since()).isEqualTo("t3");
    }

    @Test
    void aRushIsSpreadOverMinutesWithoutSkippingAnyone() throws Exception {
        JsonNode list = entries("[{'entryId':'a','submittedAt':'t1'},{'entryId':'b','submittedAt':'t2'},{'entryId':'c','submittedAt':'t3'}]");
        Lineup.Plan p = Lineup.plan(list, Set.of(), 2, "t0");
        assertThat(p.post()).extracting(n -> n.path("entryId").asText()).containsExactly("a", "b");
        // next minute asks again from b, so c isn't lost
        assertThat(p.since()).isEqualTo("t2");
    }

    @Test
    void nothingNewKeepsThePlace() throws Exception {
        Lineup.Plan p = Lineup.plan(entries("[]"), Set.of(), 8, "t5");
        assertThat(p.post()).isEmpty();
        assertThat(p.since()).isEqualTo("t5");
    }

    @Test
    void envFileIsReadAndRealEnvironmentWins() throws Exception {
        Path env = dir.resolve(".env");
        Files.writeString(env, """
                # comment
                DISCORD_TOKEN="from-file"
                DISCORD_GUILD_ID=123
                VIBECITY_API_URL=http://localhost:8081/
                BOT_API_SECRET='s'
                APP_PUBLIC_URL=http://localhost:8081
                """);
        Config c = Config.load(env, Map.of("DISCORD_TOKEN", "from-env"));
        assertThat(c.token()).isEqualTo("from-env");
        assertThat(c.apiSecret()).isEqualTo("s");
        assertThat(c.apiUrl()).isEqualTo("http://localhost:8081");
        assertThat(c.toString()).doesNotContain("from-env").doesNotContain("'s'");
    }

    @Test
    void missingSettingsAreNamed() {
        assertThatThrownBy(() -> Config.load(dir.resolve("none"), Map.of("DISCORD_TOKEN", "x")))
                .hasMessageContaining("DISCORD_GUILD_ID").hasMessageContaining("BOT_API_SECRET");
    }

    @Test
    void singerReplacesVocalistAndRemembersTheOldName() {
        ServerLayout.Role singer = ServerLayout.ROLES.stream().filter(r -> r.name().equals("Singer")).findFirst().orElseThrow();
        assertThat(singer.formerNames()).containsExactly("Vocalist");
        assertThat(singer.selfAssign()).isTrue();
        assertThat(ServerLayout.ROLES).noneMatch(r -> r.name().equals("Vocalist"));
    }

    @Test
    void onlyThePickerRolesCanBeSelfAssigned() {
        assertThat(ServerLayout.ROLES.stream().filter(ServerLayout.Role::selfAssign).map(ServerLayout.Role::name))
                .contains("Producer", "Contest Alerts").doesNotContain("Admin", "Mod", "Judge", "Hit of the Day Champion");
    }
}
