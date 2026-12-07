package app.vibecity.bot;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;

/**
 * Slash commands and buttons (no message reading at all):
 * <ul>
 *   <li>{@code /tonight}: prize, entrants and time left, with an Enter button (only you see it).</li>
 *   <li>{@code /mysong}: your entry and last result, or how to connect your VibeCity account (only you see it).</li>
 *   <li>{@code /link}: the Connect Discord page in the app (only you see it).</li>
 *   <li>{@code /setup-server} (administrators): creates the missing channels, roles and posts.</li>
 *   <li>Role picker buttons ({@code role:<id>}): add or remove that role.</li>
 *   <li>{@code /battle}, {@code /battle-void} (mods), {@code /vibecity} (the hub) and {@code /daily}: see {@link Battles} and {@link Hub}.</li>
 * </ul>
 * Anything that calls the app or Discord's API is done on the jobs thread after acknowledging the interaction.
 */
public class Commands extends ListenerAdapter {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Commands.class);

    private final VibeCityApi api;
    private final Config config;
    private final ServerSetup setup;
    private final Scheduler scheduler;
    private final Clock clock;
    private final Battles battles;
    private final Hub hub;

    public Commands(VibeCityApi api, Config config, ServerSetup setup, Scheduler scheduler, Clock clock, Battles battles, Hub hub) {
        this.battles = battles;
        this.hub = hub;
        this.api = api;
        this.config = config;
        this.setup = setup;
        this.scheduler = scheduler;
        this.clock = clock;
    }

    /** The commands, registered for every server the bot is in. */
    public static List<CommandData> definitions(boolean testMode) {
        List<CommandData> all = new java.util.ArrayList<>(definitions());
        if (testMode) {
            all.add(net.dv8tion.jda.api.interactions.commands.build.Commands.slash("battle-test-season", "TEST MODE: end this month's battle season now")
                    .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MANAGE_SERVER)).setGuildOnly(true));
        }
        return all;
    }

    public static List<CommandData> definitions() {
        return List.of(
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("vibecity", "Leaderboard, battles, tune in, quests and the Vibe Shop"),
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("daily", "Daily check-in: Vibe Points and your streak"),
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("battle", "Put your song in a head-to-head battle")
                        .addOption(OptionType.ATTACHMENT, "song", "Your song (MP3, WAV, M4A, OGG or FLAC)", true)
                        .addOption(OptionType.STRING, "title", "The song's title", true)
                        .addOption(OptionType.BOOLEAN, "i_own_this", "True if you made this song or own its rights", true)
                        .addOption(OptionType.USER, "opponent", "Challenge someone (leave empty to take the next opponent)", false)
                        .setGuildOnly(true),
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("drop", "Share one of your songs in #premieres (one a day, +" + Game.DROP_POINTS + " Vibe Points)")
                        .addOption(OptionType.ATTACHMENT, "song", "Your song (MP3, WAV, M4A, OGG or FLAC)", true)
                        .addOption(OptionType.STRING, "title", "The song's title", true)
                        .addOption(OptionType.BOOLEAN, "i_own_this", "True if you made this song or own its rights", true)
                        .addOption(OptionType.BOOLEAN, "share_on_socials", "True to let VibeCity post it on its socials if it's featured", false)
                        .setGuildOnly(true),
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("battle-void", "Mods: void a song that isn't the uploader's own")
                        .addOption(OptionType.INTEGER, "battle", "The battle number (shown on the card)", true)
                        .addOptions(new net.dv8tion.jda.api.interactions.commands.build.OptionData(OptionType.STRING, "side", "Which song", true)
                                .addChoice("A", "A").addChoice("B", "B"))
                        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MANAGE_SERVER))
                        .setGuildOnly(true),
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("tonight", "Tonight's Hit of the Day: prize, entrants, time left"),
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("mysong", "Your contest entry and last result"),
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("link", "Connect your VibeCity account to Discord"),
                net.dv8tion.jda.api.interactions.commands.build.Commands.slash("setup-server", "Create the VibeCity channels, roles and posts that are missing")
                        .addOption(OptionType.BOOLEAN, "refresh_text", "Also update #welcome and #rules from the bot's content files", false)
                        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.ADMINISTRATOR))
                        .setGuildOnly(true));
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case "tonight" -> {
                event.deferReply(true).queue();
                InteractionHook hook = event.getHook();
                scheduler.submit(() -> reply(hook, () -> Cards.tonight(api.tonight(), clock.instant())));
            }
            case "mysong" -> {
                event.deferReply(true).queue();
                InteractionHook hook = event.getHook();
                String discordId = event.getUser().getId();
                scheduler.submit(() -> reply(hook, () -> {
                    Optional<JsonNode> s = api.userByDiscord(discordId);
                    return s.isPresent() ? Cards.mySong(s.get()) : Cards.notLinked(config.publicUrl());
                }));
            }
            case "link" -> {
                Cards.Card c = Cards.link(config.publicUrl());
                event.reply(Poster.create(c, true)).setEphemeral(true).queue(null,
                        e -> log.warn("/link reply failed: {}", e.getMessage()));
            }
            case "setup-server" -> {
                Member m = event.getMember();
                Guild guild = event.getGuild();
                if (guild == null || m == null || !m.hasPermission(Permission.ADMINISTRATOR)) {
                    event.reply("Only server administrators can run /setup-server.").setEphemeral(true).queue();
                    return;
                }
                boolean refresh = Optional.ofNullable(event.getOption("refresh_text")).map(o -> o.getAsBoolean()).orElse(false);
                event.deferReply(true).queue();
                InteractionHook hook = event.getHook();
                scheduler.submit(() -> {
                    try {
                        List<String> created = setup.run(guild, refresh);
                        log.info("/setup-server done: {} change(s)", created.size());
                        hook.editOriginal(created.isEmpty() ? "✅ Everything is already set up. Nothing was missing."
                                : "✅ Created:\n• " + String.join("\n• ", created)).queue();
                    } catch (RuntimeException e) {
                        log.error("/setup-server failed: {}", e.toString());
                        hook.editOriginal("⚠️ Setup stopped: " + e.getMessage()
                                + "\nCheck the bot has Manage Channels and Manage Roles, then run it again (it only creates what's missing).").queue();
                    }
                });
            }
            case "vibecity" -> hub.open(event);
            case "daily" -> hub.daily(event);
            case "battle" -> battles.battle(event);
            case "drop" -> battles.drop(event);
            case "battle-void" -> battles.voidCommand(event);
            case "battle-test-season" -> battles.testEndSeason(event);
            default -> { }
        }
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        try {
            if (id.startsWith("vote:")) {
                String[] p = id.split(":");
                battles.vote(event, Long.parseLong(p[1]), p[2]);
                return;
            }
            if (id.startsWith("review:")) {
                String[] p = id.split(":");
                battles.reviewButton(event, p[1], p[2], p[3]);
                return;
            }
            if (id.startsWith("hub:") || id.startsWith("shop:")) {
                hub.button(event);
                return;
            }
        } catch (RuntimeException e) {
            log.error("Button {} failed: {}", id, e.toString(), e);
            if (!event.isAcknowledged()) event.reply("Something went wrong. Please try again.").setEphemeral(true).queue();
            return;
        }
        if (!id.startsWith("role:")) return;
        Guild guild = event.getGuild();
        Member member = event.getMember();
        Role role = guild == null ? null : guild.getRoleById(id.substring(5));
        if (role == null || member == null || !selfAssignable(role)) {
            event.reply("That role isn't available anymore.").setEphemeral(true).queue();
            return;
        }
        boolean has = member.getRoles().contains(role);
        (has ? guild.removeRoleFromMember(member, role) : guild.addRoleToMember(member, role)).queue(
                ok -> event.reply(has ? "Removed **" + role.getName() + "**." : "Added **" + role.getName() + "**.").setEphemeral(true).queue(),
                err -> event.reply("I couldn't change that role. An admin needs to move the bot's role above it.").setEphemeral(true).queue());
    }

    @Override
    public void onStringSelectInteraction(net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent event) {
        if (!event.getComponentId().startsWith("shop:")) return;
        try {
            hub.select(event);
        } catch (RuntimeException e) {
            log.error("Menu {} failed: {}", event.getComponentId(), e.toString(), e);
            if (!event.isAcknowledged()) event.reply("Something went wrong. Please try again.").setEphemeral(true).queue();
        }
    }

    @Override
    public void onModalInteraction(net.dv8tion.jda.api.events.interaction.ModalInteractionEvent event) {
        hub.modal(event);
    }

    /** Only the roles on the picker, never Admin, Mod, Judge or the earned ones. */
    static boolean selfAssignable(Role role) {
        return ServerLayout.ROLES.stream().anyMatch(r -> r.selfAssign() && r.name().equalsIgnoreCase(role.getName()));
    }

    interface CardSource { Cards.Card get() throws Exception; }

    private static void reply(InteractionHook hook, CardSource source) {
        Cards.Card card;
        try {
            card = source.get();
        } catch (VibeCityApi.ApiException e) {
            log.warn("Command couldn't reach the app: {}", e.getMessage());
            hook.editOriginal("VibeCity is taking a short break. Please try again in a minute.").queue();
            return;
        } catch (Exception e) {
            log.error("Command failed: {}", e.toString());
            hook.editOriginal("Something went wrong. Please try again.").queue();
            return;
        }
        var data = Poster.create(card, true);
        hook.editOriginal(net.dv8tion.jda.api.utils.messages.MessageEditData.fromCreateData(data)).queue(null,
                err -> hook.editOriginal(net.dv8tion.jda.api.utils.messages.MessageEditData.fromCreateData(Poster.create(card, false))).queue());
    }
}
