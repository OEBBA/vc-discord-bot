package app.vibecity.bot;

import java.util.List;

/** What /setup-server creates: categories with their channels, and the roles. Kept as plain data. */
public final class ServerLayout {

    private ServerLayout() {}

    public enum Kind { TEXT, FORUM, VOICE, STAGE_OR_VOICE }

    /**
     * @param readOnly  @everyone can read but not post (the bot posts)
     * @param slowmode  seconds between posts per member (0 = off)
     */
    /**
     * @param modOnly     hidden from everyone but the Admin and Mod roles (and the bot)
     * @param formerNames old names: /setup-server renames a channel it finds under one of them (keeps its history and pins)
     */
    public record Channel(String name, Kind kind, boolean readOnly, int slowmode, String topic, boolean modOnly,
                          List<String> formerNames) {
        Channel(String name, Kind kind, boolean readOnly, int slowmode, String topic) {
            this(name, kind, readOnly, slowmode, topic, false, List.of());
        }
        Channel(String name, Kind kind, boolean readOnly, int slowmode, String topic, boolean modOnly) {
            this(name, kind, readOnly, slowmode, topic, modOnly, List.of());
        }
    }

    public record Category(String name, List<Channel> channels) {}

    /**
     * @param selfAssign  shown on the role picker in #pick-your-roles
     * @param formerNames old names: /setup-server renames a role it finds under one of them (e.g. Vocalist to Singer)
     */
    public record Role(String name, int color, boolean hoisted, boolean mentionable, boolean selfAssign, List<String> formerNames) {
        Role(String name, int color, boolean hoisted, boolean mentionable, boolean selfAssign) {
            this(name, color, hoisted, mentionable, selfAssign, List.of());
        }
    }

    // channel names used by the scheduler and the role picker
    public static final String TONIGHT = "tonight";
    public static final String LINEUP = "tonights-lineup";
    public static final String RESULTS = "results";
    public static final String WELCOME = "welcome";
    public static final String RULES = "rules";
    public static final String PICK_ROLES = "pick-your-roles";
    public static final String CONTEST_ALERTS = "Contest Alerts";

    /**
     * The only category everyone sees. Every other category is hidden until a member picks at least one role in
     * #pick-your-roles (staff roles Admin, Mod and Judge see everything too). See {@link #entryRoles()}.
     */
    public static final String START_HERE = "Start here";

    /**
     * Server order, top to bottom (/setup-server puts the categories and their channels in this order): the gate, then
     * what we want people to notice first (battles and the ladder, the general chat, the contest), then the rest.
     */
    public static final List<Category> CATEGORIES = List.of(
        new Category(START_HERE, List.of(
            new Channel(WELCOME, Kind.TEXT, true, 0, "Welcome to VibeCity"),
            new Channel(RULES, Kind.TEXT, true, 0, "Server rules"),
            new Channel(PICK_ROLES, Kind.TEXT, true, 0, "Pick a role to unlock the server"),
            new Channel("announcements", Kind.TEXT, true, 0, "News from VibeCity"))),
        new Category("Battles", List.of(
            new Channel(Battles.BATTLES, Kind.TEXT, true, 0, "Live song battles: listen, then vote. Start one with /battle",
                    false, List.of("battles")),
            new Channel(Battles.LADDER, Kind.TEXT, true, 0, "This month's battle ladder. #1 wins a month of VibeCity Premium",
                    false, List.of("battle-ladder")),
            new Channel(Battles.MOD_REVIEW, Kind.TEXT, false, 0, "Mods: review the season champion's songs", true))),
        new Category("Community", List.of(
            new Channel("general", Kind.TEXT, false, 0, null),
            new Channel("share-your-wins", Kind.TEXT, false, 0, "Streams, placements, gigs: share them"),
            new Channel("off-topic", Kind.TEXT, false, 0, null),
            new Channel("Hangout", Kind.VOICE, false, 0, null))),
        new Category("Hit of the Day", List.of(
            new Channel(TONIGHT, Kind.TEXT, true, 0, "Tonight's Hit of the Day: prize, entrants, time left"),
            new Channel(LINEUP, Kind.TEXT, true, 0, "Every song entered tonight"),
            new Channel(RESULTS, Kind.TEXT, true, 0, "Winners and prizes"),
            new Channel("winner-qa", Kind.TEXT, false, 0, "Ask the winners anything"))),
        new Category("Radio", List.of(
            new Channel("VibeCity Radio", Kind.STAGE_OR_VOICE, false, 0, null),
            new Channel("now-playing", Kind.TEXT, true, 0, "What's on VibeCity Radio"),
            new Channel("premieres", Kind.TEXT, true, 0, "New music premieres"))),
        new Category("Feedback & collabs", List.of(
            new Channel("feedback", Kind.FORUM, false, 60, "Post a song and get honest feedback. Give feedback to get feedback."),
            new Channel("collab-board", Kind.FORUM, false, 0, "Looking for a producer, vocalist, rapper or writer? Post here."),
            new Channel("resources", Kind.TEXT, false, 0, "Guides, tools and tips"))),
        new Category("Support", List.of(
            new Channel("help", Kind.TEXT, false, 0, "Questions about VibeCity"),
            new Channel("bug-reports", Kind.TEXT, false, 0, "Something broken? Tell us here")))
    );

    public static final List<Role> ROLES = List.of(
        new Role("Admin", 0xE74C3C, true, false, false),
        new Role("Mod", 0x3498DB, true, false, false),
        new Role("Judge", 0x9B59B6, true, false, false),
        new Role("Hit of the Day Champion", 0xFFC940, true, false, false),
        new Role(Battles.CHAMPION_ROLE, 0xFFC940, true, false, false),
        new Role("Diamond Battler", 0x22D3EE, false, false, false),
        new Role("Gold Battler", 0xFFC940, false, false, false),
        new Role("Silver Battler", 0xC0C7D0, false, false, false),
        new Role("Bronze Battler", 0xCD7F32, false, false, false),
        new Role("30-Day Entrant", 0xE67E22, false, false, false),
        new Role("7-Day Entrant", 0xF1C40F, false, false, false),
        new Role("Artist", 0x1ABC9C, false, false, true),
        new Role("Producer", 0x2ECC71, false, false, true),
        new Role("Singer", 0xE91E63, false, false, true, List.of("Vocalist")),
        new Role("Rapper", 0x95A5A6, false, false, true),
        new Role("Songwriter", 0x00BCD4, false, false, true),
        new Role(CONTEST_ALERTS, 0xFF5A5A, false, true, true),
        new Role("Radio Alerts", 0x8B5CF6, false, true, true)
    );

    /** Roles that unlock the gated categories: everything on the role picker, plus the staff roles. */
    public static List<String> entryRoles() {
        List<String> names = new java.util.ArrayList<>(List.of("Admin", "Mod", "Judge"));
        ROLES.stream().filter(Role::selfAssign).map(Role::name).forEach(names::add);
        return names;
    }

    /** Voice and stage channels get a speaker emoji in front ("🔊 VibeCity Radio"). */
    public static String displayName(Channel c) {
        return c.kind() == Kind.VOICE || c.kind() == Kind.STAGE_OR_VOICE ? "🔊 " + c.name() : c.name();
    }
}
