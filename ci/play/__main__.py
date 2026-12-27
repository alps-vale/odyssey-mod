from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ID = hashlib.sha256(str(ROOT).encode()).hexdigest()[:8]
STATE = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "odyssey-play" / ID
os.environ["PLAY_STATE"] = str(STATE)

import host
import parts
import scene

UNIT = f"odyssey-play-{ID}"
DESKTOP = ("DISPLAY", "WAYLAND_DISPLAY", "SWAYSOCK", "HYPRLAND_INSTANCE_SIGNATURE", "PULSE_SERVER", "NOTIFY_SOCKET")
PACK = Path(os.environ.get("ODYSSEY_WYNN_PACK", Path.home() / ".cache/sequoia-bridge-rig/wynncraft.zip"))

def alive() -> bool:
    return subprocess.run(["systemctl", "--user", "is-active", "-q", UNIT]).returncode == 0


def require_alive() -> None:
    if not alive():
        sys.exit("play: nothing is running; start it with `mise run play up`")


def build(part: str) -> None:
    output, folder, plan = parts.output(part), parts.checkout(part), parts.plan(part)
    files = (path for source in plan["sources"] for path in [folder / source, *(folder / source).rglob("*")])
    newest = max((path.stat().st_mtime for path in files if path.exists()), default=0)
    if output.exists() and output.stat().st_mtime > newest:
        print(f"  {'build ' + part:<14} current", flush=True)
        return
    command = plan["build"]
    if shutil.which("sequoia-heavy"):
        command = ["sequoia-heavy", "--memory", "7G", "--seconds", "280", "--", *command]
    begin = time.monotonic()
    environment = os.environ | {"ODYSSEY_DEVELOPMENT": "true"}
    result = subprocess.run(command, cwd=folder, env=environment, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (STATE / f"build-{part}.log").write_bytes(result.stdout)
    if result.returncode:
        sys.exit(f"{result.stdout.decode()[-6000:]}\nplay: the {part} build failed; all output is in {STATE}/build-{part}.log")
    os.utime(output)
    print(f"  {'build ' + part:<14} {time.monotonic() - begin:5.1f} s", flush=True)


def graphics() -> list[str]:
    for vendor in Path("/sys/class/drm").glob("renderD*/device/vendor"):
        if vendor.read_text().strip() == "0x10de":
            nodes = [f"/dev/dri/{node.name}" for node in (vendor.parent / "drm").iterdir()
                     if Path(f"/dev/dri/{node.name}").exists()]
            return ["--tmpfs", "/dev/dri", *(word for node in nodes for word in ("--dev-bind", node, node)),
                    "--setenv", "WLR_RENDER_DRM_DEVICE", f"/dev/dri/{vendor.parts[-3]}",
                    "--setenv", "__GLX_VENDOR_LIBRARY_NAME", "nvidia"]
    return ["--tmpfs", "/dev/dri", "--setenv", "LIBGL_ALWAYS_SOFTWARE", "1"]


def create_sandbox() -> None:
    runtime = f"/run/user/{os.getuid()}"
    packs = []
    for name in parts.CLIENTS:
        folder = STATE / f"client-{name}" / "resourcepacks"
        folder.mkdir(parents=True, exist_ok=True)
        packs += ["--ro-bind", str(PACK), str(folder / "wynncraft.zip")]
    (STATE / "host.sock").unlink(missing_ok=True)
    subprocess.run(
        ["systemd-run", "--user", "--quiet", "--collect", f"--unit={UNIT}", "--property=MemorySwapMax=2G",
         f"--setenv=PATH={os.environ['PATH']}", "--",
         shutil.which("bwrap"), "--die-with-parent", "--unshare-net", "--unshare-pid", "--unshare-ipc",
         "--dev-bind", "/", "/", "--proc", "/proc", "--tmpfs", "/tmp", "--tmpfs", "/run", "--perms", "0700", "--dir", runtime,
         "--setenv", "XDG_RUNTIME_DIR", runtime,
         *(word for name in DESKTOP for word in ("--unsetenv", name)), *graphics(), *packs, "--",
         sys.executable, str(Path(host.__file__)), str(STATE)], check=True)
    deadline = time.monotonic() + 10
    while not (STATE / "host.sock").exists():
        if time.monotonic() > deadline:
            sys.exit(f"play: the sandbox did not start; see `journalctl --user -u {UNIT}`")
        time.sleep(0.02)


def inside(*arguments: str) -> None:
    sys.stdout.flush()
    names = ("PATH", "HOME", "LANG", "PLAY_STATE", "CARGO_TARGET_DIR", *parts.CHECKOUTS.values())
    keep = {name: os.environ[name] for name in names if name in os.environ}
    reply = host.call(STATE, {"do": "exec", "argv": [sys.executable, str(Path(__file__).parent), "--inside", *arguments],
                              "env": keep, "cwd": os.getcwd()}, (1, 2))
    if reply["exit"]:
        sys.exit(reply["exit"])


def choose_checkouts(options: argparse.Namespace) -> list[str]:
    record = STATE / "checkouts.json"
    before = json.loads(record.read_text()) if record.exists() and alive() else {}
    chosen = {}
    for part, variable in parts.CHECKOUTS.items():
        wanted = getattr(options, part, None) or os.environ.get(variable) or before.get(part) or parts.checkout(part)
        chosen[part] = str(Path(wanted).resolve())
        if not Path(chosen[part]).is_dir():
            sys.exit(f"play: no {part} checkout at {chosen[part]}; use --{part} DIR or set {variable}")
        os.environ[variable] = chosen[part]
    STATE.mkdir(parents=True, exist_ok=True)
    record.write_text(json.dumps(chosen))
    return [part for part in chosen if before and before.get(part) != chosen[part]]


def switch(changed: list[str]) -> None:
    for part in changed:
        print(f"  {part} from {os.environ[parts.CHECKOUTS[part]]}")
        build(part)
        inside("reload", part)


def up(names: list[str]) -> None:
    missing = [tool for tool in ("bwrap", "sway", "systemd-run", "postgres", "java", "cargo") if not shutil.which(tool)]
    if missing:
        sys.exit(f"play: missing {', '.join(missing)}")
    if not PACK.is_file():
        sys.exit(f"play: no Wynncraft resource pack at {PACK}; set ODYSSEY_WYNN_PACK to one a client downloaded")
    begin = time.monotonic()
    running = host.call(STATE, {"do": "status"}) if alive() else {}
    if not running.get("backend"):
        build("backend")
    if not all(running.get(f"client-{name}") for name in names):
        build("mod")
    if not alive():
        if not (STATE / "postgres" / "PG_VERSION").exists():
            subprocess.run(["initdb", "-D", STATE / "postgres", "-U", "odyssey", "-A", "trust", "-E", "UTF8"],
                           check=True, stdout=subprocess.DEVNULL)
        create_sandbox()
    count = len({*names, *(name for name in parts.CLIENTS if running.get(f"client-{name}"))})
    subprocess.run(["systemctl", "--user", "set-property", "--runtime", UNIT, f"MemoryMax={3 + 4 * count}G"], check=True)
    inside("up", *names)
    print(f"up in {time.monotonic() - begin:.1f} s; state in {STATE}")


def down() -> None:
    if alive():
        host.call(STATE, {"do": "down"})
        subprocess.run(["systemctl", "--user", "stop", UNIT], check=True)
    print("down")


def status() -> None:
    if not alive():
        print("down")
        sys.exit(1)
    for part, running in host.call(STATE, {"do": "status"}).items():
        print(f"  {part:<14} {'running' if running else 'STOPPED'}  {parts.log_path(part)}")
    for part, variable in parts.CHECKOUTS.items():
        print(f"  {part} from {os.environ[variable]}")
    inside("state")


def main() -> None:
    if sys.argv[1:2] == ["--inside"]:
        action, *arguments = sys.argv[2:]
        if action not in ("up", "reload") and not parts.clients():
            sys.exit("play: no client is running; start it with `mise run play up`")
        {"up": lambda: parts.up(arguments), "reload": lambda: parts.reload(*arguments), "state": scene.state,
         "run": lambda: scene.run(arguments), "step": lambda: scene.single(arguments)}[action]()
        return
    parser = argparse.ArgumentParser(prog="mise run play", formatter_class=argparse.RawDescriptionHelpFormatter,
                                     description="Play the mod in a real client, without a window or sound.",
                                     epilog=scene.HELP)
    commands = parser.add_subparsers(dest="command", required=True, metavar="COMMAND")
    start = commands.add_parser("up", help="start everything, or find it running")
    start.add_argument("--as", dest="names", default="scout", help="clients to join, such as scout,alt")
    commands.add_parser("down", help="stop what `up` started")
    commands.add_parser("status", help="show the parts and what the client sees")
    play = commands.add_parser("run", help="play scenes: names from ci/play/scenes, or files")
    play.add_argument("scenes", nargs="+")
    part = commands.add_parser("reload", help="rebuild and restart one part")
    part.add_argument("part", choices=sorted(parts.PLANS))
    for command in (start, play, part):
        for each in parts.CHECKOUTS:
            command.add_argument(f"--{each}", metavar="DIR", help=f"use the {each} in DIR from now until `down`")
    for name in scene.STEPS:
        commands.add_parser(name, add_help=False)
    options, words = parser.parse_known_args()
    if options.command == "down":
        down()
        return
    if options.command != "up" and not (options.command == "status" and not alive()):
        require_alive()
    changed = choose_checkouts(options)
    if options.command in scene.STEPS:
        inside("step", options.command, *words)
    elif words:
        parser.error(f"unexpected {' '.join(words)}")
    elif options.command == "up":
        names = options.names.split(",")
        if unknown := set(names) - set(parts.CLIENTS):
            parser.error(f"unknown client {', '.join(unknown)}")
        switch(changed)
        up(names)
    elif options.command == "status":
        status()
    elif options.command == "run":
        switch(changed)
        inside("run", *options.scenes)
    else:
        switch([part for part in changed if part != options.part])
        build(options.part)
        inside("reload", options.part)


if __name__ == "__main__":
    main()
