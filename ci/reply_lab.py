#!/usr/bin/env python3
"""Drive a fully local guild-chat bridge with a real Minecraft client, for visual review.

Nothing here talks to Wynncraft, Discord, Mojang or the production bridge:

* `server` runs Mojang's vanilla 1.21.11 server on 127.0.0.1 as a stand-in for Wynncraft. The
  `replyLab` client reaches it as play.wynncraft.com through a JVM-only hosts file.
* The bridge is the backend's dev-only lab (`cargo run --example reply_lab` in the backend
  repository): real ingest, webhook delivery and WebSocket code, with mocked Discord, Wynncraft
  and Mojang endpoints.
* `guild` sends a Wynncraft-format guild line over RCON, which the client's Odyssey mod observes
  and the bridge relays to the mocked Discord webhook. `discord` simulates a Discord member,
  optionally using Discord's Reply on a relayed post or on another Discord message.

Usage (each in its own terminal, after `mise run build`):
  ODYSSEY_DESIGNS=/path/to/odyssey-designs python ci/reply_lab.py prepare
  python ci/reply_lab.py server
  (backend repo) DATABASE_URL=... cargo run --example reply_lab
  mise run reply-lab-client
  python ci/reply_lab.py scene
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import socket
import struct
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LAB = ROOT / "build" / "reply-lab"
SERVER = LAB / "server"
CLIENT = LAB / "client"
STATE = LAB / "state.json"
BRIDGE = "http://127.0.0.1:47820"
SERVER_PORT = 25599
RCON_PORT = 25598
RCON_PASSWORD = "reply-lab-only"
PACK = "wynncraft-standin"

# Fictional Discord members seeded by the backend lab.
DISCORD = {
    "Wren": "900000000000000101",
    "Kestrel": "900000000000000102",
    "Brannoc": "900000000000000103",
    "Ysolde": "900000000000000104",
    "Thessaly": "900000000000000105",
    "Pip": "900000000000000106",
}

# Wynncraft's guild-chat header as captured in src/test/resources/chat/guild_ordinary.json:
# a channel tab, then a rank badge whose black label Odyssey replaces with its rank pill.
GUILD_TAB = "\U000CFFFC\U000CFFFF\U000CFFFE"
RANK_BADGE = (
    "\U000CFFFF\U000CFFFF\U000CFFFF\U000CFFFF\U000CFFFF\U000CFFFF"
    "\U000CFFFF\U000CFFFF\U000CFFFF\U000CFFFF\U000CFFFF\U000CFFC4"
)
RANK_LABEL = "\U000D0002"

# Wynncraft wraps guild lines itself (src/test/resources/chat/guild_multiline.json): each
# continuation starts with its own aqua bar, so vanilla never wraps them and never shows its grey
# system-message bar beside them. Those captures put the width between 254 and 264 pixels of
# "name: message".
GUILD_CONTINUATION_BAR = "\ue001"
GUILD_CONTINUATION = "\U000CFFFC" + GUILD_CONTINUATION_BAR + "\U000D0006"
GUILD_WRAP_WIDTH = 256
# Advances in Minecraft's default font; anything not listed is 6.
GLYPH_WIDTHS = {**dict.fromkeys("!,.:;i|'", 2), **dict.fromkeys("l`", 3), **dict.fromkeys(" It[]", 4),
                **dict.fromkeys('"()*<>fk{}', 5), **dict.fromkeys("@~", 7)}


def prepare() -> None:
    designs = Path(os.environ.get("ODYSSEY_DESIGNS", ""))
    if not (designs / "font" / "chat" / "prefix.png").is_file():
        sys.exit("Set ODYSSEY_DESIGNS to an odyssey-designs checkout (its font/ holds Wynncraft's chat glyphs)")
    SERVER.mkdir(parents=True, exist_ok=True)
    (SERVER / "eula.txt").write_text("eula=true\n")
    (SERVER / "server.properties").write_text("\n".join([
        "server-ip=127.0.0.1",
        f"server-port={SERVER_PORT}",
        "online-mode=false",
        "enable-rcon=true",
        f"rcon.port={RCON_PORT}",
        f"rcon.password={RCON_PASSWORD}",
        "level-type=minecraft\\:flat",
        "gamemode=creative",
        "difficulty=peaceful",
        "spawn-protection=0",
        "spawn-monsters=false",
        "generate-structures=false",
        "view-distance=4",
        "simulation-distance=4",
        "motd=Odyssey reply lab (local stand-in for Wynncraft)",
        "",
    ]))
    (CLIENT / "config" / "odyssey").mkdir(parents=True, exist_ok=True)
    (CLIENT / "config" / "odyssey" / "config.json").write_text(json.dumps({
        "autoConnect": True, "bridgeVisible": True, "discordRankOverrides": True, "checkUpdates": False,
    }, indent=2))
    options = CLIENT / "options.txt"
    settings = {
        "resourcePacks": f'["vanilla","fabric","file/{PACK}"]',
        "guiScale": "2", "fullscreen": "false", "narrator": "0", "onboardAccessibility": "false",
        "tutorialStep": "none", "skipMultiplayerWarning": "true", "joinedFirstServer": "true",
        "pauseOnLostFocus": "false", "renderDistance": "4", "maxFps": "60", "soundCategory_master": "0.0",
        "chatOpacity": "1.0", "textBackgroundOpacity": "0.5", "chatScale": "1.0", "chatWidth": "1.0",
    }
    existing = {}
    if options.exists():
        existing = dict(line.split(":", 1) for line in options.read_text().splitlines() if ":" in line)
    existing.update(settings)
    options.write_text("".join(f"{key}:{value}\n" for key, value in existing.items()))
    build_standin_pack(designs / "font")
    print(f"Prepared {LAB}")


def build_standin_pack(fonts: Path) -> None:
    """Wynncraft's live pack is only served in game; assemble the chat glyphs Odyssey relies on."""
    pack = CLIENT / "resourcepacks" / PACK
    shutil.rmtree(pack, ignore_errors=True)
    textures = pack / "assets" / "minecraft" / "textures" / "font" / "chat"
    textures.mkdir(parents=True)
    for name in ("banner.png", "banner_start.png", "banner_end.png", "five.png"):
        shutil.copy(fonts / "chat" / name, textures / name)
    (pack / "pack.mcmeta").write_text(json.dumps({"pack": {
        "description": "Local stand-in for Wynncraft chat glyphs (reply lab only)",
        "min_format": 75, "max_format": 75,
    }}))
    deprecated = json.loads((fonts / "deprecated.json").read_text())
    keep = {"font/chat/banner.png", "font/chat/banner_start.png", "font/chat/banner_end.png", "font/chat/five.png"}
    providers = [p for p in deprecated["providers"] if p.get("file") in keep]
    # Only the pill's own spacing; the sheet also remaps unrelated characters such as U+00C0.
    providers.insert(0, {"type": "space", "advances": {
        char: advance for char, advance in next(p for p in deprecated["providers"] if p["type"] == "space")["advances"].items()
        if char in "⁤"}})
    providers += [p for p in json.loads((fonts / "space.json").read_text())["providers"] if p["type"] == "space"]
    # Today's guild channel tab is a 4px bar at the window's edge, and its run advances text to
    # column 11. Its continuation lines start with the same bar. (Odyssey's bridged lines draw it
    # too, with their flag just inside it.)
    subprocess.run(["magick", "-size", "9x9", "xc:none", "-fill", "white", "-draw", "rectangle 0,0 3,8",
                    "-define", "png:color-type=6", str(textures / "guild_tab.png")], check=True)
    for char in ("", GUILD_CONTINUATION_BAR):
        providers.append({"type": "bitmap", "file": "minecraft:font/chat/guild_tab.png", "ascent": 8, "height": 9,
                          "chars": [char]})
    providers[0]["advances"][""] = 9
    font = pack / "assets" / "minecraft" / "font"
    font.mkdir(parents=True)
    (font / "default.json").write_text(json.dumps({"providers": providers}, ensure_ascii=True))


def server() -> None:
    jar = Path(os.environ.get(
        "MINECRAFT_SERVER_JAR", Path.home() / ".gradle/caches/fabric-loom/1.21.11/minecraft-server.jar"))
    java = shutil.which("java") or sys.exit("java is not on PATH; run through `mise exec --`")
    os.chdir(SERVER)
    os.execv(java, [java, "-Xmx2G", "-jar", str(jar), "nogui"])


def rcon(command: str) -> str:
    def packet(request_id: int, kind: int, body: str) -> bytes:
        payload = struct.pack("<ii", request_id, kind) + body.encode() + b"\0\0"
        return struct.pack("<i", len(payload)) + payload

    def read(sock: socket.socket) -> tuple[int, str]:
        size = struct.unpack("<i", sock.recv(4))[0]
        data = b""
        while len(data) < size:
            data += sock.recv(size - len(data))
        request_id, _ = struct.unpack("<ii", data[:8])
        return request_id, data[8:-2].decode()

    with socket.create_connection(("127.0.0.1", RCON_PORT), timeout=5) as sock:
        sock.sendall(packet(1, 3, RCON_PASSWORD))
        if read(sock)[0] == -1:
            sys.exit("RCON authentication failed")
        sock.sendall(packet(2, 2, command))
        return read(sock)[1]


def snbt(value: object) -> str:
    """JSON-shaped SNBT with every non-ASCII character escaped, so RCON stays ASCII."""
    def escape(text: str) -> str:
        out = []
        for char in text:
            code = ord(char)
            if char in '"\\':
                out.append("\\" + char)
            elif 0x20 <= code < 0x7F:
                out.append(char)
            elif code <= 0xFFFF:
                out.append(f"\\u{code:04x}")
            else:
                out.append(f"\\U{code:08x}")
        return '"' + "".join(out) + '"'

    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, dict):
        return "{" + ",".join(f"{escape(k)}:{snbt(v)}" for k, v in value.items()) + "}"
    if isinstance(value, list):
        return "[" + ",".join(snbt(v) for v in value) + "]"
    return escape(str(value))


def guild(author: str, text: str, nickname: str | None = None) -> None:
    name: dict = {"text": f"{author}:", "color": "#00aaaa"}
    if nickname:
        # Wynncraft shows a nickname in italics with the real name on hover.
        name = {"text": "", "color": "#00aaaa", "extra": [
            {"text": nickname, "italic": True,
             "hover_event": {"action": "show_text", "value": {"text": f"{nickname}'s real name is {author}"}}},
            {"text": ":"},
        ]}
    first, *rest = wynn_wrap(f"{nickname or author}:", text)
    message: dict = {"text": f" {first}"}
    if rest:
        message["extra"] = []
        for continued in rest:
            message["extra"] += [
                {"text": "\n", "extra": [{"text": "", "color": "#55ffff", "extra": [
                    {"text": GUILD_CONTINUATION}, {"text": " "}]}]},
                {"text": continued},
            ]
    line = {"text": "", "color": "#55ffff", "extra": [
        {"text": GUILD_TAB},
        {"text": " "},
        {"text": RANK_BADGE, "extra": [{"text": RANK_LABEL, "color": "#000000"}]},
        {"text": " "},
        name,
        message,
    ]}
    print(rcon(f"tellraw @a {snbt(line)}") or f"[guild] {nickname or author}: {text}")


def wynn_wrap(name: str, text: str) -> list[str]:
    """Split a guild message by whole words where Wynncraft would."""
    width = lambda part: sum(GLYPH_WIDTHS.get(char, 6) for char in part)
    lines, used = [""], width(name)
    for word in text.split(" "):
        if lines[-1] and used + width(" " + word) > GUILD_WRAP_WIDTH:
            lines.append(word)
            used = width(word)
        else:
            used += width(" " + word) if lines[-1] else width(word)
            lines[-1] += (" " if lines[-1] else "") + word
    return lines


def bridge(method: str, path: str, body: dict | None = None) -> object:
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(f"{BRIDGE}{path}", data=data, method=method,
                                     headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.loads(response.read() or b"null")


def load_state() -> dict:
    return json.loads(STATE.read_text()) if STATE.exists() else {}


def webhook_posts(player: str, content: str | None = None) -> list[dict]:
    # The webhook posts as "[Alps] [Warden] Brannoc": a display name, not the player.
    return [p for p in bridge("GET", "/lab/webhook/posts")
            if p["username"].split(" ")[-1] == player and (content is None or p["content"] == content)]


def relayed_post(player: str, content: str | None = None, after: int = 0, timeout: float = 20) -> str:
    """The Discord message id of the bridge's webhook post of `player`'s line.

    `after` is how many matching posts existed before the line was sent, so a repeated line is
    never answered with an older post of the same text.
    """
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        posts = webhook_posts(player, content)
        if len(posts) > after:
            return posts[-1]["message_id"]
        time.sleep(0.5)
    sys.exit(f"No new relayed webhook post from {player}; is the client connected to the lab bridge?")


def discord(author: str, text: str, reply_to_player: str | None = None,
            reply_to_discord: str | None = None, reply_to_post: str | None = None) -> dict:
    state = load_state()
    target = reply_to_post
    if reply_to_player:
        target = relayed_post(reply_to_player)  # the latest post, already relayed
    elif reply_to_discord:
        target = state.get("discord", {}).get(reply_to_discord) or sys.exit(f"No Discord message from {reply_to_discord} yet")
    result = bridge("POST", "/lab/discord/messages",
                    {"author_id": DISCORD[author], "content": text, "reply_to_message_id": target})
    state.setdefault("discord", {})[author] = result["message_id"]
    STATE.write_text(json.dumps(state))
    print(f"[discord] {author} ({result['message_id']}): {text} -> {json.dumps(result.get('reply'))}")
    return result


def vale(author: str, text: str) -> None:
    bridge("POST", "/lab/vale/observe", {"author": author, "content": text})
    print(f"[vale] {author}: {text}")


def scene() -> None:
    """A reply to an in-game line that has scrolled out of view, then a Discord-to-Discord reply.

    Senders cover each role style: Navigator and Warden are gradients, Kestrel's Luminary is
    Discord's holographic style, and Ysolde's Envoy is solid.
    """
    STATE.unlink(missing_ok=True)
    raid = "anyone up for a raid at 9? we still need a healer"
    earlier = len(webhook_posts("Brannoc", raid))
    guild("Brannoc", raid)
    # What Wren's Discord Reply points at: the bridge's webhook copy of exactly this line.
    raid_post = relayed_post("Brannoc", raid, after=earlier)
    print(f"[lab] Brannoc's line was posted to Discord as {raid_post}")
    for say in (
        lambda: guild("Ysolde", "omw, just restocking pots first", nickname="Stormwarden"),
        lambda: discord("Kestrel", "gg on the war earlier btw"),
        lambda: vale("Thessaly", "vale is short a tank tonight too"),
        lambda: guild("Ysolde", "does anyone have a spare corkian amplifier?", nickname="Stormwarden"),
        lambda: discord("Ysolde", "amps are in the guild bank, top row"),
        lambda: guild("Brannoc", "thanks, grabbing them"),
        lambda: vale("Thessaly", "gl on the raid alps"),
        lambda: discord("Kestrel", "anyone know when the next war is?"),
    ):
        say()
        time.sleep(1.0)
    discord("Wren", "I can heal! ping me when you're at the portal", reply_to_post=raid_post)
    time.sleep(1.0)
    discord("Kestrel", "count me in too, bringing snacks", reply_to_discord="Wren")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("prepare")
    commands.add_parser("server")
    commands.add_parser("scene")
    say = commands.add_parser("guild")
    say.add_argument("author")
    say.add_argument("text")
    say.add_argument("--nickname")
    other = commands.add_parser("vale")
    other.add_argument("author")
    other.add_argument("text")
    post = commands.add_parser("discord")
    post.add_argument("author", choices=sorted(DISCORD))
    post.add_argument("text")
    post.add_argument("--reply-to-player")
    post.add_argument("--reply-to-discord", choices=sorted(DISCORD))
    args = parser.parse_args()
    if args.command == "prepare":
        prepare()
    elif args.command == "server":
        server()
    elif args.command == "scene":
        scene()
    elif args.command == "guild":
        guild(args.author, args.text, args.nickname)
    elif args.command == "vale":
        vale(args.author, args.text)
    elif args.command == "discord":
        discord(args.author, args.text, args.reply_to_player, args.reply_to_discord)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
