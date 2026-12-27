from __future__ import annotations

import json
import os
import shutil
import socket
import sys
import time
import tomllib
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPException
from pathlib import Path

import host

ROOT = Path(__file__).resolve().parents[2]
STATE = Path(os.environ["PLAY_STATE"]) if "PLAY_STATE" in os.environ else None
CHECKOUTS = {"backend": "ODYSSEY_BACKEND_DIR", "mod": "ODYSSEY_MOD_DIR"}
PLANS = {
    "backend": {
        "build": ["cargo", "build", "--locked", "--example", "reply_lab"],
        "output": os.environ.get("CARGO_TARGET_DIR", "target") + "/debug/examples/reply_lab",
        "sources": ["Cargo.toml", "Cargo.lock", "src", "examples", "migrations", "templates", "assets", "vendor"],
    },
    "mod": {
        "build": ["./gradlew", "--no-daemon", "-q", "-Pplay", "playClient"],
        "output": "build/play/client.args",
        "sources": ["build.gradle.kts", "gradle.properties", "settings.gradle.kts", "src/main", "src/play"],
        "server": "~/.gradle/caches/fabric-loom/1.21.11/minecraft-server.jar",
    },
}

POSTGRES, BRIDGE, MOJANG, LAB, LINK = 55471, 47820, 47821, 47822, 47823
SERVER, RCON, CONTROL = 25599, 25598, 47830
RCON_PASSWORD = "play-only"
SIZE = (1280, 720)
CLIENTS = {
    "scout": ("Odyssey_Scout", "5c0a7000-0000-4000-8000-00000000000a"),
    "alt": ("Odyssey_Alt", "5c0a7000-0000-4000-8000-0000000000a1"),
}
OPTIONS = {
    "resourcePacks": '["vanilla","fabric","file/wynncraft.zip"]', "guiScale": "2", "fullscreen": "false",
    "narrator": "0", "onboardAccessibility": "false", "tutorialStep": "none", "skipMultiplayerWarning": "true",
    "joinedFirstServer": "true", "pauseOnLostFocus": "false", "renderDistance": "2", "simulationDistance": "5",
    "maxFps": "60", "enableVsync": "false", "inactivityFpsLimit": '"minimized"', "soundCategory_master": "0.0",
    "chatOpacity": "1.0", "textBackgroundOpacity": "0.5", "chatScale": "1.0", "chatWidth": "1.0",
}
SERVER_PROPERTIES = {
    "server-ip": "127.0.0.1", "server-port": SERVER, "online-mode": "false", "enable-rcon": "true",
    "rcon.port": RCON, "rcon.password": RCON_PASSWORD, "level-type": "minecraft\\:flat", "gamemode": "creative",
    "difficulty": "peaceful", "spawn-protection": 0, "generate-structures": "false", "view-distance": 2,
    "simulation-distance": 3, "pause-when-empty-seconds": -1, "motd": "Odyssey play",
}


def checkout(part: str) -> Path:
    if chosen := os.environ.get(CHECKOUTS[part]):
        return Path(chosen).resolve()
    if part == "mod":
        return ROOT
    return next((lab.parents[1] for lab in ROOT.parent.glob("*/examples/reply_lab.rs")), ROOT.parent / "backend")


def plan(part: str) -> dict:
    own = checkout(part) / "play.toml"
    return PLANS[part] | (tomllib.loads(own.read_text()).get(part, {}) if own.is_file() else {})


def output(part: str) -> Path:
    return checkout(part) / plan(part)["output"]


def http(port: int, method: str, path: str, body: dict | None = None, timeout: float = 70) -> object:
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=data, method=method,
                                     headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return json.loads(response.read() or b"null")
    except urllib.error.HTTPError as error:
        raise RuntimeError(f"{path}: {error.read().decode()}") from None
    except HTTPException as error:
        raise ConnectionError(f"{path}: {error!r}") from None


def lab(method: str, path: str, body: dict | None = None) -> object:
    return http(LAB, method, path, body)


def client(name: str, action: str, **body: object) -> dict:
    return http(CONTROL + list(CLIENTS).index(name), "POST", f"/{action}", body)


def link(action: str, **arguments: object) -> dict:
    with socket.create_connection(("127.0.0.1", LINK), timeout=5) as sock:
        sock.sendall(json.dumps({"do": action, **arguments}).encode() + b"\n")
        return json.loads(sock.makefile().read())


def running() -> dict:
    return host.call(STATE, {"do": "status"})


def clients() -> list[str]:
    parts = running()
    return [name for name in CLIENTS if parts.get(f"client-{name}")]


def log_path(part: str) -> Path:
    if part.startswith("client-"):
        return STATE / part / "logs" / "latest.log"
    return STATE / f"{part}.log"


def start(part: str, argv: list, cwd: Path, **extra: str) -> None:
    host.call(STATE, {"do": "start", "name": part, "argv": list(map(str, argv)), "env": extra, "cwd": str(cwd)})


def ready(part: str, check, timeout: float = 90) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            if check():
                return
        except (OSError, RuntimeError):
            pass
        if not running().get(part):
            sys.exit(f"play: {part} stopped; see {STATE / f'{part}.log'}")
        time.sleep(0.05)
    sys.exit(f"play: {part} was not ready within {timeout:.0f} s; see {log_path(part)}")


def listening(port: int) -> bool:
    socket.create_connection(("127.0.0.1", port), timeout=1).close()
    return True


def contains(path: Path, text: str) -> bool:
    return text in path.read_text(errors="replace")


def start_postgres() -> None:
    start("postgres", [shutil.which("postgres"), "-D", STATE / "postgres", "-p", POSTGRES, "-k", "",
                       "-c", "listen_addresses=127.0.0.1", "-c", "fsync=off"], STATE)
    ready("postgres", lambda: contains(STATE / "postgres.log", "ready to accept connections"))


def start_backend() -> None:
    command = plan("backend").get("run", [output("backend")])
    start("backend", command, checkout("backend"), NO_COLOR="1",
          DATABASE_URL=f"postgres://odyssey@127.0.0.1:{POSTGRES}/postgres", LAB_BIND=f"127.0.0.1:{LAB}",
          LAB_MOJANG_BIND=f"127.0.0.1:{MOJANG}", LAB_MOJANG_STRICT="1",
          LAB_PUBLIC_ORIGIN=f"http://127.0.0.1:{BRIDGE}")
    ready("backend", lambda: lab("GET", "/lab"))


def start_link() -> None:
    start("link", [sys.executable, Path(__file__).with_name("link.py"), BRIDGE, LAB, LINK], STATE)
    ready("link", lambda: listening(LINK))


def start_server() -> None:
    folder = STATE / "server"
    folder.mkdir(exist_ok=True)
    (folder / "eula.txt").write_text("eula=true\n")
    (folder / "server.properties").write_text("".join(f"{key}={value}\n" for key, value in SERVER_PROPERTIES.items()))
    start("server", [shutil.which("java"), "-Xmx1G", "-XX:+UseSerialGC", "-jar", Path(plan("mod")["server"]).expanduser(), "nogui"], folder)
    ready("server", lambda: listening(RCON))
    import scene
    for command in ("gamerule advance_time false", "gamerule advance_weather false", "gamerule spawn_mobs false",
                    "time set noon", "weather clear"):
        scene.rcon(command)


def start_client(name: str) -> None:
    player, uuid = CLIENTS[name]
    folder = STATE / f"client-{name}"
    (folder / "config" / "odyssey").mkdir(parents=True, exist_ok=True)
    (folder / "config" / "odyssey" / "config.json").write_text(json.dumps({
        "autoConnect": True, "bridgeVisible": True, "discordRankOverrides": True, "checkUpdates": False}))
    (folder / "options.txt").write_text("".join(f"{key}:{value}\n" for key, value in OPTIONS.items()))
    log_path(f"client-{name}").unlink(missing_ok=True)
    (STATE / "hosts").write_text("127.0.0.1 play.wynncraft.com\n127.0.0.1 localhost\n")

    screen = f"screen-{name}"
    if not running().get(screen):
        display = STATE / f"{screen}.display"
        display.unlink(missing_ok=True)
        config = STATE / f"{screen}.sway"
        config.write_text(f"output HEADLESS-1 mode {SIZE[0]}x{SIZE[1]}\nxwayland enable\ndefault_border none\n"
                          f"exec sh -c 'echo $DISPLAY > {display}'\n")
        start(screen, ["sway", "--unsupported-gpu", "-c", config], STATE, WLR_BACKENDS="headless",
              WLR_LIBINPUT_NO_DEVICES="1", WLR_RENDERER="gles2" if "WLR_RENDER_DRM_DEVICE" in os.environ else "pixman")
        ready(screen, lambda: display.exists() and display.read_text().strip())

    part = f"client-{name}"
    properties = {
        "jdk.net.hosts.file": STATE / "hosts",
        "odyssey.backend_url": f"http://127.0.0.1:{BRIDGE}",
        "odyssey.play.port": CONTROL + list(CLIENTS).index(name),
        "odyssey.play.server": f"play.wynncraft.com:{SERVER}",
        **{f"minecraft.api.{api}.host": f"http://127.0.0.1:{MOJANG}" for api in ("session", "services", "profiles")},
    }
    start(part, [shutil.which("java"), "-Xmx3G", "-XX:+UseSerialGC", *(f"-D{k}={v}" for k, v in properties.items()),
                 *output("mod").read_text().split("\n"), "--username", player, "--uuid", uuid, "--width", SIZE[0], "--height", SIZE[1],
                 "--quickPlayMultiplayer", properties["odyssey.play.server"]],
          folder, DISPLAY=(STATE / f"{screen}.display").read_text().strip(), ALSOFT_DRIVERS="null")
    ready(part, lambda: contains(log_path(part), "Bridge connected"), 120)


def timed(name: str, action, *arguments: object) -> None:
    begin = time.monotonic()
    action(*arguments)
    print(f"  {name:<14} {time.monotonic() - begin:5.1f} s", flush=True)


def up(names: list[str]) -> None:
    parts = running()
    wanted = {"backend": lambda: (parts.get("postgres") or timed("postgres", start_postgres),
                                  timed("backend", start_backend)),
              "link": lambda: timed("link", start_link), "server": lambda: timed("server", start_server)}
    with ThreadPoolExecutor() as pool:
        for job in [pool.submit(action) for name, action in wanted.items() if not parts.get(name)]:
            job.result()
    for name in names:
        if not parts.get(f"client-{name}"):
            timed(f"client-{name}", start_client, name)


def reload(part: str) -> None:
    if part == "backend":
        import scene
        timed("backend", start_backend)
        timed("reconnect", scene.reconnect)
    else:
        for name in clients() or ["scout"]:
            timed(f"client-{name}", start_client, name)
