package app.vibecity.bot;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.interactions.components.text.TextInput;
import net.dv8tion.jda.api.interactions.components.text.TextInputStyle;
import net.dv8tion.jda.api.interactions.modals.Modal;
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder;

/**
 * {@code /vibecity}: the bot's hub, one private message with pages you flip with buttons (only you see it):
 * 🏆 Leaderboard (paged), 🥊 Battle, 📺 Tune in, 🎯 Quests and 🛒 Shop. Plus {@code /daily} and the shop's buying.
 * The pages are built in {@link #page}, which tests call directly.
 */
public class Hub {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Hub.class);

    /** POINTS, GUIDE and PREMIUM are reached from buttons under the leaderboard (a nav row holds only 5 buttons). */
    public enum Page { LADDER, BATTLE, TUNE, QUESTS, SHOP, POINTS, GUIDE, PREMIUM }

    static final int PER_PAGE = 10;
    static final List<String> FLAIRS = List.of("🔥", "⚡", "👑", "💎", "🌙", "🎸", "🎹", "🎧", "🦋", "🐐");

    public record View(MessageEmbed embed, List<ActionRow> rows) {}

    private final Game game;
    private final Battles battles;
    private final VibeCityApi api;
    private final Config config;

    public Hub(Game game, Battles battles, VibeCityApi api, Config config) {
        this.game = game;
        this.battles = battles;
        this.api = api;
        this.config = config;
    }

    // ---------- commands ----------

    public void open(SlashCommandInteractionEvent event) {
        String guild = event.getGuild() == null ? null : event.getGuild().getId();
        game.player(event.getUser().getId(), Battles.displayName(event.getMember(), event.getUser().getEffectiveName()));
        View v = page(Page.LADDER, 0, event.getUser().getId(), guild);
        event.replyEmbeds(v.embed()).setComponents(v.rows()).setEphemeral(true).queue();
    }

    public void daily(SlashCommandInteractionEvent event) {
        String name = Battles.displayName(event.getMember(), event.getUser().getEffectiveName());
        event.reply(checkInText(game.checkIn(event.getUser().getId(), name))).setEphemeral(true).queue();
    }

    static String checkInText(Game.CheckIn c) {
        if (c.already()) return "✅ You already checked in today. Streak: **" + c.streak() + " day" + (c.streak() == 1 ? "" : "s")
                + "** 🔥 Come back tomorrow!";
        StringBuilder sb = new StringBuilder("☀️ Checked in! **+" + c.earned() + " Vibe Points**");
        if (c.streak() > 1) sb.append(" · 🔥 **").append(c.streak()).append("-day streak**");
        if (c.shieldsUsed() > 0) sb.append("\n🛡️ A Streak Shield saved your streak.");
        if (c.questBonus() > 0) sb.append("\n🎯 Plus **+").append(c.questBonus()).append("** from quests you finished!");
        return sb.append("\nSee your quests with /vibecity → Quests.").toString();
    }

    // ---------- buttons, menus and the title form ----------

    public void button(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        String me = event.getUser().getId();
        String guild = event.getGuild() == null ? null : event.getGuild().getId();
        String[] p = id.split(":");
        if (id.equals("hub:leave")) {
            boolean left = game.leaveQueue(me);
            View v = page(Page.BATTLE, 0, me, guild);
            event.editMessage(edit(v)).queue();
            event.getHook().sendMessage(left ? "👋 You left the queue and got your battle back." : "You weren't waiting.").setEphemeral(true).queue();
        } else if (id.equals("hub:daily")) {
            String name = Battles.displayName(event.getMember(), event.getUser().getEffectiveName());
            String text = checkInText(game.checkIn(me, name));
            event.editMessage(edit(page(Page.QUESTS, 0, me, guild))).queue();
            event.getHook().sendMessage(text).setEphemeral(true).queue();
        } else if (id.startsWith("hub:")) {
            Page page = Page.valueOf(p[1]);
            int n = p.length > 2 ? Integer.parseInt(p[2]) : 0;
            event.editMessage(edit(page(page, n, me, guild))).queue();
        } else if (id.startsWith("shop:buy:")) {
            buy(event, Game.Item.valueOf(p[2]), null);
        }
    }

    public void select(StringSelectInteractionEvent event) {
        String id = event.getComponentId();
        String me = event.getUser().getId();
        String value = event.getValues().get(0);
        if (id.equals("shop:pick")) {
            Game.Item item = Game.Item.valueOf(value);
            if (game.points(me) < item.price) {
                event.reply("💸 " + item.label + " costs **" + item.price + "** and you have **" + game.points(me)
                        + "**. Quests and wins earn more!").setEphemeral(true).queue();
                return;
            }
            switch (item) {
                case TITLE -> event.replyModal(Modal.create("shop:title", "Your leaderboard title")
                        .addComponents(ActionRow.of(TextInput.create("title", "Title (shown next to your name)", TextInputStyle.SHORT)
                                .setRequiredRange(2, 24).setPlaceholder("e.g. Late Night Legend").build())).build()).queue();
                case NAME_COLOR -> event.reply("🎨 Pick your color (" + item.price + " points, 30 days):").setEphemeral(true)
                        .setComponents(ActionRow.of(StringSelectMenu.create("shop:color").addOptions(
                                Battles.COLORS.keySet().stream().map(c -> net.dv8tion.jda.api.interactions.components.selections.SelectOption.of(c, c)).toList())
                                .build())).queue();
                case FLAIR -> event.reply("✨ Pick your flair (" + item.price + " points, this season):").setEphemeral(true)
                        .setComponents(ActionRow.of(StringSelectMenu.create("shop:flair").addOptions(
                                FLAIRS.stream().map(f -> net.dv8tion.jda.api.interactions.components.selections.SelectOption.of(f, f)
                                        .withEmoji(Emoji.fromUnicode(f))).toList()).build())).queue();
                default -> event.reply(item.emoji + " **" + item.label + "** for **" + item.price + " Vibe Points**?\n" + item.about
                                + (item.appPrize() ? "\n🔗 Needs your Discord linked to VibeCity (/link)." : ""))
                        .setEphemeral(true).setComponents(ActionRow.of(Button.success("shop:buy:" + item.name(), "Buy it")
                                .withEmoji(Emoji.fromUnicode("🛒")))).queue();
            }
        } else if (id.equals("shop:color")) {
            buy(event, Game.Item.NAME_COLOR, value);
        } else if (id.equals("shop:flair")) {
            buy(event, Game.Item.FLAIR, value);
        }
    }

    public void modal(ModalInteractionEvent event) {
        if (!event.getModalId().equals("shop:title")) return;
        String title = event.getValue("title").getAsString().strip().replaceAll("\\s+", " ");
        String bad = titleProblem(title);
        if (bad != null) {
            event.reply("That title can't be used: " + bad).setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue();
        deliver(event.getHook(), event.getGuild(), event.getUser().getId(), Game.Item.TITLE, title);
    }

    /** Titles are shown to everyone: no mentions, links or formatting tricks. */
    static String titleProblem(String t) {
        if (t.length() < 2 || t.length() > 24) return "use 2 to 24 characters.";
        if (t.contains("@") || t.contains("<") || t.contains("://") || t.matches("(?i).*(discord\\.gg|\\.com|\\.net|\\.app).*")) {
            return "no mentions or links.";
        }
        return null;
    }

    private void buy(net.dv8tion.jda.api.interactions.callbacks.IReplyCallback event, Game.Item item, String detail) {
        event.deferReply(true).queue();
        deliver(event.getHook(), event.getGuild(), event.getUser().getId(), item, detail);
    }

    /** Takes the points, then delivers; anything that can't be delivered is refunded. */
    void deliver(InteractionHook hook, Guild guild, String me, Game.Item item, String detail) {
        if (item == Game.Item.NAME_COLOR && guild == null) {
            hook.editOriginal("Buy a name color inside the server where you want it.").queue();
            return;
        }
        battles.submit(() -> {
            Game.Purchase p = game.buy(me, item, detail);
            if (p.outcome() != Game.Bought.OK) {
                hook.editOriginal(refusal(p.outcome(), item)).queue();
                return;
            }
            String done;
            switch (item) {
                case TICKET, PREMIUM_WEEK -> {
                    VibeCityApi.Reward r;
                    try {
                        r = api.reward("shop-" + p.purchaseId(), me, item == Game.Item.TICKET ? "TICKET" : "PREMIUM_WEEK", 1, "Vibe Shop");
                    } catch (VibeCityApi.ApiException e) {
                        game.refund(p.purchaseId());
                        hook.editOriginal("VibeCity is taking a short break, so nothing was spent. Please try again in a minute.").queue();
                        return;
                    }
                    if (r == VibeCityApi.Reward.NOT_LINKED) {
                        game.refund(p.purchaseId());
                        hook.editOriginal("🔗 This prize goes to your VibeCity account, and this Discord isn't linked yet. "
                                + "Run **/link** (free sign-up), then buy it again. Nothing was spent.").queue();
                        return;
                    }
                    done = item == Game.Item.TICKET
                            ? "🎟️ **A Premium Entry Ticket is on your VibeCity account!** Use it to enter any contest free: " + config.publicUrl() + "/affiliate"
                            : "👑 **A week of VibeCity Premium is on your account!** " + config.publicUrl() + "/affiliate";
                }
                case NAME_COLOR -> {
                    if (!battles.giveColor(guild, me, detail)) {
                        game.refund(p.purchaseId());
                        hook.editOriginal("I couldn't set the color (the bot needs Manage Roles). Nothing was spent.").queue();
                        return;
                    }
                    done = "🎨 Your name is **" + detail + "** for 30 days!";
                }
                case TITLE -> done = "🏷️ Your title **" + Cards.md(detail) + "** is on the ladder for this season!";
                case FLAIR -> done = "✨ " + detail + " is next to your name for this season!";
                case EXTRA_BATTLE -> done = "🥊 One more battle today. Run **/battle**!";
                case STREAK_SHIELD -> done = "🛡️ Shield ready. Miss a day and your streak survives.";
                case SPOTLIGHT -> done = "🔦 Your latest battle song is in the spotlight for 24 hours!";
                default -> done = "Done!";
            }
            hook.editOriginal(done + "\n💰 " + game.points(me) + " Vibe Points left.").queue();
            if (item == Game.Item.SPOTLIGHT || item == Game.Item.TITLE || item == Game.Item.FLAIR) battles.refreshBoards();
            log.info("{} bought {}", me, item);
        });
    }

    static String refusal(Game.Bought b, Game.Item item) {
        return switch (b) {
            case NOT_ENOUGH_POINTS -> "💸 Not enough Vibe Points for " + item.label + " (" + item.price + ").";
            case MONTHLY_LIMIT -> "📅 That's the most " + item.label + " you can get this month (" + item.perMonth + "). New month, new chances!";
            case HOLDING_MAX -> "🛡️ You already hold " + Game.MAX_SHIELDS + " shields.";
            case DAILY_LIMIT -> "🥊 That's " + Game.MAX_EXTRA_PER_DAY + " extra battles today already.";
            case NO_SONG -> "🔦 Battle a song first, then put it in the spotlight.";
            case OK -> "Done!";
        };
    }

    private static net.dv8tion.jda.api.utils.messages.MessageEditData edit(View v) {
        return new MessageEditBuilder().setEmbeds(v.embed()).setComponents(v.rows()).setContent(null).build();
    }

    // ---------- the pages ----------

    public View page(Page page, int n, String me, String guildId) {
        Instant now = game.now();
        String season = Game.season(now);
        EmbedBuilder e = new EmbedBuilder();
        List<ActionRow> rows = new ArrayList<>();
        rows.add(nav(page));
        switch (page) {
            case LADDER -> {
                int size = game.ladderSize(season);
                int pages = Math.max(1, (size + PER_PAGE - 1) / PER_PAGE);
                int pg = Math.max(0, Math.min(n, pages - 1));
                int mine = game.place(season, me);
                e.setColor(Cards.DEEP_BLUE).setTitle("🏆 Leaderboard · " + Game.seasonName(season))
                        .setDescription(BattleCards.rows(game.ladder(season, pg * PER_PAGE, PER_PAGE), season, me)
                                + "\n\n" + (mine > 0 ? "📍 You're **#" + mine + "** of " + size + "." : "📍 You're not on the ladder yet: one battle puts you on.")
                                + "\n⏳ Season ends " + Cards.relative(Game.seasonEnds(now)) + ". #1 wins a month of VibeCity Premium. 👑")
                        .setFooter("Page " + (pg + 1) + " of " + pages + " · rating · wins-losses-draws");
                rows.add(ActionRow.of(
                        Button.secondary("hub:LADDER:" + (pg - 1), "◀ Prev").withDisabled(pg == 0),
                        Button.secondary("hub:LADDER:" + (pg + 1), "Next ▶").withDisabled(pg >= pages - 1)));
                rows.add(boardsRow(Page.LADDER));
            }
            case POINTS -> {
                int size = game.pointsBoardSize(season);
                int pages = Math.max(1, (size + PER_PAGE - 1) / PER_PAGE);
                int pg = Math.max(0, Math.min(n, pages - 1));
                int mine = game.pointsPlace(season, me);
                e.setColor(Cards.GOLD).setTitle("💰 Points board · " + Game.seasonName(season))
                        .setDescription(BattleCards.pointsRows(game.pointsBoard(season, pg * PER_PAGE, PER_PAGE), pg * PER_PAGE, season, me)
                                + "\n\n" + (mine > 0 ? "📍 You're **#" + mine + "** with **" + game.earned(season, me) + "** earned."
                                        : "📍 Earn your first points: enter Hit of the Day, /drop a song or /daily.")
                                + "\n⏳ Resets " + Cards.relative(Game.seasonEnds(now)) + ". Tap 📖 How to climb for every way to earn.")
                        .setFooter("Page " + (pg + 1) + " of " + pages + " · Vibe Points earned this season");
                rows.add(ActionRow.of(
                        Button.secondary("hub:POINTS:" + (pg - 1), "◀ Prev").withDisabled(pg == 0),
                        Button.secondary("hub:POINTS:" + (pg + 1), "Next ▶").withDisabled(pg >= pages - 1)));
                rows.add(boardsRow(Page.POINTS));
            }
            case GUIDE -> {
                e.setColor(Cards.GREEN).setTitle("📖 How to climb").setDescription(BattleCards.guide());
                rows.add(boardsRow(Page.GUIDE));
            }
            case PREMIUM -> {
                e.setColor(Cards.GOLD).setTitle("👑 What's VibeCity Premium?")
                        .setDescription(BattleCards.premium(perks(), publicUrl()));
                rows.add(ActionRow.of(Button.link(publicUrl() + "/subscription", "See Premium plans").withEmoji(Emoji.fromUnicode("👑"))));
                rows.add(boardsRow(Page.PREMIUM));
            }
            case BATTLE -> {
                var rec = game.record(season, me).orElse(null);
                int left = game.battlesLeft(me);
                var waiting = game.waitingFor(me);
                StringBuilder d = new StringBuilder();
                if (rec != null) {
                    d.append("📈 Rating **").append(Db.num(rec, "rating")).append("** · #").append(game.place(season, me))
                            .append(" · ").append(Db.num(rec, "wins")).append("W ").append(Db.num(rec, "losses")).append("L ")
                            .append(Db.num(rec, "draws")).append("D this season\n");
                } else {
                    d.append("📈 No battles yet this season. Everyone starts at ").append(Game.START_RATING).append(".\n");
                }
                d.append("🥊 Battles left today: **").append(Math.max(0, left)).append("**\n");
                if (waiting.isPresent()) {
                    String target = Db.str(waiting.get(), "target");
                    d.append(target == null ? "⏳ You're in the queue, waiting for an opponent.\n"
                            : "⏳ Waiting for <@" + target + "> to accept your challenge.\n");
                }
                if (guildId != null) d.append("👥 Waiting for an opponent here: **").append(game.queueSize(guildId)).append("**\n");
                d.append("\n**How battles work**\n")
                        .append("1. Run **/battle** with your song, its title and **i_own_this: True** (your own music only).\n")
                        .append("   Add **opponent** to challenge someone, or leave it empty to take the next opponent.\n")
                        .append("2. Both songs go up in #" + Battles.BATTLES + " and the crowd has **10 minutes** to vote.\n")
                        .append("3. Each song's score is the **VibeCity Judge** (up to 10, for how well it's made) **+ 1 per vote**. ")
                        .append("Higher wins, equal is a draw.\n")
                        .append("4. Wins move you up the monthly ladder. The **#1** wins **a month of VibeCity Premium**. ")
                        .append("Champions are checked by a person: other people's songs are voided.\n")
                        .append(Game.BATTLES_PER_DAY).append(" battles a day. No VibeCity account needed to play.");
                e.setColor(Cards.PINK).setTitle("🥊 Battle").setDescription(d.toString());
                if (waiting.isPresent()) rows.add(ActionRow.of(Button.danger("hub:leave", "Leave the queue").withEmoji(Emoji.fromUnicode("👋"))));
            }
            case TUNE -> {
                StringBuilder d = new StringBuilder();
                var live = guildId == null ? List.<Map<String, Object>>of() : game.live(guildId);
                if (live.isEmpty()) d.append("📺 No battles on right now. Start one with **/battle** and the crowd will come. 🎤\n");
                for (var b : live) {
                    String a = game.song(Db.num(b, "a_song")).map(s -> Db.str(s, "title")).orElse("?");
                    String bt = game.song(Db.num(b, "b_song")).map(s -> Db.str(s, "title")).orElse("?");
                    long votes = Db.num(b, "a_votes") + Db.num(b, "b_votes");
                    d.append("🔴 **#").append(Db.num(b, "id")).append("** ").append(Cards.md(a)).append(" 🆚 ").append(Cards.md(bt))
                            .append("\n   ends ").append(Cards.relative(Instant.ofEpochMilli(Db.num(b, "ends_at"))))
                            .append(" · ").append(votes).append(" vote").append(votes == 1 ? "" : "s");
                    if (Db.str(b, "message_id") != null) {
                        d.append(" · [watch & vote](https://discord.com/channels/").append(guildId).append('/')
                                .append(Db.str(b, "channel_id")).append('/').append(Db.str(b, "message_id")).append(')');
                    }
                    d.append('\n');
                }
                var spots = game.spotlights();
                if (!spots.isEmpty()) {
                    d.append("\n**🔦 Fan Spotlight**\n");
                    for (var s : spots.subList(0, Math.min(3, spots.size()))) {
                        d.append("• **").append(Cards.md(Db.str(s, "title"))).append("** by ").append(Cards.md(Db.str(s, "name"))).append('\n');
                    }
                }
                d.append("\n🗳️ Voting in 5 battles a day is a quest: **+" + Game.QUEST_VOTES + " Vibe Points**.");
                e.setColor(Cards.RED).setTitle("📺 Tune in").setDescription(d.toString());
                rows.add(ActionRow.of(Button.secondary("hub:TUNE:0", "Refresh").withEmoji(Emoji.fromUnicode("🔄"))));
            }
            case QUESTS -> {
                Game.Quests q = game.quests(me);
                String d = "Resets at midnight Eastern.\n\n"
                        + check(q.votes() >= Game.VOTES_FOR_QUEST) + " **Vote in " + Game.VOTES_FOR_QUEST + " battles** · "
                        + Math.min(q.votes(), Game.VOTES_FOR_QUEST) + "/" + Game.VOTES_FOR_QUEST + " · +" + Game.QUEST_VOTES + "\n"
                        + check(q.fought()) + " **Fight a battle** (until the bell) · +" + Game.QUEST_FIGHT + "\n"
                        + check(q.checkedIn()) + " **Check in** with /daily · +" + Game.QUEST_CHECK_IN + " (+"
                        + Game.STREAK_BONUS_PER_DAY + " per streak day, up to +" + Game.STREAK_BONUS_MAX + ")\n\n"
                        + "🔥 Streak: **" + q.streak() + " day" + (q.streak() == 1 ? "" : "s") + "** · 🛡️ Shields: "
                        + Db.num(game.playerRow(me), "shields") + "\n"
                        + "📅 Weekly bonus: all 3 quests on " + Game.WEEKLY_DAYS + " days this week · **"
                        + Math.min(q.fullDaysThisWeek(), Game.WEEKLY_DAYS) + "/" + Game.WEEKLY_DAYS + "** · +" + Game.WEEKLY_BONUS
                        + (q.weeklyPaid() ? " ✅" : "") + "\n"
                        + "🏆 Also: win a battle **+" + Game.WIN_POINTS + "**, draw **+" + Game.DRAW_POINTS + "**\n\n"
                        + "💰 You have **" + q.points() + " Vibe Points**. See what they get you in the 🛒 Shop.";
                e.setColor(Cards.GREEN).setTitle("🎯 Daily quests").setDescription(d);
                if (!q.checkedIn()) rows.add(ActionRow.of(Button.success("hub:daily", "Check in").withEmoji(Emoji.fromUnicode("☀️"))));
            }
            case SHOP -> {
                long pts = game.points(me);
                StringBuilder d = new StringBuilder("💰 You have **" + pts + " Vibe Points**.\n"
                        + "Earn them with daily quests (🎯), battle wins and the weekly bonus. Spend them here:\n\n");
                for (Game.Item it : Game.Item.values()) {
                    d.append(it.emoji).append(" **").append(it.label).append("** · **").append(it.price).append("**")
                            .append(pts >= it.price ? " ✅" : "").append("\n   ").append(it.about);
                    if (it.perMonth > 0) d.append(" (").append(game.boughtThisMonth(me, it)).append(" of ").append(it.perMonth).append(" this month)");
                    d.append('\n');
                }
                d.append("\n🎟️ and 👑 go to your VibeCity account: link it once with /link.");
                e.setColor(Cards.GOLD).setTitle("🛒 Vibe Shop").setDescription(d.toString());
                StringSelectMenu.Builder menu = StringSelectMenu.create("shop:pick").setPlaceholder("Buy something…");
                for (Game.Item it : Game.Item.values()) {
                    menu.addOption(it.label + " (" + it.price + ")", it.name(), BattleCards.trim(it.about, 100), Emoji.fromUnicode(it.emoji));
                }
                rows.add(ActionRow.of(menu.build()));
            }
        }
        return new View(e.build(), rows);
    }

    /** Under the leaderboard: switch boards, the guide and what Premium is. */
    static ActionRow boardsRow(Page current) {
        return ActionRow.of(
                boardButton(Page.LADDER, "Battle ladder", "🥊", current),
                boardButton(Page.POINTS, "Points", "💰", current),
                boardButton(Page.GUIDE, "How to climb", "📖", current),
                boardButton(Page.PREMIUM, "Premium", "👑", current));
    }

    /** Ids end in ":0" so they never repeat the nav row's ("hub:LADDER"): Discord refuses a message with the same id twice. */
    private static Button boardButton(Page p, String label, String emoji, Page current) {
        Button b = (p == current ? Button.primary("hub:" + p.name() + ":0", label) : Button.secondary("hub:" + p.name() + ":0", label))
                .withEmoji(Emoji.fromUnicode(emoji));
        return p == current ? b.asDisabled() : b;
    }

    /** What Premium gives, from the app (falls back to the built-in list if the app can't be reached). */
    private List<String> perks() {
        if (api == null) return BattleCards.PREMIUM_FALLBACK;
        try {
            var p = api.premiumPerks();
            if (p.isPresent() && p.get().path("perks").isArray() && !p.get().path("perks").isEmpty()) {
                List<String> out = new ArrayList<>();
                p.get().path("perks").forEach(x -> out.add(x.asText()));
                return out;
            }
        } catch (VibeCityApi.ApiException e) {
            log.debug("No perks list: {}", e.getMessage());
        }
        return BattleCards.PREMIUM_FALLBACK;
    }

    private String publicUrl() {
        return config == null ? "https://vibecity.app" : config.publicUrl();
    }

    static ActionRow nav(Page current) {
        return ActionRow.of(
                navButton(Page.LADDER, "Leaderboard", "🏆", current),
                navButton(Page.BATTLE, "Battle", "🥊", current),
                navButton(Page.TUNE, "Tune in", "📺", current),
                navButton(Page.QUESTS, "Quests", "🎯", current),
                navButton(Page.SHOP, "Shop", "🛒", current));
    }

    private static Button navButton(Page p, String label, String emoji, Page current) {
        Button b = (p == current ? Button.primary("hub:" + p.name(), label) : Button.secondary("hub:" + p.name(), label))
                .withEmoji(Emoji.fromUnicode(emoji));
        return p == current && p != Page.LADDER ? b.asDisabled() : b;
    }

    private static String check(boolean done) {
        return done ? "✅" : "⬜";
    }
}
