package app.vibecity.bot;

import java.nio.file.Path;
import java.time.Clock;
import java.util.EnumSet;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;

/**
 * Starts the VibeCity Discord bot: reads the settings, logs in to Discord with no privileged intents (no message
 * content, no member list), opens its own small database for battles and points, registers the slash commands for
 * every server it's in, and starts the scheduled posts and battle jobs.
 */
public final class Main {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Main.class);

    private Main() {}

    public static void main(String[] args) throws Exception {
        Config config = Config.load(Path.of(".env"), System.getenv());
        log.info("Starting with {}", config);
        BotState state = BotState.load(config.stateFile());
        VibeCityApi api = new VibeCityApi(config.apiUrl(), config.apiSecret());
        Clock clock = Clock.systemUTC();
        Db db = Db.file(config.dbFile().toString());
        Game game = new Game(db, clock);

        // light: no member cache, nothing privileged. Guilds, channels and roles still come with the connection.
        JDA jda = JDABuilder.createLight(config.token(), EnumSet.noneOf(GatewayIntent.class))
                .setMemberCachePolicy(MemberCachePolicy.NONE)
                .disableCache(EnumSet.allOf(CacheFlag.class))
                .build();
        Scheduler scheduler = new Scheduler(jda, config.guildId(), api, state, clock);
        ServerSetup setup = new ServerSetup(state, Path.of("content"));
        Battles battles = new Battles(jda, game, new Audio(config.ffmpeg(), config.ffprobe()),
                Rights.load(Path.of("content", "blocked-artists.txt")), api, config);
        Hub hub = new Hub(game, battles, api, config);
        jda.addEventListener(new Commands(api, config, setup, scheduler, clock, battles, hub));
        jda.awaitReady();

        // one set of commands for every server (battles work anywhere); the home server's own copies are cleared
        // so nothing shows twice there
        jda.updateCommands().addCommands(Commands.definitions(config.testMode())).queue(
                ok -> log.info("Slash commands registered for all servers ({})", ok.size()),
                err -> log.error("Couldn't register slash commands: {}", err.getMessage()));
        Guild guild = jda.getGuildById(config.guildId());
        if (guild == null) {
            log.error("The bot isn't in server {}. Invite it with the link in the README, then restart.", config.guildId());
        } else {
            guild.updateCommands().queue(null, err -> log.warn("Couldn't clear old server commands: {}", err.getMessage()));
        }
        if (config.contestPosts()) scheduler.start();
        else log.info("Hit of the Day posts are off (CONTEST_POSTS=false)");
        if (config.testMode()) log.warn("BATTLE TEST MODE: test database, relaxed vote checks, /battle-test-season. Never use this live.");
        battles.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            battles.stop();
            scheduler.stop();
            jda.shutdown();
            db.close();
        }, "shutdown"));
        log.info("VibeCity bot is running in {} server(s)", jda.getGuilds().size());
    }
}
