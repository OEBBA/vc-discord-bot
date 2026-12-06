# VibeCity Discord bot

Posts tonight's **Hit of the Day** in the VibeCity Discord server and answers a few slash commands. It reads the
VibeCity app's bot API (`/api/bot/**`, shared secret) and only **links** to the app: entering, the 18+/state checks and
payments all happen in the app. It never reads messages (no message-content intent, no privileged intents).

Java 17 · Maven · JDA 5

## What it does

| Where | What | When |
|---|---|---|
| #tonight | **Doors open** card (prize, entry fee, close time, Enter button) | When a new Hit of the Day opens |
| #tonight | **Prize ticker**: one pinned message with prize, entrants, live countdown | Edited every 5 minutes |
| #tonight | **Last call**, pinging @Contest Alerts | Once, in the final hour before the close |
| #tonights-lineup | **Walkout card** per entered song (title + Listen link; artists stay anonymous until results) | Checked every minute, at most 8 per minute |
| #results | **Results**: top 3 with prizes, Listen buttons and **Enter again tonight** (re-entry link) | When a Hit of the Day finishes |

Commands (replies only you can see): `/tonight`, `/mysong` (your entry and last result: Judges, Peers and Fans
scores, the percentile and the trend; explains how to connect if you haven't), `/link`, and `/setup-server` for administrators.

### Battles (all inside the bot; no VibeCity account needed to play)

| What | How |
|---|---|
| `/battle song title i_own_this [opponent]` | `i_own_this` is required: False is turned away. The title and the file's tags are checked against `content/blocked-artists.txt` and download-site marks; the recording's fingerprint can't be another account's or a voided song. The **VibeCity Judge** (ffmpeg: loudness, peaks, dynamics, dead air, length) gives up to 10 points and the artist privately sees why. Then it's matched (a challenge for you first, then the queue) or waits up to 24 hours. 3 battles a day. |
| #battles | Both songs attached, vote buttons, **10 minutes**. Votes: one per person, final, not in your own battle, account 7+ days old and 24+ hours in the server. Only the vote total shows while it's on. |
| The bell | Score = Judge + 1 per vote, one number per side. Higher wins, equal is a **draw**. Monthly ladder (Elo, everyone starts at 1000, one ladder across all servers). |
| #battle-ladder | Pinned top 10, the season end and any Fan Spotlight; edited after every battle. Tier roles (Bronze/Silver/Gold/Diamond Battler) after 3 battles. |
| Season end (1st of the month, Eastern) | The #1 with 5+ battles is posted in **#mod-review** (home server) with their songs. **Approve**: champion news, the Battle Champion role, a DM explaining Premium and its tickets, and a month of Premium delivered to their linked VibeCity account (if not linked yet, the DM says how, and it's delivered within the hour once they link). **Stolen**: their songs are voided, a strike, and the review moves to #2. |
| `/battle-void battle side` (Manage Server) | Voids that song everywhere: its battles are undone on the ladder, its recording can't come back under any account, and its owner gets a strike (3 = can't battle). |
| `/vibecity` | The hub, with pages: 🏆 Leaderboard (paged) · 🥊 Battle (your record, battles left, the rules, leave the queue) · 📺 Tune in (live battles with links) · 🎯 Quests · 🛒 Shop |
| `/daily` | Check in: Vibe Points and a streak bonus. |

**Vibe Points**: quests (vote in 5 battles +30, fight a battle +40, `/daily` +10 plus 2 per streak day up to +20),
win +20, draw +10, weekly bonus +150 for all 3 quests on 5 days of a week. **Vibe Shop**: Premium Entry Ticket 300
(2 a month, to the linked app account), Extra Battle 50, Streak Shield 75, Name Color 150 (30 days), Leaderboard
Title 100 and Battle Flair 120 (for the season), Fan Spotlight 250 (24 hours), 1 Week of Premium 2000 (1 a month,
to the linked app account). App prizes go through the app's `/api/bot/rewards`, each granted once; if the account
isn't linked, nothing is spent.

What it already posted is saved in `bot-state.json`, so restarts never post twice. On the very first run, results that
already exist are treated as old news and not announced. If the app is down, the bot logs it once and skips until
it's back.

## 1. Discord Developer Portal

1. https://discord.com/developers/applications → your application.
2. **Bot**: *Reset Token* → copy it into `.env` as `DISCORD_TOKEN` (never share or commit it). Leave all three
   *Privileged Gateway Intents* **off**. *Public Bot* can be off.
3. **OAuth2 → Redirects** (for Connect Discord in the app): add `http://localhost:8081/discord/callback` and
   `https://vibecity.app/discord/callback`.
4. **OAuth2**: copy the *Client ID* and *Client Secret* for the app's `.env` (`DISCORD_CLIENT_ID`, `DISCORD_CLIENT_SECRET`).

## 2. Invite the bot

Replace `CLIENT_ID`:

```
https://discord.com/oauth2/authorize?client_id=CLIENT_ID&scope=bot%20applications.commands&permissions=271838225
```

`271838225` is exactly: Manage Channels, Manage Roles, View Channels, Send Messages, Embed Links, Attach Files
(the two songs on a battle card), Manage Messages
(pins), Read Message History (to edit its own ticker), Mention @everyone/roles (the last call), Connect, Speak, and
Create Invite (needed by the app to add people to the server when they connect their account).

After inviting, open **Server Settings → Roles** and make sure the bot's role is **above** the roles it creates, so the
role picker can hand them out. If the log says it couldn't pin the ticker, give the bot **Pin Messages** in #tonight.

## 3. Settings

`cp .env.example .env` and fill in:

| Key | Value |
|---|---|
| `DISCORD_TOKEN` | the bot token |
| `DISCORD_GUILD_ID` | your server's id (Developer Mode on → right-click the server → *Copy Server ID*) |
| `VIBECITY_API_URL` | the app, e.g. `http://localhost:8081` (on the server: `http://localhost:8081`, not through nginx) |
| `BOT_API_SECRET` | the same value as `BOT_API_SECRET` in the app's environment |
| `APP_PUBLIC_URL` | where links send people: `http://localhost:8081` locally, `https://vibecity.app` live |
| `BOT_STATE_FILE` | optional, default `bot-state.json` |
| `BOT_DB_FILE` | optional, default `bot.db`: battles, ratings, Vibe Points, quests, shop and seasons (back this file up) |
| `SONGS_DIR` | optional, default `songs`: battle song files, deleted after 70 days |
| `FFMPEG`, `FFPROBE` | optional, default `ffmpeg` and `ffprobe` on the PATH |
| `CONTEST_POSTS` | optional; `false` turns off the Hit of the Day posts (e.g. while testing against a demo app) |
| `BATTLE_TEST_MODE` | **local testing only**: `true` uses `bot-test.db`, lets brand-new accounts vote and adds `/battle-test-season` (ends the season now). Never on the live server. |

The app also needs `BOT_API_SECRET`, plus `DISCORD_CLIENT_ID`, `DISCORD_CLIENT_SECRET`, `DISCORD_REDIRECT_URI`, and
(to add people to the server on connect) `DISCORD_BOT_TOKEN` (same token) and `DISCORD_GUILD_ID`.

## 4. Run it

```bash
./mvnw package          # tests + target/vibecity-discord-bot.jar
java -jar target/vibecity-discord-bot.jar
```

Run it from this folder (it reads `.env` and `content/`). Then in Discord, as an administrator: `/setup-server`.
It creates only what's missing (safe to run again):

- **Start here**: #welcome, #rules, #announcements, #pick-your-roles (read-only; the bot posts)
- **Hit of the Day**: #tonight, #tonights-lineup, #results (read-only), #winner-qa
- **Radio**: 🔊 VibeCity Radio (a Stage channel if the server has Community enabled, otherwise voice), #now-playing, #premieres
- **Feedback & collabs**: #feedback (forum, 60s slow mode), #collab-board (forum), #resources
- **Community**: #general, #share-your-wins, #off-topic, 🔊 Hangout
- **Support**: #help, #bug-reports
- Roles: Admin, Mod, Judge, Hit of the Day Champion, 7-Day Entrant, 30-Day Entrant, Artist, Producer, Singer,
  Rapper, Songwriter, Contest Alerts, Radio Alerts. They're created **without permissions**: give Admin/Mod theirs
  in Server Settings.
- The role picker in #pick-your-roles (Artist, Producer, Singer, Rapper, Songwriter, Contest Alerts, Radio Alerts). Re-running it renames roles that were renamed here (Vocalist → Singer) and refreshes the picker buttons
- #welcome and #rules text from `content/welcome.md` and `content/rules.md`. Edit those files and run
  `/setup-server refresh_text:True` to update the posts.

## 5. Deploy on the VPS (systemd)

```bash
# on your computer
./mvnw package
scp target/vibecity-discord-bot.jar deploy@YOUR_SERVER:/tmp/
scp -r content deploy@YOUR_SERVER:/tmp/bot-content

# on the server
sudo mkdir -p /opt/vibecity-bot && sudo chown deploy:deploy /opt/vibecity-bot
mv /tmp/vibecity-discord-bot.jar /opt/vibecity-bot/
rm -rf /opt/vibecity-bot/content && mv /tmp/bot-content /opt/vibecity-bot/content
nano /opt/vibecity-bot/.env        # the settings above; APP_PUBLIC_URL=https://vibecity.app
chmod 600 /opt/vibecity-bot/.env
```

`/etc/systemd/system/vibecity-bot.service`:

```ini
[Unit]
Description=VibeCity Discord bot
After=network-online.target vibecity.service
Wants=network-online.target

[Service]
User=deploy
WorkingDirectory=/opt/vibecity-bot
ExecStart=/usr/bin/java -Xmx192m -jar /opt/vibecity-bot/vibecity-discord-bot.jar
Restart=always
RestartSec=10

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now vibecity-bot
journalctl -u vibecity-bot -f      # logs
```

Battles need **ffmpeg** (free): `sudo apt install ffmpeg`, then check `ffmpeg -hide_banner -muxers | grep chromaprint`
shows a line (the fingerprints). Without ffmpeg the bot still runs, but the Judge gives 0 and fingerprints are skipped.

Updating: copy the new jar over the old one and `sudo systemctl restart vibecity-bot`. `bot-state.json`, `bot.db` and
`songs/` stay in `/opt/vibecity-bot`, so nothing is posted twice and the ladder and points carry on.
Back up `bot.db` with the rest of the server (it's one file).

## Tests

```bash
./mvnw test
```

Card formatting (prize, countdowns, anonymous walkouts, results buttons, mention safety), the last-call window,
the lineup's paging, the state file, reading `.env`; battles end to end on an in-memory database (matching,
challenges, daily limits, votes, the bell, draws, Elo, quests, streaks, the weekly bonus, the shop and its limits,
voiding and strikes, the champion's review); the Judge, fingerprints and the blocked-artists checks; the hub pages.
One test runs the real ffmpeg on a generated song (skipped if ffmpeg isn't installed). No Discord or network needed.

## Layout

- `Main`: starts JDA (no privileged intents), registers commands, starts the jobs
- `Scheduler`: the timed posts; `Lineup`: which entries to post each minute
- `Cards`: every message's text and buttons; `Poster`: sends/edits them (falls back to plain links if Discord rejects a button)
- `Commands`: slash commands and role buttons; `ServerSetup` + `ServerLayout`: /setup-server
- `VibeCityApi`: the app's bot API; `BotState`: what's been posted; `Config`: `.env`
- `Battles`: /battle, votes, the bell, the ladder board, /battle-void, seasons and prizes, roles; `BattleCards`: their posts
- `Hub`: /vibecity pages (Leaderboard, Battle, Tune in, Quests, Shop), /daily and buying
- `Game`: the rules (battles, Elo, points, quests, shop, seasons) on `Db` (SQLite)
- `Audio`: ffmpeg (loudness, peaks, silence, tags, fingerprint); `Judge`: the 10 points and fingerprint matching; `Rights`: the blocked-artists checks
