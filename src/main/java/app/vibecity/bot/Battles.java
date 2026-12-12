package app.vibecity.bot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.UserSnowflake;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder;

/**
 * Battles in Discord, all inside the bot (no VibeCity account needed to play):
 * <ul>
 *   <li>{@code /battle song title i_own_this [opponent]}: checks the song (your own? not a famous artist's, not a
 *       download, not another account's recording), the VibeCity Judge listens, then it's matched or waits.</li>
 *   <li>A match is posted in #battles with both songs attached and vote buttons for 10 minutes.</li>
 *   <li>The bell: one score per side (Judge + votes), the ladder (Elo) moves, points and quests are paid.</li>
 *   <li>{@code /battle-void} (mods): a stolen song is voided everywhere and its owner gets a strike.</li>
 *   <li>Monthly seasons: the #1 is reviewed in #mod-review, then gets a month of Premium in the app automatically.</li>
 * </ul>
 * Discord work runs on its own thread, so a slow song check never holds up other posts.
 */
public class Battles {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Battles.class);

    public static final String BATTLES = "⚔・song-wars-battles";
    public static final String LADDER = "🏆・ladder";
    public static final String MOD_REVIEW = "mod-review";
    public static final String CHAMPION_ROLE = "Battle Champion";
    public static final long MAX_UPLOAD = 25L * 1024 * 1024;
    static final Set<String> AUDIO = Set.of("mp3", "wav", "m4a", "aac", "ogg", "oga", "flac", "opus");
    static final Duration KEEP_FILES = Duration.ofDays(70);

    /** Ladder tier roles by rating (after 3 battles in the season). */
    record Tier(String role, int min, int color) {}
    static final List<Tier> TIERS = List.of(new Tier("Diamond Battler", 1200, 0x22D3EE), new Tier("Gold Battler", 1120, 0xFFC940),
            new Tier("Silver Battler", 1050, 0xC0C7D0), new Tier("Bronze Battler", 0, 0xCD7F32));
    static final int TIER_MIN_BATTLES = 3;

    private final JDA jda;
    private final Game game;
    private final Audio audio;
    private final Rights rights;
    private final VibeCityApi api;
    private final Config config;
    private final Path songsDir;
    private final boolean audioOk;
    private final Map<Long, Long> shownVotes = new HashMap<>();
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "battles");
        t.setDaemon(true);
        return t;
    });

    public Battles(JDA jda, Game game, Audio audio, Rights rights, VibeCityApi api, Config config) {
        this.jda = jda;
        this.game = game;
        this.audio = audio;
        this.rights = rights;
        this.api = api;
        this.config = config;
        this.songsDir = config.songsDir();
        this.audioOk = audio.available();
        if (!audioOk) log.warn("ffmpeg isn't installed: the Judge gives 0 and fingerprints are skipped. Install ffmpeg.");
        log.info("Battles ready: {} blocked names, songs in {}", rights.size(), songsDir.toAbsolutePath());
    }

    public Game game() {
        return game;
    }

    public void start() {
        exec.scheduleWithFixedDelay(() -> safely("bell", this::ringBells), 10, 15, TimeUnit.SECONDS);
        exec.scheduleWithFixedDelay(() -> safely("live cards", this::refreshLiveCards), 30, 30, TimeUnit.SECONDS);
        exec.scheduleWithFixedDelay(() -> safely("hourly", this::hourly), 40, 3600, TimeUnit.SECONDS);
        exec.scheduleWithFixedDelay(() -> safely("boards", this::refreshBoards), 60, 600, TimeUnit.SECONDS);
    }

    public void stop() {
        exec.shutdownNow();
    }

    public void submit(Runnable r) {
        exec.execute(() -> safely("task", r::run));
    }

    // ---------- /battle ----------

    public void battle(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        if (guild == null) {
            event.reply("Battles happen in a server. Run /battle there.").setEphemeral(true).queue();
            return;
        }
        boolean own = event.getOption("i_own_this").getAsBoolean();
        if (!own) {
            event.reply("🙅 Battles are only for songs **you made or own the rights to**. Covers, remixes of other people's "
                    + "songs and songs you downloaded can't battle. Got one of your own? Run /battle again. 🎤")
                    .setEphemeral(true).queue();
            return;
        }
        TextChannel ch = ServerSetup.text(guild, BATTLES);
        if (ch == null) {
            event.reply("This server doesn't have a #" + BATTLES + " channel yet. An admin can add it with /setup-server.").setEphemeral(true).queue();
            return;
        }
        var file = event.getOption("song").getAsAttachment();
        String title = event.getOption("title").getAsString().strip();
        var opp = event.getOption("opponent");
        String opponent = opp == null ? null : opp.getAsUser().getId();
        String me = event.getUser().getId();
        String name = displayName(event.getMember(), event.getUser().getEffectiveName());
        String ext = ext(file.getFileName());
        if (!AUDIO.contains(ext) && (file.getContentType() == null || !file.getContentType().startsWith("audio/"))) {
            event.reply("That isn't an audio file. Send an MP3, WAV, M4A, OGG or FLAC.").setEphemeral(true).queue();
            return;
        }
        if (file.getSize() > MAX_UPLOAD) {
            event.reply("That file's over 25 MB. An MP3 export works great.").setEphemeral(true).queue();
            return;
        }
        if (title.isEmpty() || title.length() > 80) {
            event.reply("Give the song a title of 1 to 80 characters.").setEphemeral(true).queue();
            return;
        }
        if (me.equals(opponent)) {
            event.reply("You can't battle yourself. 😄 Leave **opponent** empty to get matched.").setEphemeral(true).queue();
            return;
        }
        if (opp != null && opp.getAsUser().isBot()) {
            event.reply("Bots don't battle (yet). Pick a person, or leave **opponent** empty.").setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue();
        InteractionHook hook = event.getHook();
        submit(() -> checkAndJoin(hook, guild, ch, me, name, title, ext.isEmpty() ? "mp3" : ext, file.getProxy(), opponent));
    }

    // ---------- /drop: one song a day in #premieres ----------

    public static final String PREMIERES = "premieres";

    /** {@code /drop song title i_own_this [share_on_socials]}: the same file and rights checks as /battle. */
    public void drop(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        if (guild == null) {
            event.reply("Drops happen in a server. Run /drop there.").setEphemeral(true).queue();
            return;
        }
        if (!event.getOption("i_own_this").getAsBoolean()) {
            event.reply("🙅 Drops are only for songs **you made or own the rights to**. Got one of your own? Run /drop again. 🎤")
                    .setEphemeral(true).queue();
            return;
        }
        TextChannel ch = ServerSetup.text(guild, PREMIERES);
        if (ch == null) {
            event.reply("This server doesn't have a #premieres channel yet. An admin can add it with /setup-server.").setEphemeral(true).queue();
            return;
        }
        var file = event.getOption("song").getAsAttachment();
        String title = event.getOption("title").getAsString().strip();
        var social = event.getOption("share_on_socials");
        boolean socialOk = social != null && social.getAsBoolean();
        String ext = ext(file.getFileName());
        if (!AUDIO.contains(ext) && (file.getContentType() == null || !file.getContentType().startsWith("audio/"))) {
            event.reply("That isn't an audio file. Send an MP3, WAV, M4A, OGG or FLAC.").setEphemeral(true).queue();
            return;
        }
        if (file.getSize() > MAX_UPLOAD) {
            event.reply("That file's over 25 MB. An MP3 export works great.").setEphemeral(true).queue();
            return;
        }
        if (title.isEmpty() || title.length() > 80) {
            event.reply("Give the song a title of 1 to 80 characters.").setEphemeral(true).queue();
            return;
        }
        String me = event.getUser().getId();
        String name = displayName(event.getMember(), event.getUser().getEffectiveName());
        event.deferReply(true).queue();
        InteractionHook hook = event.getHook();
        submit(() -> checkAndDrop(hook, guild, ch, me, name, title, ext.isEmpty() ? "mp3" : ext, file.getProxy(), socialOk));
    }

    private void checkAndDrop(InteractionHook hook, Guild guild, TextChannel ch, String me, String name, String title,
                              String ext, net.dv8tion.jda.api.utils.AttachmentProxy proxy, boolean socialOk) {
        game.player(me, name);
        if (Db.num(game.playerRow(me), "banned") > 0) {
            hook.editOriginal("🚫 You can't drop songs anymore: " + Game.STRIKES_TO_BAN + " songs of yours were found to be someone else's.").queue();
            return;
        }
        if (game.droppedToday(me)) {
            hook.editOriginal("🎧 You already dropped a song today. One a day: come back tomorrow (midnight Eastern)!").queue();
            return;
        }
        hook.editOriginal("🎧 The VibeCity Judge is listening to **" + Cards.md(title) + "**…").queue();
        Path tmp;
        try {
            Files.createDirectories(songsDir);
            tmp = Files.createTempFile(songsDir, "drop-", "." + ext);
            try (InputStream in = proxy.download().get(90, TimeUnit.SECONDS)) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("Couldn't download a drop: {}", e.toString());
            hook.editOriginal("I couldn't download that file. Please try again.").queue();
            return;
        }
        try {
            Audio.Analysis a = audioOk ? audio.analyze(tmp) : new Audio.Analysis(null, null, null, null, null, Map.of(), new int[0]);
            String problem = rights.problem(title, a.tags());
            if (problem != null) {
                hook.editOriginal("🙅 This looks like someone else's song: " + problem + ".\nDrops are for your own music. "
                        + "If it really is yours, rename it (and clear the file's artist tags) and try again.").queue();
                return;
            }
            if (audioOk && a.duration() != null && a.duration() < 30) {
                hook.editOriginal("That's under 30 seconds. Drop a real song (1:30 or more scores best).").queue();
                return;
            }
            var same = game.sameRecording(me, a.fingerprint());
            if (same.isPresent()) {
                hook.editOriginal(Db.num(same.get(), "voided") > 0
                        ? "🚫 This recording was removed (it wasn't the uploader's own)."
                        : "🙅 This exact recording belongs to another account. Only the artist can drop their song.").queue();
                return;
            }
            Judge.Verdict v = audioOk ? Judge.score(a) : new Judge.Verdict(0, List.of("The Judge is offline right now."));
            long songId = game.addSong(me, title, sha256(tmp), a.fingerprint(), a.duration(), v.points(),
                    String.join("\n", v.notes()), null);
            Path keep = songsDir.resolve(songId + "." + ext);
            Files.move(tmp, keep, StandardCopyOption.REPLACE_EXISTING);
            game.db().update("UPDATE songs SET file = ? WHERE id = ?", keep.toString(), songId);
            long dropId = game.addDrop(me, songId, v.points(), socialOk);

            String fileName = title.replaceAll("[^A-Za-z0-9 _-]", "").strip();
            Message m = send(ch, new MessageCreateBuilder().setEmbeds(BattleCards.drop(title, me))
                    .setAllowedMentions(List.of()).setFiles(FileUpload.fromData(keep, (fileName.isEmpty() ? "drop" : fileName) + "." + ext)).build());
            if (m == null) {
                hook.editOriginal("I couldn't post in #" + PREMIERES + " (the bot needs Send Messages and Attach Files there). "
                        + "Nothing was counted: try again later.").queue();
                game.db().update("DELETE FROM drops WHERE id = ?", dropId);
                return;
            }
            game.dropPosted(dropId, ch.getId(), m.getId());
            Game.DropReward r = game.dropRewards(me, dropId);
            hook.editOriginal(dropReply(m.getJumpUrl(), r, v, socialOk)).queue();
            log.info("Drop {} by {} posted", dropId, me);
        } catch (IOException e) {
            log.warn("Drop handling failed: {}", e.toString());
            hook.editOriginal("Something went wrong with that file. Please try again.").queue();
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // it was moved, or it's gone
            }
        }
    }

    static String dropReply(String link, Game.DropReward r, Judge.Verdict v, boolean socialOk) {
        StringBuilder sb = new StringBuilder("🎧 **Dropped!** " + link + "\n💰 **+" + r.points() + " Vibe Points**");
        if (r.weekBonus()) sb.append(" (including the **+").append(Game.DROP_WEEK_BONUS).append("** bonus for ")
                .append(Game.DROP_WEEK_DAYS).append(" drop days this week 🔥)");
        sb.append("\n📅 Drop days this week: **").append(Math.min(r.daysThisWeek(), Game.DROP_WEEK_DAYS)).append("/")
                .append(Game.DROP_WEEK_DAYS).append("**");
        sb.append("\n⭐ ").append(v.points() >= Game.FEATURED_MIN_JUDGE
                ? "You're in the running for **Featured Drop of the Day** (picked at random after midnight Eastern)."
                : "Featured Drop of the Day needs **" + Game.FEATURED_MIN_JUDGE + "/" + Judge.MAX + "** from the Judge. See the notes below to get there.");
        if (socialOk) sb.append("\n📱 You opted in: if this drop is featured, VibeCity may post it on its socials.");
        sb.append("\n\n**VibeCity Judge: ").append(v.points()).append("/").append(Judge.MAX).append("** (only you see this)\n")
                .append(String.join("\n", v.notes()));
        return sb.toString();
    }

    /** After midnight Eastern: picks yesterday's Featured Drop (once), pins it and announces it in #premieres. */
    void featureDrops() {
        String yesterday = Game.day(game.now().minus(Duration.ofDays(1)));
        var pick = game.pickFeatured(yesterday, new java.util.Random());
        if (pick.isEmpty()) return;
        var d = pick.get();
        TextChannel ch = jda.getTextChannelById(Db.str(d, "channel_id"));
        if (ch == null) return;
        try {
            ch.pinMessageById(Db.str(d, "message_id")).complete();
        } catch (RuntimeException e) {
            log.warn("Couldn't pin the Featured Drop ({}). Give the bot Pin Messages in #{}.", e.getMessage(), PREMIERES);
        }
        Role alerts = ch.getGuild().getRolesByName("Radio Alerts", true).stream().findFirst().orElse(null);
        String link = "https://discord.com/channels/" + ch.getGuild().getId() + "/" + ch.getId() + "/" + Db.str(d, "message_id");
        MessageCreateBuilder mb = new MessageCreateBuilder()
                .setContent(alerts == null ? null : "<@&" + alerts.getId() + ">")
                .setEmbeds(BattleCards.featuredDrop(Db.str(d, "title"), Db.str(d, "discord_id"), link))
                .setAllowedMentions(List.of());
        if (alerts != null) mb.mentionRoles(alerts.getId());
        send(ch, mb.build());
        dm(Db.str(d, "discord_id"), "⭐ **Your drop \"" + Cards.md(Db.str(d, "title")) + "\" is today's Featured Drop!** "
                + "It's pinned in #" + PREMIERES + ", in the Fan Spotlight for 24 hours, and you got **+" + Game.FEATURED_DROP_POINTS
                + " Vibe Points**. " + link);
        log.info("Featured Drop for {}: drop {}", yesterday, Db.num(d, "id"));
    }

    // ---------- Hit of the Day points ----------

    /**
     * +400 to every linked entrant of the latest finished Hit of the Day and +100 more to its winner, once each.
     * Reads {@code linkedEntrants} from the app's latest results (only accounts linked to Discord can get points).
     */
    void hitOfTheDayPoints() {
        Optional<JsonNode> results;
        try {
            results = api.latestResults();
        } catch (VibeCityApi.ApiException e) {
            return;   // the app is down: try again next hour
        }
        if (results.isEmpty()) return;
        String contestId = results.get().path("contestId").asText("");
        if (contestId.isEmpty()) return;
        for (JsonNode e : results.get().path("linkedEntrants")) {
            String id = e.path("discordId").asText("");
            if (id.isEmpty()) continue;
            int given = game.hitOfTheDay(id, contestId, e.path("place").asInt(0));
            if (given > 0) {
                dm(id, "🎤 **+" + given + " Vibe Points** for entering Hit of the Day"
                        + (given > Game.HIT_ENTRY_POINTS ? ", including **+" + Game.HIT_WIN_POINTS + "** for winning! 👑" : "!")
                        + " See where you stand: /vibecity → Leaderboard → 💰 Points."
                        + "\n📊 Your score card is ready in the VibeCity app: open the contest to see your scores.");
            }
        }
    }

    private void checkAndJoin(InteractionHook hook, Guild guild, TextChannel ch, String me, String name, String title,
                              String ext, net.dv8tion.jda.api.utils.AttachmentProxy proxy, String opponent) {
        game.player(me, name);
        if (Db.num(game.playerRow(me), "banned") > 0) {
            hook.editOriginal("🚫 You can't battle anymore: " + Game.STRIKES_TO_BAN + " songs of yours were found to be someone else's.").queue();
            return;
        }
        if (game.waitingFor(me).isPresent()) {
            hook.editOriginal("⏳ You're already waiting for an opponent. Open **/vibecity** → Battle to leave the queue first.").queue();
            return;
        }
        if (game.battlesLeft(me) <= 0) {
            hook.editOriginal("🥊 That's your " + Game.BATTLES_PER_DAY + " battles for today. More tomorrow, or grab an "
                    + "**Extra Battle** in the Vibe Shop (/vibecity → Shop).").queue();
            return;
        }
        hook.editOriginal("🎧 The VibeCity Judge is listening to **" + Cards.md(title) + "**…").queue();
        Path tmp;
        try {
            Files.createDirectories(songsDir);
            tmp = Files.createTempFile(songsDir, "upload-", "." + ext);
            try (InputStream in = proxy.download().get(90, TimeUnit.SECONDS)) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("Couldn't download a battle song: {}", e.toString());
            hook.editOriginal("I couldn't download that file. Please try again.").queue();
            return;
        }
        Path keep = null;
        try {
            Audio.Analysis a = audioOk ? audio.analyze(tmp) : new Audio.Analysis(null, null, null, null, null, Map.of(), new int[0]);
            String problem = rights.problem(title, a.tags());
            if (problem != null) {
                hook.editOriginal("🙅 This looks like someone else's song: " + problem + ".\nBattles are for your own music. "
                        + "If it really is yours, rename it (and clear the file's artist tags) and try again.").queue();
                return;
            }
            if (audioOk && a.duration() != null && a.duration() < 30) {
                hook.editOriginal("That's under 30 seconds. Battles need a real song (1:30 or more scores best).").queue();
                return;
            }
            var same = game.sameRecording(me, a.fingerprint());
            if (same.isPresent()) {
                hook.editOriginal(Db.num(same.get(), "voided") > 0
                        ? "🚫 This recording was removed from battles (it wasn't the uploader's own)."
                        : "🙅 This exact recording is already battling under another account. Only the artist can battle their song.").queue();
                return;
            }
            Judge.Verdict v = audioOk ? Judge.score(a) : new Judge.Verdict(0, List.of("The Judge is offline right now."));
            long songId = game.addSong(me, title, sha256(tmp), a.fingerprint(), a.duration(), v.points(),
                    String.join("\n", v.notes()), null);
            keep = songsDir.resolve(songId + "." + ext);
            Files.move(tmp, keep, StandardCopyOption.REPLACE_EXISTING);
            game.db().update("UPDATE songs SET file = ? WHERE id = ?", keep.toString(), songId);

            Game.Join j = game.join(guild.getId(), me, name, songId, opponent);
            String judge = "\n\n**VibeCity Judge: " + v.points() + "/" + Judge.MAX + "** (only you see this)\n" + String.join("\n", v.notes());
            switch (j.outcome()) {
                case MATCHED -> {
                    Message m = startBattle(guild, ch, j.battleId());
                    hook.editOriginal("🥊 **You're in Battle #" + j.battleId() + "!** Voting is open for 10 minutes: "
                            + (m == null ? "see " + ch.getAsMention() : m.getJumpUrl()) + judge).queue();
                }
                case QUEUED -> {
                    hook.editOriginal("⏳ **You're in the queue.** The next person to run /battle here takes you on, "
                            + "and I'll ping you in " + ch.getAsMention() + " when it starts. (Waits end after 24 hours and your battle is given back.)" + judge).queue();
                    send(ch, new MessageCreateBuilder().setContent("🥊 **" + Cards.md(name) + "** is looking for a battle with **"
                            + Cards.md(title) + "**. Run **/battle** to take them on!").setAllowedMentions(List.of()).build());
                }
                case CHALLENGE_SENT -> {
                    hook.editOriginal("📣 **Challenge sent!** When they run /battle (with or without naming you), it's on." + judge).queue();
                    send(ch, new MessageCreateBuilder().setContent("<@" + opponent + ">, **" + Cards.md(name) + "** challenged you to a battle with **"
                            + Cards.md(title) + "**! 🥊 Run **/battle** with your song to accept.")
                            .setAllowedMentions(List.of()).mentionUsers(opponent).build());
                }
                case ALREADY_WAITING -> hook.editOriginal("⏳ You're already waiting for an opponent.").queue();
                case NO_BATTLES_LEFT -> hook.editOriginal("🥊 No battles left today. Extra Battles are in the Vibe Shop.").queue();
                case BANNED -> hook.editOriginal("🚫 You can't battle anymore.").queue();
            }
            if (j.outcome() != Game.Joined.MATCHED && j.outcome() != Game.Joined.QUEUED && j.outcome() != Game.Joined.CHALLENGE_SENT) {
                Files.deleteIfExists(keep);
            }
        } catch (IOException e) {
            log.warn("Battle song handling failed: {}", e.toString());
            hook.editOriginal("Something went wrong with that file. Please try again.").queue();
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // temp file
            }
        }
    }

    /** Posts a just-matched battle in #battles, pinging both players, with both songs attached. */
    private Message startBattle(Guild guild, TextChannel ch, long battleId) {
        var b = game.battle(battleId).orElseThrow();
        BattleCards.Side a = side(b, "a"), bs = side(b, "b");
        Cards.Card card = BattleCards.live(battleId, a, bs, Instant.ofEpochMilli(Db.num(b, "ends_at")), 0);
        List<Path> files = new ArrayList<>();
        for (String s : List.of("a_song", "b_song")) {
            game.song(Db.num(b, s)).map(r -> Db.str(r, "file")).map(Path::of).filter(Files::isRegularFile).ifPresent(files::add);
        }
        String ping = "<@" + a.playerId() + "> 🆚 <@" + bs.playerId() + "> · your battle is live!";
        MessageCreateBuilder mb = new MessageCreateBuilder().setContent(ping).setEmbeds(card.embed())
                .setComponents(Poster.rows(card.buttons())).setAllowedMentions(List.of()).mentionUsers(a.playerId(), bs.playerId());
        long total = files.stream().mapToLong(Battles::size).sum();
        Message m;
        if (files.size() == 2 && total <= guild.getMaxFileSize()) {
            m = send(ch, mb.setFiles(uploads(files, a, bs)).build());
            if (m == null) m = send(ch, mb.setFiles(List.of()).build());
        } else {
            m = send(ch, mb.build());
            for (int i = 0; i < files.size(); i++) {
                Path f = files.get(i);
                BattleCards.Side s = i == 0 ? a : bs;
                if (size(f) <= guild.getMaxFileSize()) {
                    send(ch, new MessageCreateBuilder().setContent((i == 0 ? "🅰️ " : "🅱️ ") + "**" + Cards.md(s.songTitle()) + "**")
                            .setAllowedMentions(List.of()).setFiles(FileUpload.fromData(f, fileName(i, s, f))).build());
                }
            }
        }
        if (m != null) game.posted(battleId, ch.getId(), m.getId());
        shownVotes.put(battleId, 0L);
        log.info("Battle #{} started in {}", battleId, guild.getName());
        return m;
    }

    private static List<FileUpload> uploads(List<Path> files, BattleCards.Side a, BattleCards.Side b) {
        List<FileUpload> out = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) out.add(FileUpload.fromData(files.get(i), fileName(i, i == 0 ? a : b, files.get(i))));
        return out;
    }

    static String fileName(int i, BattleCards.Side s, Path f) {
        String safe = s.songTitle().replaceAll("[^A-Za-z0-9 _-]", "").strip();
        if (safe.isEmpty()) safe = "song";
        return (i == 0 ? "A - " : "B - ") + BattleCards.trim(safe, 60) + "." + ext(f.getFileName().toString());
    }

    private BattleCards.Side side(Map<String, Object> b, String p) {
        String player = Db.str(b, p + "_player");
        var row = game.playerRow(player);
        String season = Db.str(b, "season");
        String shown = Game.decorated(row, season);
        String title = game.song(Db.num(b, p + "_song")).map(s -> Db.str(s, "title")).orElse("?");
        return new BattleCards.Side(player, shown, title);
    }

    // ---------- votes ----------

    public void vote(ButtonInteractionEvent event, long battleId, String side) {
        Member m = event.getMember();
        if (m == null) return;
        Game.Vote v = game.vote(battleId, m.getId(), displayName(m, event.getUser().getEffectiveName()), side);
        String msg = switch (v.outcome()) {
            case OK -> "🗳️ Vote in for " + ("A".equals(side) ? "🅰️" : "🅱️") + "! Results when the bell rings."
                    + (v.questPoints() > 0 ? "\n🎯 Quest done: **+" + v.questPoints() + " Vibe Points**" : "");
            case ALREADY -> "You already voted " + ("A".equals(v.side()) ? "🅰️" : "🅱️") + " in this battle. Votes are final.";
            case CLOSED -> "⏰ Voting for this battle is closed.";
            case OWN_BATTLE -> "You can't vote in your own battle. 😄 Share it so others do!";
        };
        event.reply(msg).setEphemeral(true).queue();
    }

    // ---------- the bell ----------

    void ringBells() {
        for (var b : game.due()) {
            long id = Db.num(b, "id");
            var result = game.finish(id);
            if (result.isEmpty()) continue;
            Guild guild = jda.getGuildById(Db.str(b, "guild_id"));
            BattleCards.Side a = side(b, "a"), bs = side(b, "b");
            Game.Result r = result.get();
            TextChannel ch = guild == null || Db.str(b, "channel_id") == null ? null : guild.getTextChannelById(Db.str(b, "channel_id"));
            if (ch != null) {
                Cards.Card card = BattleCards.finished(id, a, bs, r);
                editQuietly(ch, Db.str(b, "message_id"), card.embed(), List.of());
                String line = "DRAW".equals(r.winner())
                        ? "🔔 Battle #" + id + ": <@" + a.playerId() + "> and <@" + bs.playerId() + "> draw, **" + r.aScore() + "–" + r.bScore() + "**! 🤝"
                        : "🔔 Battle #" + id + ": **" + Cards.md(("A".equals(r.winner()) ? a : bs).songTitle()) + "** wins **"
                                + Math.max(r.aScore(), r.bScore()) + "–" + Math.min(r.aScore(), r.bScore()) + "**! <@" + a.playerId()
                                + "> <@" + bs.playerId() + ">";
                MessageCreateBuilder mb = new MessageCreateBuilder().setContent(line).setAllowedMentions(List.of())
                        .mentionUsers(a.playerId(), bs.playerId());
                Message sent = send(ch, mb.build());
                if (sent == null) log.warn("Couldn't post the result of battle #{}", id);
            }
            shownVotes.remove(id);
            if (guild != null) {
                tier(guild, a.playerId(), Db.str(b, "season"));
                tier(guild, bs.playerId(), Db.str(b, "season"));
                board(guild);
            }
            log.info("Battle #{} ended: {} {}-{}", id, r.winner(), r.aScore(), r.bScore());
        }
    }

    /** Live cards show how many votes are in (not who leads); edited when the count changes. */
    void refreshLiveCards() {
        for (var b : game.live(null)) {
            long id = Db.num(b, "id");
            long votes = Db.num(b, "a_votes") + Db.num(b, "b_votes");
            if (Long.valueOf(votes).equals(shownVotes.get(id))) continue;
            Guild guild = jda.getGuildById(Db.str(b, "guild_id"));
            TextChannel ch = guild == null || Db.str(b, "channel_id") == null ? null : guild.getTextChannelById(Db.str(b, "channel_id"));
            if (ch == null) continue;
            Cards.Card card = BattleCards.live(id, side(b, "a"), side(b, "b"), Instant.ofEpochMilli(Db.num(b, "ends_at")), votes);
            editQuietly(ch, Db.str(b, "message_id"), card.embed(), Poster.rows(card.buttons()));
            shownVotes.put(id, votes);
        }
    }

    // ---------- the ladder board ----------

    void refreshBoards() {
        for (Guild g : jda.getGuilds()) {
            if (ServerSetup.text(g, LADDER) != null) board(g);
        }
    }

    /** Edits the pinned ladder board in #battle-ladder (posts and pins a new one if it's gone). */
    void board(Guild guild) {
        TextChannel ch = ServerSetup.text(guild, LADDER);
        if (ch == null) return;
        String season = Game.season(game.now());
        MessageEmbed embed = BattleCards.board(season, game.ladder(season, 0, 10), game.ladderSize(season), game.spotlights(), game.now());
        var known = game.post(guild.getId(), "ladder");
        if (known.isPresent() && ch.getId().equals(known.get()[0])) {
            try {
                ch.editMessageEmbedsById(known.get()[1], embed).complete();
                return;
            } catch (ErrorResponseException e) {
                log.info("The ladder board in {} is gone; posting a new one", guild.getName());
            }
        }
        Message m = send(ch, new MessageCreateBuilder().setEmbeds(embed).build());
        if (m == null) return;
        try {
            m.pin().complete();
        } catch (ErrorResponseException e) {
            log.warn("Couldn't pin the ladder board ({})", e.getMeaning());
        }
        game.post(guild.getId(), "ladder", ch.getId(), m.getId());
    }

    // ---------- tier roles ----------

    void tier(Guild guild, String player, String season) {
        var rec = game.record(season, player).orElse(null);
        if (rec == null) return;
        long battles = Db.num(rec, "wins") + Db.num(rec, "losses") + Db.num(rec, "draws");
        String want = null;
        if (battles >= TIER_MIN_BATTLES) {
            for (Tier t : TIERS) if (Db.num(rec, "rating") >= t.min()) { want = t.role(); break; }
        }
        for (Tier t : TIERS) {
            boolean has = game.rolesOf(guild.getId(), player).stream().anyMatch(r -> t.role().equals(Db.str(r, "role_name")));
            if (t.role().equals(want) && !has) {
                if (giveRole(guild, t.role(), t.color(), player)) game.gaveRole(guild.getId(), t.role(), player, null);
            } else if (!t.role().equals(want) && has) {
                takeRole(guild, t.role(), player);
                game.tookRole(guild.getId(), t.role(), player);
            }
        }
    }

    /** Gives a role, creating it if the server doesn't have it. False if Discord refused. */
    boolean giveRole(Guild guild, String name, int color, String member) {
        try {
            Role role = guild.getRolesByName(name, true).stream().findFirst().orElse(null);
            if (role == null) role = guild.createRole().setName(name).setColor(color).setPermissions(0L).complete();
            guild.addRoleToMember(UserSnowflake.fromId(member), role).complete();
            return true;
        } catch (RuntimeException e) {
            log.warn("Couldn't give {} the {} role in {} ({}). The bot's role must be above it, with Manage Roles.",
                    member, name, guild.getName(), e.getMessage());
            return false;
        }
    }

    void takeRole(Guild guild, String name, String member) {
        Role role = guild.getRolesByName(name, true).stream().findFirst().orElse(null);
        if (role == null) return;
        try {
            guild.removeRoleFromMember(UserSnowflake.fromId(member), role).complete();
        } catch (RuntimeException e) {
            log.debug("Couldn't take {} from {}: {}", name, member, e.getMessage());
        }
    }

    // ---------- /battle-void ----------

    public void voidCommand(SlashCommandInteractionEvent event) {
        if (!isMod(event.getMember())) {
            event.reply("Only mods can void a battle.").setEphemeral(true).queue();
            return;
        }
        long battleId = event.getOption("battle").getAsLong();
        String sideOpt = event.getOption("side").getAsString().toUpperCase(Locale.ROOT);
        var songId = game.songOf(battleId, sideOpt);
        if (songId.isEmpty()) {
            event.reply("There's no battle #" + battleId + " with a song on side " + sideOpt + ".").setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue();
        InteractionHook hook = event.getHook();
        submit(() -> {
            List<Map<String, Object>> affected = game.db().query(
                    "SELECT * FROM battles WHERE (a_song = ? OR b_song = ?) AND status IN ('DONE', 'LIVE')", songId.get(), songId.get());
            var v = game.voidSong(songId.get());
            if (v.isEmpty()) {
                hook.editOriginal("That song was already voided.").queue();
                return;
            }
            for (var b : affected) {
                Guild g = jda.getGuildById(Db.str(b, "guild_id"));
                TextChannel ch = g == null || Db.str(b, "channel_id") == null ? null : g.getTextChannelById(Db.str(b, "channel_id"));
                if (ch != null) editQuietly(ch, Db.str(b, "message_id"), BattleCards.voided(Db.num(b, "id")).embed(), List.of());
                shownVotes.remove(Db.num(b, "id"));
            }
            refreshBoards();
            Game.Voided r = v.get();
            log.info("Song {} voided by {}: {} battle(s), owner strikes {}", songId.get(), event.getUser().getId(), r.battles(), r.strikes());
            hook.editOriginal("🚫 Voided **" + Cards.md(r.title()) + "** by <@" + r.owner() + ">: " + r.battles()
                    + " battle(s) undone on the ladder. Strike " + r.strikes() + " of " + Game.STRIKES_TO_BAN
                    + (r.banned() ? ". **They can't battle anymore.**" : ".") + " The recording can't be entered again under any account.").queue();
        });
    }

    /**
     * Test mode only ({@code /battle-test-season}): ends this month's season now, so the #mod-review card, the
     * champion's news and DM and the Premium prize can be tried without waiting for the 1st. Needs 1 battle, not 5.
     */
    public void testEndSeason(SlashCommandInteractionEvent event) {
        if (!config.testMode() || !isMod(event.getMember())) {
            event.reply("This only works in the bot's test mode.").setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue();
        InteractionHook hook = event.getHook();
        submit(() -> {
            String season = Game.season(game.now());
            if (game.seasonRow(season).isPresent()) {
                hook.editOriginal("This test season was already ended. Delete bot-test.db and restart the bot to start over.").queue();
                return;
            }
            review(season);
            String status = game.seasonRow(season).map(r -> Db.str(r, "status")).orElse("?");
            hook.editOriginal("NO_WINNER".equals(status) ? "Ended: nobody has battled yet, so there's no champion."
                    : "Ended. The #1 is waiting in #" + MOD_REVIEW + " on the home server: press Approve or Stolen there.").queue();
        });
    }

    static boolean isMod(Member m) {
        if (m == null) return false;
        if (m.hasPermission(Permission.ADMINISTRATOR) || m.hasPermission(Permission.MANAGE_SERVER)) return true;
        return m.getRoles().stream().anyMatch(r -> r.getName().equalsIgnoreCase("Admin") || r.getName().equalsIgnoreCase("Mod"));
    }

    // ---------- hourly: queue, seasons, prizes, roles, files ----------

    void hourly() {
        for (var b : game.expireQueue()) {
            dm(Db.str(b, "a_player"), "⏳ Nobody took your battle in 24 hours, so it ended and your battle was given back. Run /battle again any time!");
        }
        seasons();
        for (var s : game.seasonsWaitingForPrize()) deliverPrize(Db.str(s, "season"), Db.str(s, "candidate"), false);
        expireColors();
        hitOfTheDayRoles();
        hitOfTheDayPoints();
        featureDrops();
        cleanFiles();
    }

    /** Closes last month's season: its #1 goes to #mod-review (once). Tier roles start over. */
    void seasons() {
        String prev = Game.previousSeason(Game.season(game.now()));
        var row = game.seasonRow(prev);
        if (row.isEmpty()) {
            if (game.ladderSize(prev) == 0) {
                game.seasonStatus(prev, "NO_WINNER", null, null);
                return;
            }
            resetTiers();
            review(prev);
        } else if ("REVIEW".equals(Db.str(row.get(), "status")) && Db.str(row.get(), "review_message_id") == null) {
            review(prev);   // #mod-review didn't exist last time
        }
    }

    private void resetTiers() {
        for (Guild g : jda.getGuilds()) {
            for (Tier t : TIERS) {
                for (var r : game.givenRoles(g.getId(), t.role())) {
                    takeRole(g, t.role(), Db.str(r, "discord_id"));
                    game.tookRole(g.getId(), t.role(), Db.str(r, "discord_id"));
                }
            }
        }
    }

    /** Posts the season's next candidate in #mod-review on the home server, or ends it with no winner. */
    void review(String season) {
        var cand = game.nextCandidate(season, config.testMode() ? 1 : Game.MIN_BATTLES_FOR_CHAMPION);
        if (cand.isEmpty()) {
            game.seasonStatus(season, "NO_WINNER", null, null);
            log.info("Season {} ended with no eligible champion", season);
            return;
        }
        String id = cand.get();
        Guild home = jda.getGuildById(config.guildId());
        TextChannel ch = home == null ? null : ServerSetup.text(home, MOD_REVIEW);
        if (ch == null) {
            game.seasonStatus(season, "REVIEW", id, null);
            log.warn("Season {} champion is waiting for review, but the home server has no #{}. Run /setup-server.", season, MOD_REVIEW);
            return;
        }
        var songs = game.seasonSongs(season, id);
        Cards.Card card = BattleCards.review(season, id, Db.str(game.playerRow(id), "name"), game.record(season, id).orElseThrow(), songs);
        MessageCreateBuilder mb = new MessageCreateBuilder().setEmbeds(card.embed()).setComponents(Poster.rows(card.buttons()))
                .setAllowedMentions(List.of());
        List<FileUpload> files = new ArrayList<>();
        long total = 0;
        for (var s : songs) {
            Path f = Db.str(s, "file") == null ? null : Path.of(Db.str(s, "file"));
            if (f == null || !Files.isRegularFile(f) || files.size() >= 3) continue;
            if (total + size(f) > home.getMaxFileSize()) continue;
            total += size(f);
            files.add(FileUpload.fromData(f, Db.num(s, "id") + " - " + Db.str(s, "title").replaceAll("[^A-Za-z0-9 _-]", "") + "." + ext(f.toString())));
        }
        Message m = send(ch, mb.setFiles(files).build());
        if (m == null) m = send(ch, mb.setFiles(List.of()).build());
        game.seasonStatus(season, "REVIEW", id, m == null ? null : m.getId());
        log.info("Season {} champion {} sent to #{}", season, id, MOD_REVIEW);
    }

    /** Approve / Stolen in #mod-review. */
    public void reviewButton(ButtonInteractionEvent event, String season, String decision, String candidate) {
        if (!isMod(event.getMember())) {
            event.reply("Only mods can decide this.").setEphemeral(true).queue();
            return;
        }
        var row = game.seasonRow(season).orElse(null);
        if (row == null || !"REVIEW".equals(Db.str(row, "status")) || !candidate.equals(Db.str(row, "candidate"))) {
            event.reply("This review was already decided.").setEphemeral(true).queue();
            return;
        }
        String by = event.getUser().getId();
        event.editComponents(List.of()).queue();
        submit(() -> {
            if ("ok".equals(decision)) {
                game.seasonStatus(season, "APPROVED", candidate, Db.str(row, "review_message_id"));
                event.getHook().sendMessage("✅ Approved by <@" + by + ">. The prize is on its way.").setAllowedMentions(List.of()).queue();
                announceChampion(season, candidate);
                deliverPrize(season, candidate, true);
            } else {
                int voided = 0;
                for (var s : game.seasonSongs(season, candidate)) if (game.voidSong(Db.num(s, "id")).isPresent()) voided++;
                game.passOver(season, candidate);
                game.seasonStatus(season, "REVIEW", null, null);
                event.getHook().sendMessage("🚫 Marked stolen by <@" + by + ">: " + voided + " song(s) voided. Reviewing the next player.")
                        .setAllowedMentions(List.of()).queue();
                review(season);
            }
        });
    }

    private void announceChampion(String season, String champion) {
        String name = Db.str(game.playerRow(champion), "name");
        for (Guild g : jda.getGuilds()) {
            TextChannel ch = ServerSetup.text(g, LADDER);
            if (ch != null) send(ch, new MessageCreateBuilder().setEmbeds(BattleCards.championNews(season, champion, name))
                    .setAllowedMentions(List.of()).mentionUsers(champion).build());
            for (var r : game.givenRoles(g.getId(), CHAMPION_ROLE)) {
                takeRole(g, CHAMPION_ROLE, Db.str(r, "discord_id"));
                game.tookRole(g.getId(), CHAMPION_ROLE, Db.str(r, "discord_id"));
            }
            try {
                g.retrieveMemberById(champion).complete();
                if (giveRole(g, CHAMPION_ROLE, 0xFFC940, champion)) game.gaveRole(g.getId(), CHAMPION_ROLE, champion, null);
            } catch (RuntimeException notHere) {
                // not in this server
            }
        }
    }

    /**
     * Sends the month of Premium to the champion's VibeCity account. Not linked yet: they get a DM explaining
     * Premium and how to link, and it's tried again every hour until it lands (then another DM).
     */
    void deliverPrize(String season, String champion, boolean first) {
        VibeCityApi.Reward r;
        try {
            r = api.reward((config.testMode() ? "test-" : "") + "battle-season-" + season, champion, "PREMIUM_MONTH", 1,
                    "Discord battle champion, " + Game.seasonName(season));
        } catch (VibeCityApi.ApiException e) {
            log.warn("Couldn't deliver the {} champion's prize yet: {}", season, e.getMessage());
            if (first) championDm(season, champion, false);
            return;
        }
        if (r == VibeCityApi.Reward.NOT_LINKED) {
            if (first) championDm(season, champion, false);
            return;
        }
        game.seasonStatus(season, "PAID", champion, game.seasonRow(season).map(x -> Db.str(x, "review_message_id")).orElse(null));
        championDm(season, champion, true);
        log.info("Season {} prize delivered to {}", season, champion);
    }

    private void championDm(String season, String champion, boolean delivered) {
        List<String> perks = new ArrayList<>();
        int tickets = 5;
        try {
            Optional<JsonNode> p = api.premiumPerks();
            if (p.isPresent()) {
                p.get().path("perks").forEach(x -> perks.add(x.asText()));
                tickets = p.get().path("monthlyTickets").asInt(5);
            }
        } catch (VibeCityApi.ApiException e) {
            log.debug("No perks list: {}", e.getMessage());
        }
        MessageEmbed e = BattleCards.championDm(season, perks, tickets, delivered, config.publicUrl());
        jda.retrieveUserById(champion).flatMap(u -> u.openPrivateChannel()).flatMap(c -> c.sendMessageEmbeds(e)).queue(null,
                err -> log.info("Couldn't DM the champion {} (DMs closed?)", champion));
    }

    // ---------- name colors and Hit of the Day roles ----------

    public static final Map<String, Integer> COLORS = new java.util.LinkedHashMap<>();
    static {
        COLORS.put("Pink", 0xFF4FA3);
        COLORS.put("Cyan", 0x22D3EE);
        COLORS.put("Gold", 0xFFC940);
        COLORS.put("Purple", 0x8B5CF6);
        COLORS.put("Green", 0x3DDC70);
        COLORS.put("Orange", 0xFF8A3D);
        COLORS.put("Red", 0xFF4D5E);
    }

    /** "🎨 Pink" etc.: created on demand, placed just under the bot's role so the color shows over other roles. */
    public boolean giveColor(Guild guild, String member, String color) {
        String name = "🎨 " + color;
        for (String c : COLORS.keySet()) {
            if (!c.equals(color)) {
                takeRole(guild, "🎨 " + c, member);
                game.tookRole(guild.getId(), "🎨 " + c, member);
            }
        }
        try {
            Role role = guild.getRolesByName(name, true).stream().findFirst().orElse(null);
            if (role == null) {
                role = guild.createRole().setName(name).setColor(COLORS.get(color)).setPermissions(0L).complete();
                Role top = guild.getSelfMember().getRoles().stream().findFirst().orElse(null);
                if (top != null) {
                    try {
                        guild.modifyRolePositions().selectPosition(role).moveTo(Math.max(1, top.getPosition() - 1)).complete();
                    } catch (RuntimeException e) {
                        log.info("Couldn't move the {} role up: {}", name, e.getMessage());
                    }
                }
            }
            guild.addRoleToMember(UserSnowflake.fromId(member), role).complete();
            game.gaveRole(guild.getId(), name, member, game.now().plus(Game.NAME_COLOR_TIME));
            return true;
        } catch (RuntimeException e) {
            log.warn("Couldn't give a name color in {}: {}", guild.getName(), e.getMessage());
            return false;
        }
    }

    private void expireColors() {
        for (var r : game.expiredRoles()) {
            Guild g = jda.getGuildById(Db.str(r, "guild_id"));
            if (g != null) takeRole(g, Db.str(r, "role_name"), Db.str(r, "discord_id"));
            game.tookRole(Db.str(r, "guild_id"), Db.str(r, "role_name"), Db.str(r, "discord_id"));
        }
    }

    /** "Hit of the Day Champion" and the 7/30-day entry streak roles, for linked accounts, from the app. */
    void hitOfTheDayRoles() {
        JsonNode roles;
        try {
            roles = api.hitOfTheDayRoles().orElse(null);
        } catch (VibeCityApi.ApiException e) {
            return;
        }
        if (roles == null) return;
        Map<String, List<String>> want = new HashMap<>();
        String champ = Cards.text(roles, "championDiscordId");
        want.put("Hit of the Day Champion", champ.isEmpty() ? List.of() : List.of(champ));
        List<String> seven = new ArrayList<>(), thirty = new ArrayList<>();
        for (JsonNode s : roles.path("streaks")) {
            int days = s.path("days").asInt();
            if (days >= 30) thirty.add(s.path("discordId").asText());
            else if (days >= 7) seven.add(s.path("discordId").asText());
        }
        want.put("30-Day Entrant", thirty);
        want.put("7-Day Entrant", seven);
        for (Guild g : jda.getGuilds()) {
            for (var e : want.entrySet()) syncRole(g, e.getKey(), e.getValue());
        }
    }

    private void syncRole(Guild g, String role, List<String> members) {
        if (g.getRolesByName(role, true).isEmpty()) return;   // /setup-server makes these
        for (var r : game.givenRoles(g.getId(), role)) {
            String id = Db.str(r, "discord_id");
            if (!members.contains(id)) {
                takeRole(g, role, id);
                game.tookRole(g.getId(), role, id);
            }
        }
        for (String id : members) {
            boolean had = game.givenRoles(g.getId(), role).stream().anyMatch(r -> id.equals(Db.str(r, "discord_id")));
            if (had) continue;
            try {
                g.retrieveMemberById(id).complete();
            } catch (RuntimeException notHere) {
                continue;
            }
            if (giveRole(g, role, 0, id)) game.gaveRole(g.getId(), role, id, null);
        }
    }

    private void cleanFiles() {
        long cutoff = game.now().minus(KEEP_FILES).toEpochMilli();
        for (var s : game.db().query("SELECT id, file FROM songs WHERE file IS NOT NULL AND created_at < ?", cutoff)) {
            try {
                Files.deleteIfExists(Path.of(Db.str(s, "file")));
            } catch (IOException ignored) {
                // try again next hour
            }
            game.db().update("UPDATE songs SET file = NULL WHERE id = ?", Db.num(s, "id"));
        }
    }

    // ---------- helpers ----------

    static String displayName(Member m, String fallback) {
        return m != null ? m.getEffectiveName() : fallback;
    }

    static String ext(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static long size(Path f) {
        try {
            return Files.size(f);
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    static String sha256(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return java.util.HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Message send(TextChannel ch, net.dv8tion.jda.api.utils.messages.MessageCreateData data) {
        try {
            return ch.sendMessage(data).complete();
        } catch (RuntimeException e) {
            log.warn("Couldn't post in #{}: {}", ch.getName(), e.getMessage());
            return null;
        }
    }

    private static void editQuietly(TextChannel ch, String messageId, MessageEmbed embed, List<ActionRow> rows) {
        if (messageId == null) return;
        try {
            ch.editMessageById(messageId, new MessageEditBuilder().setEmbeds(embed).setComponents(rows).build()).complete();
        } catch (RuntimeException e) {
            log.debug("Couldn't edit {}: {}", messageId, e.getMessage());
        }
    }

    private void dm(String userId, String text) {
        jda.retrieveUserById(userId).flatMap(u -> u.openPrivateChannel()).flatMap(c -> c.sendMessage(text)).queue(null, err -> { });
    }

    interface Job { void run() throws Exception; }

    private static void safely(String name, Job job) {
        try {
            job.run();
        } catch (Exception e) {
            log.error("Battles {} failed: {}", name, e.toString(), e);
        }
    }

}
