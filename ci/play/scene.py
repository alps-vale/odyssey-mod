from __future__ import annotations

import json
import math
import re
import shlex
import shutil
import socket
import struct
import sys
import time
import unicodedata
from collections import Counter
from datetime import datetime
from pathlib import Path

import parts
from parts import client, lab, link

HELP = """steps, one per line in a scene, or one at a time as `mise run play STEP ...`:
  say PLAYER TEXT [nick=NAME] [item=NAME]     a guild chat line in the game
  event TEXT                                  a guild event line, such as "Brannoc has left the guild"
  system TEXT [color=COLOR]                   any other server line
  observe PLAYER TEXT                         a protocol-only client reports its own guild line
  discord MEMBER TEXT [reply=TEXT]            a Discord message, or a reply to the post holding TEXT
  type TEXT                                   type in chat and press Enter; "/g TEXT" speaks in guild chat
  key KEY                                     such as t, escape, f3+d, ctrl+a
  click X Y [button=1]  hover X Y  scroll X Y AMOUNT      in screenshot pixels
  open chat|inventory|pause|options|none
  link cut|down|up|silent                     drop once, stay down, come back, or go quiet without closing
  link slow MS   link refuse CODE [TIMES]     delay every packet, or answer the next sign-ins with a close code
  fault discord|mojang|wynncraft [status=N] [delay=MS] [times=N]      times=0 clears it
  pictures MS                                 delay every item picture
  move PLAYER alps|vale|none [refresh=no]     change the player's guild in the Wynncraft API
  game leave|join   resources   shot NAME
  wait connected|world|refused|screen NAME|log TEXT [in=SECONDS]
  expect game|discord|log TEXT [in=SECONDS]   seen within SECONDS (5) of the last action
  refuse game|discord|log TEXT [in=SECONDS]   still not seen by then
  repeat N STEP                               with {n}, or {n:02}, in the step
`expect` needs a line for every time the scene sent TEXT, and `refuse` counts from the last time it did
client steps take as=alt to use the second client"""

DISCORD = {
    "Wren": "900000000000000101", "Kestrel": "900000000000000102", "Brannoc": "900000000000000103",
    "Ysolde": "900000000000000104", "Thessaly": "900000000000000105", "Pip": "900000000000000106",
}
SCENES = Path(__file__).with_name("scenes")
KEPT_RUNS = 50
MODIFIERS = {"shift": 1, "ctrl": 2, "alt": 4}
STEPS = {}

GUILD_TAB = "\U000CFFFC\ue006\U000CFFFF\ue002\U000CFFFE"
GUILD_BAR = "\U000CFFFC\ue001\U000D0006"
MARKER = {"font": "minecraft:chat/prefix"}
GUILD_WRAP_WIDTH = 256
GLYPH_WIDTHS = {**dict.fromkeys("!,.:;i|'", 2), **dict.fromkeys("l`", 3), **dict.fromkeys(" It[]", 4),
                **dict.fromkeys('"()*<>fk{}', 5), **dict.fromkeys("@~", 7)}


class Failure(Exception):
    pass


BROKEN = (Failure, OSError, RuntimeError, TypeError, ValueError, KeyError)


def rcon(command: str) -> str:
    def packet(kind: int, body: bytes) -> bytes:
        payload = struct.pack("<ii", 1, kind) + body + b"\0\0"
        return struct.pack("<i", len(payload)) + payload

    def read(stream) -> tuple[int, str]:
        data = stream.read(struct.unpack("<i", stream.read(4))[0])
        return struct.unpack("<i", data[:4])[0], data[8:-2].decode()

    with socket.create_connection(("127.0.0.1", parts.RCON), timeout=10) as sock, sock.makefile("rb") as stream:
        sock.sendall(packet(3, parts.RCON_PASSWORD.encode()))
        read(stream)
        sock.sendall(packet(2, command.encode()))
        return read(stream)[1]


def tell(component: dict) -> None:
    command = f"tellraw @a {json.dumps(component, ensure_ascii=False, separators=(',', ':'))}"
    if len(command.encode()) > 1400:
        raise Failure("the line is too long for RCON")
    if reply := rcon(command):
        raise Failure(reply)


def rank_badge(rank: str) -> dict:
    letters = [ord(letter) - ord("a") for letter in rank]
    text = "\ue060" + "".join(f"\U000CFFFF{chr(0xE030 + letter)}" for letter in letters) + "\U000CFFFF\ue062"
    shadow = "".join(chr(0xE000 + letter) for letter in letters) + "\U000D0002"
    return {"text": text + chr(0xD0000 - 6 * len(letters)), "font": "minecraft:banner/pill", "shadow_color": 0,
            "extra": [{"text": shadow, "color": "#000000"}]}


def wrap(name: str, text: str) -> list[str]:
    def width(part: str) -> int:
        return sum(GLYPH_WIDTHS.get(char, 6) for char in part)

    lines, used = [""], width(name)
    for word in text.split(" "):
        if lines[-1] and used + width(" " + word) > GUILD_WRAP_WIDTH:
            lines.append(word)
            used = width(word)
        else:
            used += width(" " + word) if lines[-1] else width(word)
            lines[-1] += (" " if lines[-1] else "") + word
    return lines


def readable(text: str) -> str:
    text = "".join(" " if unicodedata.category(char) in ("Cf", "Cn", "Co") else char for char in text)
    return re.sub(r"\s+", " ", text).strip()


class Stage:
    def __init__(self, folder: Path | None = None) -> None:
        self.folder = folder
        self.began = time.time()
        self.started = self.acted = self.linked = self.began
        self.clients = parts.clients()
        self.seen = {name: client(name, "state")["entries"] for name in self.clients}
        self.posts = len(lab("GET", "/lab/webhook/posts"))
        self.logs = {part: parts.log_path(part).stat().st_size for part in self.log_parts()}
        self.lines: list[tuple[float, str, str]] = []
        self.spoken: list[tuple[str, str]] = []
        self.sent: list[tuple[float, tuple[str, ...]]] = []
        self.met: Counter = Counter()

    def log_parts(self) -> list[str]:
        return ["backend", *(f"client-{name}" for name in self.clients)]

    def poll(self) -> None:
        self.poll_game()
        self.poll_discord()
        self.poll_logs()

    def poll_game(self) -> None:
        for name in self.clients:
            entries = client(name, "entries", since=self.seen[name])["entries"]
            self.seen[name] += len(entries)
            for entry in entries:
                text = readable(entry["text"])
                self.lines.append((entry["at"] / 1000, f"{entry['kind']}:{name}", text))
                if entry["kind"] == "sent":
                    self.spoken.append((parts.CLIENTS[name][0], text))

    def poll_discord(self) -> None:
        posts = lab("GET", "/lab/webhook/posts")[self.posts:]
        self.posts += len(posts)
        for post in posts:
            pictures = sum("image" in embed for embed in post["payload"].get("embeds") or [])
            text = f"{post['username']}: {post['content']}" + (f" [{pictures} picture]" if pictures else "")
            self.lines.append((datetime.fromisoformat(post["timestamp"]).timestamp(), "discord", text))

    def poll_logs(self) -> None:
        for part in self.log_parts():
            with parts.log_path(part).open("rb") as log:
                log.seek(self.logs[part])
                data = log.read()
            data = data[:data.rfind(b"\n") + 1]
            self.logs[part] += len(data)
            for line in data.decode(errors="replace").splitlines():
                self.lines.append((time.time(), f"log:{part}", line))

    def sends(self, *lines: str) -> None:
        self.sent.append((math.floor(self.started * 1000) / 1000, lines))

    def matches(self, source: str, text: str, name: str | None = None) -> list[float]:
        prefixes = {"game": f"game:{name or self.clients[0]}", "discord": "discord", "log": "log:"}
        if source not in prefixes:
            raise Failure(f"no source {source}; there are {', '.join(prefixes)}")
        return sorted(at for at, origin, line in self.lines if origin.startswith(prefixes[source]) and text in line)

    def sendings(self, text: str) -> list[float]:
        return [at for at, lines in self.sent if any(text in line for line in lines)]

    def fresh_match(self, source: str, text: str, name: str | None = None) -> float | None:
        sendings = self.sendings(text)
        needed = len(sendings) or self.met[source, text, name] + 1
        since = sendings[-1] if sendings else 0
        return next((at for at in self.matches(source, text, name)[needed - 1:] if at >= since), None)

    def unwanted_match(self, source: str, text: str, name: str | None = None) -> float | None:
        since = max(self.sendings(text), default=0)
        return next((at for at in self.matches(source, text, name) if at >= since), None)

    def until(self, check, seconds: float, since: float | None = None):
        deadline = (time.time() if since is None else since) + seconds
        while True:
            self.poll()
            result = check()
            if result or time.time() >= deadline:
                return result
            time.sleep(0.05)

    def write(self) -> None:
        def clock(at: float) -> str:
            return f"{at - self.began:7.2f}"

        lines = sorted(self.lines, key=lambda line: line[0])
        chat = [f"{clock(at)}  {origin:<11} {text}" for at, origin, text in lines if not origin.startswith("log:")]
        logs = [f"{clock(at)}  {origin[4:]:<13} {text}" for at, origin, text in lines if origin.startswith("log:")
                and re.search(r"Odyssey Mod\]| WARN | ERROR |/WARN|/ERROR|reply_lab", text)]
        (self.folder / "transcript.txt").write_text("\n".join(chat) + "\n")
        (self.folder / "log.txt").write_text("\n".join(logs) + "\n")


def step(action: bool = True):
    def register(function):
        STEPS[function.__name__.rstrip("_")] = (function, action)
        return function
    return register


def chosen(stage: Stage, options: dict) -> str:
    name = options.get("as", stage.clients[0])
    if name not in stage.clients:
        raise Failure(f"no client {name} is running; use `play up --as {name}`")
    return name


@step()
def say(stage: Stage, player: str, text: str, **options: str) -> None:
    line = f"{text} [{options['item']}]" if "item" in options else text
    stage.sends(*(f"{speaker}: {line}" for speaker in (player, options.get("nick", player))))
    name = {"text": f"{player}:", "color": "#00aaaa", "insertion": player}
    if nick := options.get("nick"):
        hover = {"action": "show_text", "value": {"text": f"{nick}'s real name is {player}"}}
        name = {"text": "", "color": "#00aaaa",
                "extra": [{"text": nick, "italic": True, "hover_event": hover}, {"text": ":"}]}
    first, *rest = wrap(f"{nick or player}:", text)
    body: list[dict] = [{"text": f" {first}"}]
    for line in rest:
        bar = {"text": "", "color": "#55ffff", "extra": [{"text": GUILD_BAR, **MARKER}, {"text": " "}]}
        body += [{"text": "\n", "extra": [bar]}, {"text": line}]
    if item := options.get("item"):
        shown = {"text": item, "color": "#ff55ff", "italic": False}
        components = {"minecraft:custom_name": shown,
                      "minecraft:lore": [{"text": f"Line {n} of {item}", "color": "#aaaaaa"} for n in range(1, 5)]}
        body += [{"text": " "}, {"text": f"[{item}]", "color": "#ff55ff", "hover_event": {
            "action": "show_item", "id": "minecraft:diamond_sword", "count": 1, "components": components}}]
    tell({"text": "", "color": "#55ffff", "extra": [
        {"text": GUILD_TAB, **MARKER}, {"text": " "}, rank_badge("captain"), {"text": " "}, name, *body]})


@step()
def event(stage: Stage, text: str) -> None:
    stage.sends(text)
    tell({"text": "", "color": "#55ffff", "extra": [{"text": GUILD_TAB, **MARKER}, {"text": f" {text}"}]})


@step()
def system(stage: Stage, text: str, color: str = "white") -> None:
    stage.sends(text)
    tell({"text": text, "color": color})


@step()
def observe(stage: Stage, player: str, text: str) -> None:
    guild = next((each["guild"] for each in lab("GET", "/lab")["players"] if each["name"] == player), None)
    if guild is None:
        raise Failure(f"{player} is in neither Alps nor Vale")
    stage.sends(f"{player}: {text}")
    lab("POST", f"/lab/{guild.lower()}/observe", {"author": player, "content": text})


@step()
def discord(stage: Stage, member: str, text: str, reply: str | None = None) -> None:
    sent_path = parts.STATE / "discord.json"
    sent = json.loads(sent_path.read_text()) if sent_path.exists() else {}
    target = None
    if reply:
        def find() -> str | None:
            known = [(post["message_id"], post["content"]) for post in lab("GET", "/lab/webhook/posts")]
            return next((key for key, value in reversed([*sent.items(), *known]) if reply in value), None)

        target = stage.until(find, 10)
        if target is None:
            raise Failure(f"no Discord post holds {reply!r}")
    if member not in DISCORD:
        raise Failure(f"no Discord member {member}; there are {', '.join(DISCORD)}")
    stage.sends(f"{member}: {text}")
    result = lab("POST", "/lab/discord/messages",
                 {"author_id": DISCORD[member], "content": text, "reply_to_message_id": target})
    sent[result["message_id"]] = text
    sent_path.write_text(json.dumps(sent))


@step()
def type_(stage: Stage, text: str, **options: str) -> None:
    name = chosen(stage, options)
    if client(name, "state")["screen"] != "ChatScreen":
        press(name, "t")
        if not stage.until(lambda: client(name, "state")["screen"] == "ChatScreen", 5):
            raise Failure("chat did not open")
    client(name, "text", text=text)
    press(name, "enter")
    stage.poll()
    while stage.spoken:
        say(stage, *stage.spoken.pop(0))


def press(name: str, keys: str) -> None:
    held = keys.split("+")
    client(name, "key", keys=[each for each in held if each not in MODIFIERS],
           modifiers=sum(MODIFIERS.get(each, 0) for each in held))


@step()
def key(stage: Stage, keys: str, **options: str) -> None:
    press(chosen(stage, options), keys)


@step()
def click(stage: Stage, x: str, y: str, button: str = "0", **options: str) -> None:
    client(chosen(stage, options), "mouse", x=float(x), y=float(y), button=int(button))


@step()
def hover(stage: Stage, x: str, y: str, **options: str) -> None:
    client(chosen(stage, options), "mouse", x=float(x), y=float(y))


@step()
def scroll(stage: Stage, x: str, y: str, amount: str, **options: str) -> None:
    client(chosen(stage, options), "mouse", x=float(x), y=float(y), scroll=float(amount))


@step()
def open_(stage: Stage, screen: str, **options: str) -> None:
    client(chosen(stage, options), "open", screen=screen)


@step()
def link_(stage: Stage, action: str, value: str = "0", times: str = "1") -> None:
    stage.linked = time.time()
    if action not in ("cut", "down", "up", "silent", "slow", "refuse"):
        raise Failure(f"link cannot {action}")
    link(action, ms=int(value), code=int(value), times=int(times))


@step()
def fault(stage: Stage, service: str, status: str | None = None, delay: str = "0", times: str | None = None) -> None:
    lab("POST", f"/lab/faults/{service}", {"status": status and int(status), "delay_ms": int(delay),
                                          "times": times and int(times)})


@step()
def pictures(stage: Stage, milliseconds: str, **options: str) -> None:
    client(chosen(stage, options), "pictures", delay_ms=int(milliseconds))


@step()
def move(stage: Stage, player: str, guild: str, refresh: str = "yes") -> None:
    lab("POST", f"/lab/players/{player}/guild", {"guild": None if guild == "none" else guild})
    if refresh == "yes":
        lab("POST", "/lab/roster/refresh")


@step()
def game(stage: Stage, action: str, **options: str) -> None:
    name = chosen(stage, options)
    stage.linked = time.time()
    if action == "leave":
        rcon(f"kick {parts.CLIENTS[name][0]}")
    elif action == "join":
        client(name, "join")
    else:
        raise Failure(f"game cannot {action}")


@step()
def resources(stage: Stage, **options: str) -> None:
    client(chosen(stage, options), "resources")


@step(action=False)
def shot(stage: Stage, name: str, **options: str) -> None:
    path = stage.folder / f"{name}.png"
    client(chosen(stage, options), "shot", path=str(path))


@step(action=False)
def wait(stage: Stage, what: str, text: str = "", **options: str) -> None:
    name = chosen(stage, options)
    checks = {
        "connected": lambda: any(at >= stage.linked for at in stage.matches("log", "Bridge connected")),
        "world": lambda: client(name, "state")["world"],
        "screen": lambda: client(name, "state")["screen"] == text,
        "refused": lambda: link("state")["refusals"] == 0,
        "log": lambda: stage.fresh_match("log", text),
    }
    if what not in checks:
        raise Failure(f"cannot wait for {what}")
    if not stage.until(checks[what], float(options.get("in", 30))):
        raise Failure(f"still waiting for {what} {text}".rstrip())
    if what == "log":
        stage.met["log", text, None] += 1
    stage.acted = time.time()


@step(action=False)
def expect(stage: Stage, source: str, text: str, **options: str) -> str:
    seconds = float(options.get("in", 5))
    name = options.get("as")
    at = stage.until(lambda: stage.fresh_match(source, text, name), seconds, stage.acted)
    if not at:
        sent, seen = len(stage.sendings(text)), len(stage.matches(source, text, name))
        raise AssertionError(f"not seen in {seconds:g} s" if not seen else
                             f"sent {sent} times but seen {seen} in time" if sent > 1 else
                             f"only an older line was seen in {seconds:g} s")
    if at > stage.acted + seconds:
        raise AssertionError(f"seen only after {at - stage.acted:.1f} s, wanted {seconds:g} s")
    stage.met[source, text, name] += 1
    return f"after {max(0, at - stage.acted):.1f} s"


@step(action=False)
def refuse(stage: Stage, source: str, text: str, **options: str) -> str:
    seconds = float(options.get("in", 5))
    if at := stage.until(lambda: stage.unwanted_match(source, text, options.get("as")), seconds, stage.acted):
        raise AssertionError(f"seen after {max(0, at - stage.acted):.1f} s")
    return f"not in {seconds:g} s"


def perform(stage: Stage, words: list[str]) -> str:
    name, *arguments = words
    if name == "repeat":
        notes, failures = [], []
        for n in range(1, int(arguments[0]) + 1):
            try:
                notes.append(perform(stage, [word.format(n=n) for word in arguments[1:]]))
            except AssertionError as failure:
                failures.append(f"{n}: {failure}")
        if failures:
            raise AssertionError(f"{len(failures)} of {arguments[0]} failed, first {failures[0]}")
        return notes[-1] and f"all {arguments[0]}, last {notes[-1]}"
    if name not in STEPS:
        raise Failure(f"no step {name}")
    function, action = STEPS[name]
    options = {key: value for key, _, value in (word.partition("=") for word in arguments if is_option(word))}
    if action:
        stage.poll()
        stage.started = time.time()
    note = function(stage, *(word for word in arguments if not is_option(word)), **options)
    if action:
        stage.acted = time.time()
    return note or ""


def is_option(word: str) -> bool:
    return re.match(r"(as|button|color|delay|in|item|nick|refresh|reply|status|times)=", word) is not None


def reconnect() -> None:
    stage = Stage()
    for name in stage.clients:
        origin = f"log:client-{name}"
        client(name, "open", screen="none")
        for _ in range(15):
            type_(stage, "/odyssey reconnect", **{"as": name})
            if stage.until(lambda: any(source == origin and "Bridge connected" in line
                                       for _, source, line in stage.lines), 1):
                break
        else:
            sys.exit(f"play: {name} did not reconnect; see {parts.log_path(f'client-{name}')}")


def fresh() -> None:
    if not parts.clients():
        raise Failure("no client is running; use `mise run play reload mod`")
    link("up")
    parts.start_backend()
    (parts.STATE / "discord.json").unlink(missing_ok=True)
    for name in parts.clients():
        if not client(name, "state")["world"]:
            client(name, "join")
            parts.ready(f"client-{name}", lambda: client(name, "state")["world"])
        client(name, "pictures", delay_ms=0)
    tell({"text": "You have joined Northbound!", "color": "dark_aqua"})
    reconnect()
    for name in parts.clients():
        client(name, "clear")


def play(path: Path) -> bool:
    begin = time.monotonic()
    runs = parts.STATE / "runs"
    folder = runs / f"{time.strftime('%m%d-%H%M%S')}-{path.stem}"
    folder.mkdir(parents=True)
    for old in sorted(runs.glob("*-*-*"), key=lambda each: each.stat().st_mtime)[:-KEPT_RUNS]:
        shutil.rmtree(old)
    steps = [line for line in path.read_text().splitlines() if line.strip()]
    print(f"{path.stem}: {steps.pop(0).removeprefix('about ')}", flush=True)
    results = []
    try:
        fresh()
        stage = Stage(folder)
    except (*BROKEN, SystemExit) as failure:
        note = f"could not start: {failure}"
        print(f"  FAIL {note}")
        report(folder, False, [{"step": "start", "at": 0, "passed": False, "note": note}], begin, [])
        return False
    for line in steps:
        words, stopped = shlex.split(line), False
        shown = words[2 if words[0] == "repeat" else 0] in ("expect", "refuse")
        try:
            note, passed = perform(stage, words), True
        except AssertionError as failure:
            note, passed = str(failure), False
        except BROKEN as failure:
            note, passed, stopped = f"stopped: {failure}{dead_parts(failure)}", False, True
        results.append({"step": line, "at": round(time.time() - stage.began, 2), "passed": passed, "note": note})
        if shown or not passed:
            print(f"  {'ok  ' if passed else 'FAIL'} {line}  ({note})", flush=True)
        if stopped:
            break
    passed = all(result["passed"] for result in results)
    failure_shot = lambda: client(stage.clients[0], "shot", path=str(folder / "failure.png"))
    lost = [f"{name}: {error}" for name, collect in {
        **({} if passed else {"failure.png": failure_shot}),
        "game lines": stage.poll_game, "Discord posts": stage.poll_discord, "logs": stage.poll_logs,
    }.items() if (error := attempt(collect))]
    stage.write()
    report(folder, passed, results, begin, lost)
    return passed


def attempt(collect) -> str | None:
    try:
        collect()
    except BROKEN as error:
        return str(error)
    return None


def dead_parts(failure: BaseException) -> str:
    deadline = time.monotonic() + (3 if isinstance(failure, OSError) else 0)
    while not (dead := [name for name, alive in parts.running().items() if not alive]):
        if time.monotonic() >= deadline:
            return ""
        time.sleep(0.1)
    return "; " + ", ".join(f"{name} stopped, see {parts.log_path(name)}" for name in dead)


def report(folder: Path, passed: bool, results: list[dict], begin: float, lost: list[str]) -> None:
    (folder / "result.json").write_text(json.dumps({"passed": passed, "steps": results, "not_collected": lost}, indent=2))
    for each in lost:
        print(f"  not collected: {each}", flush=True)
    print(f"  {'PASS' if passed else 'FAIL'} in {time.monotonic() - begin:.1f} s; {folder}", flush=True)


def patience(path: Path) -> float:
    return max((float(seconds) for seconds in re.findall(r" in=([\d.]+)", path.read_text())), default=0)


def run(names: list[str]) -> None:
    paths = [Path(name) if Path(name).is_file() else SCENES / f"{name}.txt" for name in names]
    if "all" in names:
        paths = sorted(SCENES.glob("*.txt"), key=lambda path: (patience(path), path))
    if missing := [str(path) for path in paths if not path.is_file()]:
        sys.exit(f"play: no scene {', '.join(missing)}; there are "
                 + ", ".join(sorted(path.stem for path in SCENES.glob("*.txt"))))
    results = [play(path) for path in paths]
    sys.exit(0 if all(results) else 1)


def single(words: list[str]) -> None:
    folder = parts.STATE / "runs" / "by-hand"
    folder.mkdir(parents=True, exist_ok=True)
    stage = Stage(folder)
    try:
        note = perform(stage, words)
    except (Failure, AssertionError, TypeError) as failure:
        sys.exit(f"play: {failure}")
    if words[0] == "shot":
        print(folder / f"{words[1]}.png")
        return
    if STEPS.get(words[0], (None, False))[1]:
        source = "game:" if words[0] == "discord" else "discord"
        stage.until(lambda: any(origin.startswith(source) for _, origin, _ in stage.lines), 2.5)
    for _, origin, line in sorted(stage.lines):
        if not origin.startswith("log:"):
            print(f"  {origin:<11} {line}")
    if note:
        print(f"  {note}")


def state() -> None:
    for name in parts.clients():
        seen = client(name, "state")
        print(f"  {name}: {'in the world' if seen['world'] else 'not in a world'}, screen {seen['screen']}, "
              f"{seen['entries']} chat lines")
