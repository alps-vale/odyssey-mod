# Using Odyssey

[Back to the README](../README.md).

## Install

You need Minecraft 1.21.11, Java 21+, Fabric Loader 0.19.3+, Fabric API 0.141.6+1.21.11, and Fabric Language Kotlin 1.13.13+kotlin.2.4.10.

Use a Java build with the CVE-2026-114938 fix: OpenJDK 21.0.13.1 or a later Java 21 update, 25.0.5.1 or a later Java 25 update, or 27.0.1.1 or a later Java 27 update. For Java 21, examples are Corretto 21.0.13.1.2, Zulu 21.54.201, and Oracle 21.0.13.1. Check the Java your Minecraft instance uses, which your launcher may choose separately from your system Java, by running that executable with `-version`. Fabric checks only the Java feature version, so it can't refuse an unpatched Java. If no patched build is available for your Java vendor yet, add `-XX:-UseBASE64Intrinsics` to your JVM arguments until you can update.

1. Download [odyssey-mod.jar](https://github.com/alps-vale/odyssey-mod/releases/latest/download/odyssey-mod.jar).
2. Put it and the required Fabric mods in your instance's `mods` folder. Keep only one Odyssey JAR installed.
3. Link your Minecraft profile with Wayfinder's `/link` command in Discord. You need an eligible Alps or Vale guild role.
4. Join Wynncraft through any `*.wynncraft.com` address, like `play.wynncraft.com` or `lobby.wynncraft.com`.

Odyssey connects on its own after that, and you just send messages through normal guild chat. If you link while already playing, Odyssey notices and connects without a relog.

If you leave, switch guilds or get kicked, Odyssey clears queued messages and pauses the bridge. It skips chat and guild events while paused. When you join Alps or Vale, Odyssey checks your membership automatically. This can take a few minutes.

## Commands

In Minecraft:

- `/odyssey status` shows the connection and your linked identity.
- `/odyssey online [page]` shows online Alps and Vale members, their guilds, and connected Odyssey versions.
- `/odyssey reconnect` retries the connection immediately.
- `/odyssey update` shows update status. `/odyssey update check` checks for a new release, and `/odyssey update download` downloads it for installation when Minecraft closes.
- `/odyssey update auto off` asks before downloading. Use `/odyssey update auto on` to resume automatic downloads.
- `/odyssey update checks on` or `off` turns automatic update checks on or off.
- `/odyssey config` lists settings. `/odyssey config <setting>` shows a value, and `/odyssey config <setting> <true|false>` changes it. Tab completes both the setting names and values.

If the bridge stays disconnected, check your linked profile and guild role, then run `/odyssey reconnect`.

Wayfinder also has a `/online` command in Discord that shows the same report privately. Wynncraft status refreshes every two minutes; Odyssey connections are live. So "not connected" doesn't mean someone has no mod installed.

## Discord messages and replies

Messages from Discord start with a small dark blue flag carrying Discord's face, where guild chat shows its own flag. Messages from the other guild start with a dark flag carrying that guild's initial, like `V` for Vale. As in guild chat, a long message's wrapped lines have a bar in its flag's colour. Hover over the sender, or over a guild flag, to see where it came from. Click a Discord sender to open that exact message on Discord. Minecraft's own chat settings apply: with **Web Links** off nothing opens, and with **Prompt on Links** on you confirm the address first.

When someone uses Discord's Reply, the message takes two lines. The first quotes what they answered, with an arrow from the reply's flag: the original author, with a Minecraft head if it was said in game or Discord's face if it was said on Discord, and the start of the original message. The second is the reply itself. This still makes sense after the original has scrolled away. Clicking the quote opens the original on Discord, which for an in-game message is the bridge's copy of it. Hover over the quote to read more of the original. If the original was deleted or never reached game chat, the quote line says so and shows nothing from it.

Sender names in a Discord gradient or holographic role colour slowly flow through that role's colours, and so do their rank badges, in step with the name. Solid colours stay still. Turn the motion off with `/odyssey config animatedRoleColors false`; names and badges keep the same colours, without moving.

## Shared items

Items shared in guild chat show up in Discord as embeds with the in-game tooltip. Native hover items work on their own. For a Wynntils share, someone receiving the in-game message needs Wynntils installed to provide a preview, and new-stat support follows their Wynntils version. If a preview can't be rendered, the message still arrives with a readable item label. Only the tooltip gets captured and rendered, never your screen.

## Guild events

These events also appear in Discord:

- Guild joins, departures, kicks and invitations, and rank changes
- Alliances, guild rewards, scheduled tributes, and resource gifts
- Deposits and withdrawals in the guild bank's Everyone tab (High Ranked transfers are not relayed)
- Territory upgrade, bonus and loadout changes

When the player can be confirmed, including through a nickname, the action posts as that player with their rank and head. Otherwise it posts as `[Alps] Guild` or `[Vale] Guild`. Alliances, tributes and resource gifts stay with the guild unless the game shows which player made them. Names appear as shown in game, including nicknames. Events aren't repeated in game chat, and Wynntils isn't required for any of this.

## Updates

Starting with 0.3.18, Odyssey checks for stable releases at startup and about every 30 minutes while you play. It downloads compatible updates in the background by default. You'll see a single message when one is ready. Keep playing as long as you like. The update installs when you quit Minecraft completely. Rejoining a server leaves the game running.

Next time you play, click **What's new** to read the release notes for your installed version.

- Click **Ask first** or use `/odyssey update auto off` to cancel an automatic update before quitting. Future releases get a **Download** button instead.
- Use `/odyssey update checks off` to stop background checks and cancel any automatic update. Turn checks back on with `/odyssey update checks on`. Odyssey remembers your download preference separately.
- You can always check and download manually. Updates you explicitly requested still install when you quit.

Checks fetch only public release metadata, without account identifiers, and back off if the release host is unavailable. Updates work on Windows, Linux, and macOS, and Odyssey verifies the release signature, JAR, and required dependencies before replacing the installed mod.

If an update fails, run `/odyssey update download` to retry. To roll back, close Minecraft and copy `mods/.odyssey-update/previous.jar` over the installed Odyssey JAR. On versions with rollback detection, automatic installation pauses until you request a download. If Minecraft can't start at all, close it and replace the Odyssey JAR manually.

## Settings

Use `/odyssey config` to change settings while playing. Changes take effect immediately and are saved in `config/odyssey/config.json`. For example, `/odyssey config bridgeVisible false` hides incoming bridge messages without disconnecting. `/odyssey config autoConnect false` disconnects the bridge and discards queued observations; setting it to `true` reconnects while on Wynncraft.

The six keys are `autoConnect`, `bridgeVisible`, `discordRankOverrides`, `checkUpdates`, `autoUpdate`, and `animatedRoleColors`, all defaulting to `true`. Close Minecraft before editing the file by hand. If a change cannot be saved, it still applies for the current session and the command reports the save failure. Running it again retries the save.

Setting `discordRankOverrides` to `false` keeps native Wynncraft styling in guild chat and removes custom Discord ranks and name gradients from incoming bridge messages. Bridge messages keep their source marker and use the Wynncraft rank when one is available; otherwise no rank is shown. This only changes your in-game display, not messages posted to Discord. The `updates/` subfolder is the release cache.
