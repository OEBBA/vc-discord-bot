package app.vibecity.bot;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;

/**
 * The bot's timed posts, from polling the app (one thread, so posts never race each other):
 * <ul>
 *   <li>every minute: "Doors open" for a new Hit of the Day (#tonight), walkout cards for new entries
 *       (#tonights-lineup), the last call an hour before the close (#tonight, pinging Contest Alerts) and the results
 *       card when a Hit of the Day finishes (#results);</li>
 *   <li>every 5 minutes: the pinned prize ticker in #tonight is edited.</li>
 * </ul>
 * If the app is down, the run is skipped and logged once until it's back: no retries in a loop, no spam.
 * What's been posted is saved in {@link BotState}, so a restart doesn't post anything twice.
 */
public class Scheduler {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Scheduler.class);

    private final JDA jda;
    private final String guildId;
    private final VibeCityApi api;
    private final BotState state;
    private final Clock clock;
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "vibecity-jobs");
        t.setDaemon(true);
        return t;
    });
    private boolean apiDown;
    private JsonNode lastFeatured;

    public Scheduler(JDA jda, String guildId, VibeCityApi api, BotState state, Clock clock) {
        this.jda = jda;
        this.guildId = guildId;
        this.api = api;
        this.state = state;
        this.clock = clock;
    }

    public void start() {
        exec.scheduleWithFixedDelay(() -> safely("minute", this::everyMinute), 5, 60, TimeUnit.SECONDS);
        exec.scheduleWithFixedDelay(() -> safely("ticker", this::updateTicker), 20, 300, TimeUnit.SECONDS);
    }

    /** Runs blocking work (like /setup-server) on the jobs thread, after any post in progress. */
    public void submit(Runnable r) {
        exec.execute(() -> safely("task", r::run));
    }

    public void stop() {
        exec.shutdownNow();
        state.save();
    }

    // ---------- jobs ----------

    void everyMinute() throws VibeCityApi.ApiException {
        Guild guild = guild();
        if (guild == null) return;
        if (!state.seeded) seed();

        JsonNode tonight = api.tonight();
        JsonNode featured = featured(tonight);
        lastFeatured = featured;
        Instant now = clock.instant();

        if (featured != null) {
            String id = featured.path("id").asText();
            if (!id.isEmpty() && state.closeWatch.add(id)) state.save();
            TextChannel tonightCh = ServerSetup.text(guild, ServerLayout.TONIGHT);
            if (tonightCh != null && !state.doorsPosted.contains(id)) {
                Poster.send(tonightCh, Cards.doorsOpen(featured));
                state.doorsPosted.add(id);
                state.save();
                log.info("Doors open posted for {}", id);
            }
            if (!id.equals(state.tickerContestId)) updateTicker();
            if (tonightCh != null && !state.lastCallPosted.contains(id) && Cards.lastCallDue(Cards.instant(featured, "closesAt"), now)) {
                Role alerts = guild.getRolesByName(ServerLayout.CONTEST_ALERTS, true).stream().findFirst().orElse(null);
                Poster.send(tonightCh, Cards.lastCall(featured, alerts == null ? null : alerts.getId()));
                state.lastCallPosted.add(id);
                state.save();
                log.info("Last call posted for {}", id);
            }
            // the contest the lineup followed has closed: post what's left of it first, and only move on once that
            // actually ran (if #tonights-lineup doesn't exist yet, it's tried again next minute)
            boolean caughtUp = state.lineupContestId == null || state.lineupContestId.equals(id) || lineup(guild, state.lineupContestId);
            if (caughtUp) {
                state.lineupContestId = id;
                lineup(guild, id);
            }
        }

        Optional<JsonNode> results = api.latestResults();
        if (results.isPresent()) {
            String rid = results.get().path("contestId").asText();
            TextChannel ch = ServerSetup.text(guild, ServerLayout.RESULTS);
            if (ch != null && !rid.isEmpty() && !state.resultsPosted.contains(rid)) {
                Poster.send(ch, Cards.results(results.get()));
                state.resultsPosted.add(rid);
                state.save();
                log.info("Results posted for {}", rid);
            }
        }

        showcase(guild, featured);
    }

    /**
     * Checks the Hit of the Day contests that have closed: one nobody entered at all gets a showcase card in #results.
     * Anything else (a real result, a cancel with even one entry, an unclear answer) posts nothing extra.
     */
    private void showcase(Guild guild, JsonNode open) throws VibeCityApi.ApiException {
        String openId = open == null ? "" : open.path("id").asText();
        for (String id : java.util.List.copyOf(state.closeWatch)) {
            if (id.equals(openId)) continue;   // still taking entries
            Optional<JsonNode> page = api.entries(id, null);
            Showcase verdict = page.map(Scheduler::showcaseFor).orElse(Showcase.NO);
            if (verdict == Showcase.WAIT) continue;
            if (verdict == Showcase.YES && !state.showcasePosted.contains(id)) {
                TextChannel ch = ServerSetup.text(guild, ServerLayout.RESULTS);
                if (ch == null) continue;   // try again once #results exists
                String title = page.get().path("contestTitle").asText("Hit of the Day");
                String enterUrl = open == null ? null : open.path("entryUrl").asText(null);
                Poster.send(ch, Cards.showcase(id, title,api.latestResults().orElse(null), enterUrl));
                state.showcasePosted.add(id);
                log.info("Showcase round posted for {} (nobody entered)", id);
            }
            state.closeWatch.remove(id);
            state.save();
        }
    }

    enum Showcase { YES, NO, WAIT }

    /**
     * YES only for a cancelled contest the app firmly says has no entry on record (refunded ones count as entries).
     * Still open or being judged: WAIT. Finished, or no clear answer (e.g. an older app without the field): NO.
     */
    static Showcase showcaseFor(JsonNode page) {
        String status = page.path("status").asText("");
        switch (status) {
            case "SIGNUP", "OPEN", "JUDGING", "NEEDS_REVIEW": return Showcase.WAIT;
            case "CANCELLED": break;
            default: return Showcase.NO;
        }
        JsonNode any = page.get("anyEntries");
        return any != null && any.isBoolean() && !any.booleanValue() ? Showcase.YES : Showcase.NO;
    }

    /** Posts new walkouts for a contest. True if it ran (channel there, app answered), false to try again later. */
    private boolean lineup(Guild guild, String contestId) throws VibeCityApi.ApiException {
        TextChannel ch = ServerSetup.text(guild, ServerLayout.LINEUP);
        if (ch == null) return false;
        Optional<JsonNode> page = api.entries(contestId, state.lineupSince.get(contestId));
        if (page.isEmpty()) return true;   // contest is gone: nothing left to post
        String title = page.get().path("contestTitle").asText("Hit of the Day");
        Lineup.Plan plan = Lineup.plan(page.get().path("entries"), state.walkoutsPosted, Lineup.MAX_PER_MINUTE,
                state.lineupSince.get(contestId));
        for (JsonNode e : plan.post()) {
            int number = state.lineupCount.merge(contestId, 1, Integer::sum);
            Poster.send(ch, Cards.walkout(e, title, number));
            state.walkoutsPosted.add(e.path("entryId").asText());
        }
        if (plan.since() != null) state.lineupSince.put(contestId, plan.since());
        if (!plan.post().isEmpty()) {
            state.save();
            log.info("Posted {} walkout(s) for {}", plan.post().size(), contestId);
        }
        return true;
    }

    /** Edits the pinned ticker in #tonight (or posts and pins a new one if it's gone). */
    void updateTicker() throws VibeCityApi.ApiException {
        Guild guild = guild();
        if (guild == null) return;
        JsonNode featured = featured(api.tonight());
        if (featured == null) featured = lastFeatured;   // between contests: keep showing the last one as closed
        jda.getPresence().setActivity(net.dv8tion.jda.api.entities.Activity.customStatus(Cards.presence(featured, clock.instant())));
        if (featured == null) return;
        TextChannel ch = ServerSetup.text(guild, ServerLayout.TONIGHT);
        if (ch == null) return;
        Cards.Card card = Cards.ticker(featured, clock.instant());
        if (state.tickerMessageId != null) {
            try {
                Poster.edit(ch, state.tickerMessageId, card);
                state.tickerContestId = featured.path("id").asText();
                state.save();
                return;
            } catch (ErrorResponseException e) {
                if (e.getErrorResponse() != ErrorResponse.UNKNOWN_MESSAGE) throw e;
                log.info("The pinned ticker was deleted; posting a new one");
            }
        }
        Message m = Poster.send(ch, card);
        try {
            m.pin().complete();
        } catch (ErrorResponseException e) {
            log.warn("Couldn't pin the ticker ({}). Give the bot Pin Messages / Manage Messages in #tonight.", e.getMeaning());
        }
        state.tickerMessageId = m.getId();
        state.tickerContestId = featured.path("id").asText();
        state.save();
    }

    /** First run: what's already finished is old news, so it's marked as posted instead of being announced. */
    private void seed() throws VibeCityApi.ApiException {
        api.latestResults().ifPresent(r -> state.resultsPosted.add(r.path("contestId").asText()));
        state.seeded = true;
        state.save();
        log.info("First run: existing results marked as already posted");
    }

    /** The Hit of the Day (featured) among tonight's contests, or the first one. */
    static JsonNode featured(JsonNode tonight) {
        JsonNode contests = tonight.path("contests");
        if (!contests.isArray() || contests.isEmpty()) return null;
        for (JsonNode c : contests) if (c.path("featured").asBoolean()) return c;
        return contests.get(0);
    }

    private Guild guild() {
        Guild g = jda.getGuildById(guildId);
        if (g == null) log.warn("The bot isn't in server {} (check DISCORD_GUILD_ID and the invite)", guildId);
        return g;
    }

    interface Job { void run() throws Exception; }

    private void safely(String name, Job job) {
        try {
            job.run();
            if (apiDown) {
                apiDown = false;
                log.info("VibeCity API is back");
            }
        } catch (VibeCityApi.ApiException e) {
            if (!apiDown) log.warn("Skipping {}: {} (logged once until it's back)", name, e.getMessage());
            apiDown = true;
        } catch (Exception e) {
            log.error("{} failed: {}", name, e.toString());
        }
    }
}
