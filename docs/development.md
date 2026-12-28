# Development and releases

## Checks

- `mise run ci`: build, test, and lint the workflow.
- `mise run test`: run the unit tests.
- `mise run build`: create `build/libs/odyssey-mod.jar`.

These commands do not install or launch Minecraft.

`mise run dev-client` launches the Fabric development client with development mode
enabled. `mise run install`, `menu`, and `launch` build once before installing into
the configured PrismLauncher instance.

### Item previews

`mise run test-item-render` launches an isolated Minecraft client, renders a
native hover-item fixture, and exits. It needs a display. The PNG and log are in
`build/item-smoke/`; your normal game instance is untouched.

To exercise Wynntils decoding too, put its Minecraft 1.21.11 JAR in
`build/item-smoke/mods/` and make sure Wynntils can load its gear registry.
The fitted-tooltip pixel check needs the server's fonts and textures: put your
cached pack at `build/item-smoke/resourcepacks/wynncraft.zip`. Without it the
fitted PNG can fail the bounds check even when decoding works. The native-only
smoke does not need the pack. The test uses Wynntils' own encoder to create a
Stratiformis fixture, then checks Odyssey's decoding and rendering path. Neither
the JAR nor the pack is bundled in releases.

### Playing the mod

`mise run play` plays the mod in the real game on Linux, without a window, sound or a
person. It needs a checkout of the backend beside this one (or in
`ODYSSEY_BACKEND_DIR`), `bwrap`, `sway`, systemd and Wynncraft's resource pack from a
client that has joined Wynncraft: `ODYSSEY_WYNN_PACK`, by default
`~/.cache/sequoia-bridge-rig/wynncraft.zip`.

```sh
mise run play up                         # start everything and join the world; again finds it running
mise run play run conversation           # play a scene, or several, or `all`
mise run play say Brannoc "gg"           # one step by hand; prints what the game and Discord got
mise run play shot now                   # prints the path of a screenshot
mise run play reload mod                 # rebuild and restart the client only
mise run play reload backend             # rebuild and restart the backend only
mise run play status
mise run play down                       # stop all of it, and nothing else
```

| Step | Time on a 9950X3D and RTX 5090 |
| --- | --- |
| `up`, already built | 18 to 22 s |
| `up`, already running | 0.2 s |
| `run conversation` | 8 s |
| `reload mod` | 23 s, of which 13 s is the game |
| `reload backend` | 5 s |

#### Scenes

A scene is a text file in `ci/play/scenes`, or any path. The first line says what it
proves, then one step per line, quoted as in a shell:

```text
about Chat behind a slow item picture must not wait for the picture
pictures 4000
say Brannoc "look at this" item="Corkian Blade"
say Ysolde "that is a nice blade"
expect discord "that is a nice blade" in=3.5
expect discord "look at this" in=8
open chat
shot slow-picture
```

`mise run play --help` lists every step. `expect` and `refuse` count their seconds from the
last step that did something, so several in a row share one clock. There is no sleep: wait
for a condition. A failed `expect` or `refuse` is reported and the scene goes on; any other
failure stops it.

An assertion only counts lines from this scene. If a step sent the text, `expect` needs one
line for each time it was sent, the last one after the latest sending, and `refuse` starts at
the latest sending. Text that no step sent needs a new line for each `expect`.

Each scene starts with a fresh backend and database, a reconnected mod and an empty chat.
Its folder holds the screenshots, `transcript.txt` (every chat line shown and every post the
fake Discord received), `log.txt` and `result.json`, also when the game or backend dies.
`run` exits with 1 if anything failed. `run all` plays the most patient scenes last.

`up --as scout,alt` joins a second client; client steps then take `as=alt`. Everyone else is
a protocol-only client (`observe`) or a server line (`say`). A client needs about 3 GB.

#### What keeps it local

Everything runs in one `bwrap` sandbox whose only network is its own loopback, so the
client cannot reach Wynncraft, Mojang, Discord or the production backend, and its ports
never clash with another checkout's. It has no desktop, D-Bus or audio sockets, and sees only
the NVIDIA GPU; without one it renders in software. Processes die with the sandbox.

Wynncraft's pack is mounted read-only into the client's folder and never copied. State and
screenshots live in `~/.cache/odyssey-play`, outside the repository. The pack is
Wynncraft's, so do not commit or upload it or a screenshot that shows it.

`src/play` is the client's control mod. It is a separate source set that no JAR includes,
and Gradle's own `runPlay` is switched off so that the client only starts in the sandbox.

#### Replacing a part

Scenes and commands do not know Minecraft's version or the backend's language.

`up`, `run` and `reload` take `--backend DIR` and `--mod DIR` (or `ODYSSEY_BACKEND_DIR` and
`ODYSSEY_MOD_DIR`) to use another checkout. The rig builds it, restarts that part and keeps
using it until `down`:

```sh
mise run play run all --backend ../other-backend
```

A checkout that is built differently says how in a `play.toml` at its root. Paths are relative
to it, and every key is optional:

```toml
[backend]
build = ["make", "lab"]
output = "build/lab"        # rebuilt when a source is newer
sources = ["src"]
run = ["build/lab"]         # defaults to the output

[mod]
build = ["./gradlew", "-Pplay", "playClient"]
output = "build/play/client.args"
sources = ["src"]
server = "~/path/to/minecraft-server.jar"
```

- **Another backend** listens where `DATABASE_URL`, `LAB_BIND`, `LAB_MOJANG_BIND` and
  `LAB_PUBLIC_ORIGIN` say, and offers the `/lab` HTTP API that `GET /lab` describes: Discord
  messages and posts, faults, guild moves, and observations by protocol-only clients.
- **Another Minecraft version** writes the client's Java arguments, one per line, to its output,
  answers the same HTTP actions as `PlayControl`, and logs `Bridge connected` when it is.

Connection faults come from `ci/play/link.py`, a proxy between the two, so neither side has
to cooperate.

### Chat marks

`ci/bridge_marks.py` redraws Odyssey's chat marks (the Discord flag and face, the
guild flag and its initials, and the reply arrow) on Minecraft's pixel grid. The bar
on a bridged message's wrapped lines is `wynn_rail.png`, tinted in its flag's colour.

## Repository configuration

`mise.toml` owns tool versions, commands, and build defaults. Gradle/Loom owns
dependencies, compilation, and remapping; Actions owns runners and publishing.
For other Gradle commands, use `mise exec -- ./gradlew TASK` (`gradlew.bat` on Windows).

Override local settings in an ignored `mise.local.toml`, for example:

```toml
[env]
ODYSSEY_PRISM_INSTANCE = "my-instance"
PRISM_ROOT = "/path/to/PrismLauncher"
```

`ODYSSEY_BACKEND_URL` and `ODYSSEY_VERSION` can also be overridden there or in the
environment. `ODYSSEY_DEVELOPMENT` defaults to `false`; set it to `true` for a development
build. The version comes from `CHANGELOG.md` in CI. The `install`, `menu`,
and `launch` tasks change the configured PrismLauncher instance; the checks do not.

## CI

Every version is built and tested once, in the pull request. The JAR is kept under the
Git tree it was built from. After the merge, `main` has the same tree, so a release
publishes that exact file instead of building it again.

- The version comes from the top of `CHANGELOG.md`. Once it is released, builds are marked
  `-SNAPSHOT` until the next version is added.
- Windows and macOS run the compiled updater checks when the updater, its tests or the
  build changed since they last passed on `main`. Apple Silicon runs them on `main` only
  and never holds up a release, because GitHub often has none free.
- Loom's, Gradle's and Mise's caches are written by `main` and read by pull requests.

## Publishing

Add the next version to `CHANGELOG.md` in the pull request. After the merge, run

```sh
mise run release
```

from an up-to-date `main`. It pushes an annotated tag with that changelog and waits until
players can update, about half a minute. CI fetches the tested JAR by its tree, signs the
update manifest and creates the GitHub release. The post to Discord follows by itself.
If the branch was not up to date when it was merged, CI waits for `main`'s own build.

Repository Actions secrets:

- `DISCORD_RELEASE_WEBHOOK_URL`: webhook for the release channel.
- `ODYSSEY_UPDATE_SIGNING_KEY`: base64 PKCS#8 Ed25519 private key matching
  `src/main/resources/odyssey-update.pub`.

Stable releases include `update.manifest` and `update.manifest.sig` for the updater.
The private key is used only in the signing step. Keep the key stable; changing the
pinned public key needs a manual client update or a separate key migration.

## The last release for the old updater

First publish the new mod for Minecraft 1.21.11 in its own public repository.
Its stable version must be higher than every stable tag here. Check the source
and take the SHA-256 of the original `odyssey-1.21.11.jar` from the reviewed build.
The source JAR must already contain the new release address and verification
key. The workflow verifies its signed manifest with that key. The independent
hash pin identifies the build we trust.

In **Odyssey CI and release**, choose **Run workflow** on `main`. Enter the
source as `owner/repository`, the version without `v` and the lowercase SHA-256.
This publishes a new latest release here. It adds the Kotlin dependency and
an empty class required by old clients. Fabric still starts the new mod.
The existing signing step signs the old updater's manifest. Only the new
repository announces the release. Future updates come straight from there.

### Offline rehearsal

Keep the three public assets for each of two successive new releases in
separate folders. Each holds `odyssey-1.21.11.jar`, `update-1.21.11.manifest` and
`update-1.21.11.manifest.sig`. Put the old releases' `odyssey-mod.jar` files in
one folder as `0.3.14.jar` and `0.3.17.jar` through `0.3.21.jar`. Run `mise run ci`
once to build the test libraries. Use Java 21, OpenSSL 3 and Gson 2.13.2.

```sh
python3 ci/last_release.py "$source_repo" "$version" "$sha256" --local "$first" --output "$work/bridge"
unshare --user --map-current-user --net python3 ci/handoff/prove.py "$old" "$work/bridge" "$next" "$gson"
```

The proof uses each released client's verifier, compatibility checks, stager
and applier with an in-memory test key. It checks full downloads and retries
after a cut at halfway. It then checks a single installation notice, verifies
the next signed release from disk and starts the new installer, which has to
wait until the game has quit. This does not exercise the production signing
step or GitHub delivery.

### What players see

0.3.14 and 0.3.17 offer **Download**. From 0.3.18 the default is to install
on quit. Disabled checks, manual approval, rollback, missing dependencies or
an installation outside the mods folder can require action. On 0.3.18, a
helper killed by the launcher or blocked from replacing the JAR for all 30
attempts leaves a pending update. The next launch offers **Try again?**
and checks no newer version until that transaction is resolved. If retries
keep failing, close the game and replace the old JAR manually.

The new mod shows “Odyssey updated to X.Y.Z.” once when the installed version
and hash match. It consumes `mods/.odyssey-update/installed.txt`. The previous
JAR, hash, helper, log, lock and signed manifest stay in that directory for
rollback. The old settings and update cache stay in `config/odyssey/`.
The new mod imports supported preferences into `config/odyssey.json` on first use
and stages later updates in `mods/.odyssey-updates/`. Fabric Language Kotlin
stays installed. Other mods may still need it.
