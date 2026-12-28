"""Run both updaters on previously downloaded JARs with networking disabled."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
import os
from pathlib import Path
import subprocess
import tempfile
import time
from zipfile import ZipFile

RELEASES = {
    "0.3.14": "a2def8f5fd3cd50ebf1bdcc8d509a49c9c3904830134a05ab81869096166d420",
    "0.3.17": "83cfa45513bb6855d89e2ce831bd6cbfa15d6954007e557143d1530fff97cdd5",
    "0.3.18": "bab37fb2c8862dc21c834077d2ba5647ccb00e4f4e849f6806bae4b25b24f48c",
    "0.3.19": "0be32e1e3727936c5e6c8b4ace93582f4ab23692a441e999826d0c4156bbdc35",
    "0.3.20": "08318e1b49a0e782bda329f9971c51135693ab09da253d472b488cb1d42cb601",
    "0.3.21": "3aad6496d996be92051179b28b75522c0401f5d28e4cd404369d963a6ef3624c",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("old", "bridge", "next", "gson"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    jars = {v: args.old.resolve() / f"{v}.jar" for v in RELEASES}
    for v, jar in jars.items():
        if sha256(jar.read_bytes()).hexdigest() != RELEASES[v]:
            raise ValueError(f"Expected the released {v} JAR.")
    following = args.next / "odyssey-1.21.11.jar"
    with ZipFile(following) as jar:
        if "org/odyssey/mod/OdysseyMod.class" in jar.namelist():
            raise ValueError("Expected the next ordinary release without the placeholder.")
    expected = following.read_bytes()
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        with ZipFile("build/native-tests/native-updater-tests.zip") as bundle:
            for name in bundle.namelist():
                if name.startswith("lib/"):
                    bundle.extract(name, root)
        libraries = [args.bridge.resolve() / "odyssey-mod.jar", args.gson.resolve(), root / "lib/*", root]

        def classpath(old):
            return os.pathsep.join(map(str, [old, *libraries]))

        subprocess.run(["javac", "-proc:none", "-cp", classpath(jars["0.3.21"]), "-d", root,
                        *Path(__file__).parent.glob("*.java")], check=True)
        def prove(case):
            version, mode = case
            game = root / f"{version}-{mode}"
            game.mkdir()
            subprocess.run(["java", "-Xmx256m", "-ea", "-cp", classpath(jars[version]), "longhall.net.Handoff", jars[version],
                            args.bridge.resolve(), args.next.resolve(), version, mode], cwd=game, check=True, timeout=30)
            deadline = time.monotonic() + 10
            while (game / "odyssey-mod.jar").read_bytes() != expected:
                if time.monotonic() >= deadline:
                    raise TimeoutError("Next install did not complete after exit")
                time.sleep(0.05)
            return f"{version} {mode} passed"

        with ThreadPoolExecutor(4) as pool:
            for result in pool.map(prove, [(version, mode) for version in jars for mode in ("full", "cut")]):
                print(result, flush=True)


if __name__ == "__main__":
    main()
