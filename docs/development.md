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

### Bridge chat in a real client

`ci/reply_lab.py` runs guild chat end to end on your machine with a real client:
a vanilla 1.21.11 server stands in for Wynncraft, and the backend's dev-only lab
(`cargo run --example reply_lab` in the backend repository) is the bridge, with
Discord, Wynncraft and Mojang mocked. `mise run reply-lab-client` launches a
development client whose only name resolution is a hosts file mapping
`play.wynncraft.com` to 127.0.0.1, on a non-default port so Minecraft skips SRV
lookups. Nothing in it can reach the real services.

```sh
ODYSSEY_DESIGNS=../odyssey-designs python ci/reply_lab.py prepare
python ci/reply_lab.py server          # terminal 1
mise run reply-lab-client              # terminal 2, with the backend lab running
python ci/reply_lab.py scene           # guild lines, Discord messages and replies
```

`ci/bridge_marks.py` redraws Odyssey's chat marks (the Discord flag and face, the
guild flag and its initials, and the reply arrow) on Minecraft's pixel grid. The bar
on a bridged message's wrapped lines is `wynn_rail.png`, tinted in its flag's colour.

`guild`, `vale` and `discord` send single fictional messages;
`discord Wren "…" --reply-to-player Brannoc` uses Discord's Reply on the bridge's
webhook post of Brannoc's latest line. Wynncraft's resource pack is only served in
game, so `prepare` builds a stand-in from the Wynncraft chat glyphs in
odyssey-designs. It covers rank pills and draws the guild channel tab as the 4px
rail that live guild chat shows; it does not cover Wynncraft's own rank badges, so
every in-game author in the scene is linked and shows an Odyssey pill instead. The
stand-in server wraps long guild lines itself and starts each continuation with that
rail, as Wynncraft does, so vanilla never wraps them. Vanilla still draws its grey
2px system-message marker over the left half of every native guild line's rail;
bridged lines carry no tag, so they never get it. Screenshots use GUI scale 2.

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
build. Release builds take their version from the tag. The `install`, `menu`,
and `launch` tasks change the configured PrismLauncher instance; the checks do not.

## CI

CI builds the mod and runs the full test suite on Linux. Windows and macOS
(Apple Silicon and Intel) run compiled updater checks from that build.
Tools and Gradle state are cached; only `main` writes shared caches.
Superseded PR checks are cancelled. Release jobs publish the tested Linux JAR
without rebuilding it, after every platform check passes.

## Publishing

Update `CHANGELOG.md`, then push an annotated `vMAJOR.MINOR.PATCH` tag from `main`,
using that version's changelog as the tag message. CI creates the GitHub release
and posts the changelog, version download link, and runnable JAR to Discord as Wayfinder.

Repository Actions secrets:

- `DISCORD_RELEASE_WEBHOOK_URL`: webhook for the release channel.
- `ODYSSEY_UPDATE_SIGNING_KEY`: base64 PKCS#8 Ed25519 private key matching
  `src/main/resources/odyssey-update.pub`.

Stable releases include `update.manifest` and `update.manifest.sig` for the updater.
The private key is used only in the signing step. Keep the key stable; changing the
pinned public key needs a manual client update or a separate key migration.
