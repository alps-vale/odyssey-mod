"""Prepare the final 1.21.11 release for clients using the old updater."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

from release import ENTRYPOINT_CLASS, JAR_NAME, ReleaseError, sha256_file
from update_manifest import DEPENDENCIES, write_manifest

GAME = "1.21.11"
SOURCE = f"odyssey-{GAME}.jar"
MANIFEST = f"update-{GAME}.manifest"
KOTLIN = "fabric-language-kotlin"
STABLE = r"(?:0|[1-9][0-9]{0,8})(?:\.(?:0|[1-9][0-9]{0,8})){2}"


def number(version):
    return tuple(map(int, version.split(".")))


def location(repository, version, digest, tags):
    if not re.fullmatch(r"[a-zA-Z0-9-]+/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*", repository):
        raise ReleaseError("Expected owner/repository.")
    if not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise ReleaseError("Expected the SHA-256 of the public JAR.")
    latest = max([number("0.3.21")] + [number(t[1:]) for t in tags if re.fullmatch("v" + STABLE, t)])
    if not re.fullmatch(STABLE, version) or number(version) <= latest:
        raise ReleaseError("Use a stable X.Y.Z newer than every existing stable release.")
    return f"https://github.com/{repository}/releases"


def verify_source(folder, base, version, digest):
    jar = folder / SOURCE
    if jar.stat().st_size > 32 << 20 or sha256_file(jar) != digest:
        raise ReleaseError("Source JAR is too large or does not match the pinned SHA-256.")
    with ZipFile(jar) as archive:
        names = archive.namelist()
        required = {"fabric.mod.json", "longhall/Brand.class", "longhall/game/Mod.class",
                    "longhall/net/Install.class", "longhall/net/Update.class"}
        if (len(set(names)) != len(names) or ENTRYPOINT_CLASS in names or not required.issubset(names)
                or archive.getinfo("fabric.mod.json").file_size > 16384):
            raise ReleaseError("Expected the original client with its updater and no duplicate entries.")
        raw = archive.read("fabric.mod.json")
        meta = json.loads(raw)
        deps = meta["depends"]
        if (meta["id"] != "odyssey" or meta["version"] != version or meta["environment"] != "client"
                or meta["entrypoints"]["client"] != ["longhall.game.Mod"]
                or not meta["mixins"] or not set(meta["mixins"]).issubset(names)
                or set(deps) != DEPENDENCIES - {KOTLIN} or deps["minecraft"] != GAME
                or any(not value.strip() or not re.fullmatch(r"[^\r\n]{1,128}", value) for value in deps.values())):
            raise ReleaseError("Unexpected client, version or Minecraft dependencies.")
    listing = subprocess.check_output(["javap", "-constants", "-classpath", jar, "longhall.Brand"], text=True)
    brand = dict(re.findall(r'public static final java.lang.String (\w+) = "([^"]*)";', listing))
    if (brand.get("ID") != meta["id"] or brand.get("VERSION") != version
            or brand.get("RELEASES", "").rstrip("/") != base or not brand.get("UPDATE_KEY")):
        raise ReleaseError("The new updater must point to the source repository and have a verification key.")
    manifest = folder / MANIFEST
    public = base64.b64decode(brand["UPDATE_KEY"], validate=True)
    if len(public) != 44 or not public.startswith(base64.b64decode("MCowBQYDK2VwAyEA")):
        raise ReleaseError("Expected an Ed25519 verification key.")
    subprocess.run(["openssl", "pkeyutl", "-verify", "-rawin", "-pubin", "-keyform", "DER", "-inkey", "/dev/stdin",
                    "-in", manifest, "-sigfile", folder / (MANIFEST + ".sig")], input=public, stdout=subprocess.DEVNULL, check=True)
    fields = [line.split("=", 1) for line in manifest.read_text().splitlines()]
    expected = {"format": "1", "version": version, "url": f"{base}/download/v{version}/{SOURCE}",
                "sha256": digest, "metadataSha256": hashlib.sha256(raw).hexdigest(), "size": str(jar.stat().st_size),
                **{f"requires.{k}": v for k, v in deps.items()}}
    if len(fields) != len(expected) or dict(fields) != expected:
        raise ReleaseError("The signed source manifest does not describe this JAR.")


def repack(folder, base, version, digest, output):
    verify_source(folder, base, version, digest)
    with tempfile.TemporaryDirectory() as classes:
        subprocess.run(["javac", "-proc:none", "-g:none", "--release", "21", "-d", classes,
                        Path(__file__).with_name("OdysseyMod.java")], check=True)
        placeholder = (Path(classes) / ENTRYPOINT_CLASS).read_bytes()
    output.mkdir()
    target = output / JAR_NAME
    with ZipFile(folder / SOURCE) as src, ZipFile(target, "x") as dest:
        for entry in src.infolist():
            data = src.read(entry)
            if entry.filename == "fabric.mod.json":
                extra = b'"fabric-language-kotlin": ">=1.13.13+kotlin.2.4.10", '
                data, count = re.subn(rb'("depends"\s*:\s*\{\s*)', rb'\1' + extra, data)
                if count != 1 or len(data) > 16384:
                    raise ReleaseError("Expected one dependency list and at most 16 KiB of Fabric metadata.")
            dest.writestr(entry, data)
        dest.writestr(ZipInfo(ENTRYPOINT_CLASS), placeholder)
    write_manifest(target, version, output / "update.manifest")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repository")
    parser.add_argument("version")
    parser.add_argument("sha256")
    parser.add_argument("--local", type=Path, help="read previously downloaded release assets")
    parser.add_argument("--output", type=Path, default=Path("release-artifact"))
    args = parser.parse_args()
    tags = subprocess.check_output(["git", "tag", "--list", "v*"], text=True).splitlines()
    base = location(args.repository, args.version, args.sha256, tags)
    with tempfile.TemporaryDirectory() as work:
        folder = args.local or Path(work)
        if not args.local:
            for name, limit in [(SOURCE, 32 << 20), (MANIFEST, 16384), (MANIFEST + ".sig", 64)]:
                subprocess.run(["curl", "-fsSL", "--proto", "=https", "--max-time", "25", "--max-filesize", str(limit),
                                "-o", folder / name, f"{base}/download/v{args.version}/{name}"], check=True)
        repack(folder, base, args.version, args.sha256, args.output)
        print(f"{JAR_NAME} SHA-256 {sha256_file(args.output / JAR_NAME)}")


if __name__ == "__main__":
    main()
