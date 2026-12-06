package app.vibecity.bot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.attribute.IPermissionContainer;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

/**
 * /setup-server: creates the VibeCity categories, channels and roles that are missing (it never deletes, renames or
 * changes what already exists, so it's safe to run again), posts the role picker, and the #welcome and #rules text
 * from {@code content/welcome.md} and {@code content/rules.md}. With {@code refresh_text} it edits those two posts to
 * the files' current text.
 */
public class ServerSetup {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ServerSetup.class);

    /** Read-only channels: @everyone reads, can't post or start threads; the bot posts, embeds and pins. */
    static final EnumSet<Permission> EVERYONE_DENY = EnumSet.of(Permission.MESSAGE_SEND, Permission.CREATE_PUBLIC_THREADS,
            Permission.CREATE_PRIVATE_THREADS, Permission.MESSAGE_SEND_IN_THREADS);
    static final EnumSet<Permission> BOT_ALLOW = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND,
            Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_ATTACH_FILES, Permission.MESSAGE_HISTORY, Permission.MESSAGE_MANAGE, Permission.MESSAGE_MENTION_EVERYONE);

    private final BotState state;
    private final Path contentDir;

    public ServerSetup(BotState state, Path contentDir) {
        this.state = state;
        this.contentDir = contentDir;
    }

    /** Runs the setup and returns a summary of what it created. Blocking: call it off the gateway thread. */
    public List<String> run(Guild guild, boolean refreshText) {
        List<String> created = new ArrayList<>();
        boolean community = guild.getFeatures().contains("COMMUNITY");

        for (ServerLayout.Role r : ServerLayout.ROLES) {
            if (!guild.getRolesByName(r.name(), true).isEmpty()) continue;
            // renamed in the layout (e.g. Vocalist -> Singer): rename the existing role, so members keep it
            Role old = r.formerNames().stream().flatMap(n -> guild.getRolesByName(n, true).stream()).findFirst().orElse(null);
            if (old != null) {
                String was = old.getName();
                old.getManager().setName(r.name()).complete();
                created.add("renamed role " + was + " → " + r.name());
                continue;
            }
            guild.createRole().setName(r.name()).setColor(r.color()).setHoisted(r.hoisted()).setMentionable(r.mentionable())
                    .setPermissions(0L).complete();
            created.add("role " + r.name());
        }

        for (ServerLayout.Category cat : ServerLayout.CATEGORIES) {
            Category category = guild.getCategoriesByName(cat.name(), true).stream().findFirst().orElse(null);
            if (category == null) {
                category = guild.createCategory(cat.name()).complete();
                created.add("category " + cat.name());
            }
            for (ServerLayout.Channel ch : cat.channels()) {
                String name = ServerLayout.displayName(ch);
                if (find(category, name) != null) continue;
                GuildChannel made = create(guild, category, ch, name, community);
                created.add("#" + name + " (" + kindOf(made) + ")");
                if (ch.readOnly() && made instanceof IPermissionContainer pc) readOnly(guild, pc);
                if (ch.modOnly() && made instanceof IPermissionContainer pc) modOnly(guild, pc);
            }
        }

        post(guild, refreshText, created);
        state.save();
        return created;
    }

    private GuildChannel create(Guild guild, Category category, ServerLayout.Channel ch, String name, boolean community) {
        switch (ch.kind()) {
            case VOICE:
                return category.createVoiceChannel(name).complete();
            case STAGE_OR_VOICE:
                if (community) {
                    try {
                        return category.createStageChannel(name).complete();
                    } catch (ErrorResponseException e) {
                        log.warn("Couldn't create a Stage channel ({}); making a voice channel", e.getMeaning());
                    }
                }
                return category.createVoiceChannel(name).complete();
            case FORUM:
                try {
                    var forum = category.createForumChannel(name);
                    if (ch.topic() != null) forum.setTopic(ch.topic());
                    if (ch.slowmode() > 0) forum.setSlowmode(ch.slowmode());
                    return forum.complete();
                } catch (ErrorResponseException e) {
                    log.warn("Couldn't create forum #{} ({}); making a text channel", name, e.getMeaning());
                }
                // fall through to a text channel
            case TEXT:
            default:
                var text = category.createTextChannel(name);
                if (ch.topic() != null) text.setTopic(ch.topic());
                if (ch.slowmode() > 0) text.setSlowmode(ch.slowmode());
                return text.complete();
        }
    }

    private static void readOnly(Guild guild, IPermissionContainer channel) {
        channel.upsertPermissionOverride(guild.getSelfMember()).grant(BOT_ALLOW).complete();
        channel.upsertPermissionOverride(guild.getPublicRole()).deny(EVERYONE_DENY).complete();
    }

    /** Only Admin and Mod (and server admins, who see everything) can see it. */
    private static void modOnly(Guild guild, IPermissionContainer channel) {
        channel.upsertPermissionOverride(guild.getSelfMember()).grant(BOT_ALLOW).complete();
        channel.upsertPermissionOverride(guild.getPublicRole()).deny(Permission.VIEW_CHANNEL).complete();
        for (String name : List.of("Admin", "Mod")) {
            for (Role r : guild.getRolesByName(name, true)) {
                channel.upsertPermissionOverride(r).grant(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_HISTORY).complete();
            }
        }
    }

    // ---------- posts ----------

    private void post(Guild guild, boolean refreshText, List<String> created) {
        TextChannel welcome = text(guild, ServerLayout.WELCOME);
        TextChannel rules = text(guild, ServerLayout.RULES);
        TextChannel picker = text(guild, ServerLayout.PICK_ROLES);

        if (welcome != null) {
            String id = postOrRefresh(welcome, state.welcomeMessageId, starter("welcome.md", "👋 Welcome to VibeCity"), refreshText);
            if (!id.equals(state.welcomeMessageId)) created.add("#welcome text");
            state.welcomeMessageId = id;
        }
        if (rules != null) {
            String id = postOrRefresh(rules, state.rulesMessageId, starter("rules.md", "📜 Server rules"), refreshText);
            if (!id.equals(state.rulesMessageId)) created.add("#rules text");
            state.rulesMessageId = id;
        }
        if (picker != null) {
            if (exists(picker, state.rolePickerMessageId)) {
                // always brought up to date (renamed or new roles); harmless when nothing changed
                picker.editMessageEmbedsById(state.rolePickerMessageId, rolePickerEmbed())
                        .setComponents(rolePickerRows(guild)).complete();
            } else {
                Message m = picker.sendMessageEmbeds(rolePickerEmbed()).setComponents(rolePickerRows(guild)).complete();
                state.rolePickerMessageId = m.getId();
                created.add("role picker");
            }
        }
    }

    static net.dv8tion.jda.api.entities.MessageEmbed rolePickerEmbed() {
        return new EmbedBuilder().setColor(Cards.PINK).setTitle("🎭 Who are you in the studio?")
                .setDescription("Tap to add a role, tap again to drop it. Mix and match.\n\n"
                        + "🎤 **Artist** · 🎛️ **Producer** · 🎙️ **Singer** · 🔥 **Rapper** · ✍️ **Songwriter**\n\n"
                        + "🔔 **Contest Alerts**: a ping for the last call before Hit of the Day closes\n"
                        + "📻 **Radio Alerts**: a ping when a premiere drops")
                .setFooter("You can change these any time").build();
    }

    static final java.util.Map<String, String> ROLE_EMOJI = java.util.Map.of("Artist", "🎤", "Producer", "🎛️",
            "Singer", "🎙️", "Rapper", "🔥", "Songwriter", "✍️", "Contest Alerts", "🔔", "Radio Alerts", "📻");

    /** The self-assignable roles as buttons, five per row. Button ids are "role:&lt;roleId&gt;". */
    static List<ActionRow> rolePickerRows(Guild guild) {
        List<Button> buttons = new ArrayList<>();
        for (ServerLayout.Role r : ServerLayout.ROLES) {
            if (!r.selfAssign()) continue;
            Role role = guild.getRolesByName(r.name(), true).stream().findFirst().orElse(null);
            if (role == null) continue;
            Button b = Button.secondary("role:" + role.getId(), r.name());
            String emoji = ROLE_EMOJI.get(r.name());
            buttons.add(emoji == null ? b : b.withEmoji(net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode(emoji)));
        }
        List<ActionRow> rows = new ArrayList<>();
        for (int i = 0; i < buttons.size(); i += 5) rows.add(ActionRow.of(buttons.subList(i, Math.min(i + 5, buttons.size()))));
        return rows;
    }

    private String postOrRefresh(TextChannel ch, String messageId, EmbedBuilder embed, boolean refresh) {
        if (exists(ch, messageId)) {
            if (refresh) ch.editMessageEmbedsById(messageId, embed.build()).complete();
            return messageId;
        }
        return ch.sendMessageEmbeds(embed.build()).complete().getId();
    }

    private static boolean exists(TextChannel ch, String messageId) {
        if (messageId == null) return false;
        try {
            ch.retrieveMessageById(messageId).complete();
            return true;
        } catch (ErrorResponseException e) {
            return false;
        }
    }

    /** The text of content/&lt;file&gt; (first "# " line = title). Built-in text if the file is missing. */
    EmbedBuilder starter(String file, String fallbackTitle) {
        String body;
        try {
            body = Files.readString(contentDir.resolve(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            body = "# " + fallbackTitle + "\n(Add " + file + " to the bot's content folder, then run /setup-server refresh_text:True.)";
        }
        String title = fallbackTitle;
        String[] lines = body.strip().split("\\R", 2);
        if (lines[0].startsWith("# ")) {
            title = lines[0].substring(2).strip();
            body = lines.length > 1 ? lines[1].strip() : "";
        }
        if (body.length() > 4000) body = body.substring(0, 4000);
        return new EmbedBuilder().setColor(Cards.GOLD).setTitle(title).setDescription(body);
    }

    // ---------- lookups ----------

    static TextChannel text(Guild guild, String name) {
        return guild.getTextChannelsByName(name, true).stream().findFirst().orElse(null);
    }

    private static GuildChannel find(Category category, String name) {
        return category.getChannels().stream().filter(c -> c.getName().equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    private static String kindOf(GuildChannel c) {
        return c.getType().name().toLowerCase().replace("guild_", "");
    }
}
