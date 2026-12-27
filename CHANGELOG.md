# Changelog

## 0.3.21

- Updates reach you sooner. Odyssey looks for a new version every time you start the game and about every 10 minutes while you play, and always installs the newest one when you quit.

## 0.3.20

- Updates need nothing from you anymore. Odyssey downloads them while you play, installs them when you quit, and tells you once when you're on the new version.
- An update that was cut off, for example because your computer turned off, now finishes by itself.
- If an update can't be installed in your setup, Odyssey tells you why.
- On 0.3.17 or older? Click **Download** one last time, wait for the ready message, then restart Minecraft.

## 0.3.19

- Keep guild chat in order when an item preview is slow. If the picture takes too long, the text and item label go through without it.
- Reconnect automatically if the bridge goes quiet or your session expires. Queued messages now go through in smaller batches so a busy reconnect won't wipe the queue.
- Pause the bridge when you leave a guild or get kicked. After you join Alps or Vale, Odyssey resumes when your membership is confirmed.

## 0.3.18

- On 0.3.4 through 0.3.17, click **Download** or run `/odyssey update download` one last time. Wait for the ready message, then quit Minecraft and reopen it. On older versions, replace the JAR manually.
- From 0.3.18 on, Odyssey downloads compatible updates in the background and installs them when you quit. Click **What's new** next time you play to see what changed.
- Prefer to choose each time? Click **Ask first** to cancel a pending automatic update and switch to prompts, or run `/odyssey update auto off`. If you already turned off update checks, they stay off.

## 0.3.17

- Let rank badges in a Discord gradient or holographic role colour flow along with the sender's name. `/odyssey config animatedRoleColors false` keeps both still.

## 0.3.16

- Show what a Discord reply answers: a quote line with the original author and the start of their message, above the reply. A reply to something said in game names the player, with their Minecraft head, rather than the bridge.
- Click a Discord message to open it on Discord, or a quote to open the original. Minecraft's link settings and confirmation apply.
- Give Discord and other-guild messages matching flags: a quieter, deeper blue Discord flag with a clearer Discord face, and the other guild's initial instead of `[Vale]`. Like Wynncraft's own guild flag, each flag sits at the window's edge with a bar in its colour down the message's wrapped lines and a reply's quote line, where an arrow rises from the flag to the quote.
- Keep guild chat's bar clear of Minecraft's grey system-message marker.
- Let gradient and holographic Discord role colours flow through sender names. Turn this off with `/odyssey config animatedRoleColors false`.

## 0.3.15

- Restore shared item previews in guild chat with Wynntils 4.2.17 and 4.2.18. Earlier supported versions still work.
- Forward the original guild chat text without previews when an item preview cannot be sent, instead of dropping the message.

## 0.3.14

- Build Odyssey with a patched Java 21 for CVE-2026-114938. This doesn't update the Java your game runs on: use Java 21.0.13.1, 25.0.5.1, 27.0.1.1, or a later update of your Java version. The setup guide lists builds and a temporary workaround.

## 0.3.13

- Change all four settings in game with `/odyssey config`, with tab completion and no restart.
- Turning off Discord rank overrides also applies to incoming bridge messages, not just native guild chat. Use `/odyssey config discordRankOverrides false` for native-style names and ranks.
- Turning automatic connection off and back on retries a previously rejected connection.

## 0.3.12

- Important update: update Odyssey and restart Minecraft to keep connecting to the updated backend. Your linked account is preserved.

## 0.3.11

- Show shared item tooltips in Discord at full size without the black area below and beside them, including long tooltips that Wynntils shrinks to fit a small game window.
- Copy shared item tooltip images out of the graphics card faster, so capturing a preview holds up the game a little less.

## 0.3.10

- Keep guild chat forwarding and rank formatting when nickname hovers use alternate possessive or username wording.
- Move bank, reward, resource, alliance and territory messages to the eco-log channel. Membership and rank messages stay in guild chat.
- Keep a permanent record of captured guild system messages.

## 0.3.9

- Keep guild rank badges when a chat mod reveals a player’s real name beside their nickname.

## 0.3.8

- Show guild actions in Discord as the player who made them, with their head and rank, including players using a nickname.
- Keep guild-wide actions, and actions whose player can't be confirmed, posted as the guild.
- Keep alliances, tributes and resource gifts posted as the guild unless the game shows which player made them.

## 0.3.7

- Ignore guild-style chat seen on other servers instead of sending it to Discord after you rejoin Wynncraft.
- Keep guild chat moving when an item preview is slow or fails to render.
- Drop unsent guild chat, including item previews still rendering, when you reconnect as a member of another guild.

## 0.3.6

- Forward scheduled guild tributes and resource gifts to Discord, including incoming gifts from allies.
- Show territory upgrade and bonus changes, bonus levels, and applied loadouts in Discord.

## 0.3.5

- Show guild joins, departures, kicks, invitations, rank changes, alliances, guild rewards and Everyone-tab guild bank transfers in Discord.

## 0.3.4

- Check for releases while Minecraft is running and show one Download prompt per version.
- Download updates only after you click Download or run `/odyssey update download`; install them when Minecraft closes.
- Keep checks quiet, with randomized intervals, failure backoff, and a saved opt-out.

## 0.3.3

- Connect automatically after linking your profile while playing Wynncraft, without needing `/odyssey reconnect`.
- Show one setup notice while waiting for the link, instead of a terminal connection error.

## 0.3.2

- Show online Alps and Vale members, their guilds and connected Odyssey versions with `/odyssey online` and Wayfinder's `/online`.

## 0.3.1

- Copy original Wynntils item codes from Discord previews.
- Match shared item embeds to their rarity colour, including crafted items.
- Fix release announcements failing to attach the mod.

## 0.3.0

- Show shared items in Discord with their in-game tooltip, colours, and item frame.
- Use Wynntils' decoder when installed; native hover items work without it.
- Keep chat readable when an item preview is unavailable.
- Keep linked guild ranks on item shares and WynnExtras bomb-share messages.

## 0.2.3

- Connect through any `*.wynncraft.com` address, including lobby and regional hosts.

## 0.2.2

- Keep settings and the release cache under `config/odyssey/`.
- Shorten the setup guide and move contributor details into separate documentation.
- Keep build defaults, tool versions, and development commands in Mise.

The old `config/odyssey.json` is no longer read. Set any custom preferences in
`config/odyssey/config.json`; automatic updates default to on.

## 0.2.1

- Fix a startup crash when Odyssey and Sequoia are installed together.
- Enable automatic updates by default; save explicit opt-outs across restarts.
- Build once in CI while retaining updater checks on Windows, Linux, and macOS.

If Odyssey cannot start, close Minecraft and replace its JAR manually.

## 0.2.0

- Java 21 support, matching Minecraft 1.21.11's usual launcher runtime.
- Background update checks with the usual Odyssey chat styling.
- Signed updates that install after Minecraft closes on Windows, Linux, and macOS.
- Opt-in automatic updates and a retained copy of the previous version.
- Update commands in the setup guide.
- Wayfinder release announcements with the changelog first, a version download link, and just the JAR attached.

Replace your old Odyssey JAR once to gain the updater. Automatic installation is
off by default; enable it with `/odyssey update auto on`.

## 0.1.0

After four months gathering dust in a closet, Odyssey is finally here.
A jolly little bridge for Alps and Vale, delivered with tremendous punctuality.

### Added

- Wynncraft guild chat bridged to Odyssey Discord.
- Automatic connection for linked Minecraft profiles.
- Discord messages in game, with guild rank styling.
- `/odyssey status` and `/odyssey reconnect` commands.

### Get started

Install `odyssey-mod.jar` and the dependencies below, link your Minecraft
profile with the Odyssey bot's `/link` command in Discord, then join Wynncraft.

The [setup guide](https://github.com/alps-vale/odyssey-mod/blob/main/README.md)
covers installation, commands, configuration, and manual updates.

Runtime: Minecraft 1.21.11, Java 25+, Fabric Loader 0.19.3+, Fabric API
0.141.6+1.21.11, and Fabric Language Kotlin 1.13.13+kotlin.2.4.10.

Updates are manual in this release.
