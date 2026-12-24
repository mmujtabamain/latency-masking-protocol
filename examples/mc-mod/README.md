# LMP Netplay (Minecraft 26.4, Fabric)

The Minecraft version of `examples/netplay`: players close to each other see each other's
movement early, sent straight from client to client over LMP, while the server stays the only
authority. It is a server and client mod in one jar. Its protocol core is C3 (the core `lmp`
module, without full discovery), compiled to a native library per platform and called through
a thin JNI bridge; Java supplies only Minecraft's direct-preview policy (entity tracking as
interest, introductions and grant rules) and rendering hooks. The protocol follows
[docs/spec/lmp.md](../../docs/spec/lmp.md).

## How it works

- **Upstream**: LMP records travel inside Minecraft's own play connection, as the custom
  payload `lmp-netplay:lmp` (spec 10.2). Nothing changes for players without the mod.
- **Who is close**: Minecraft's entity tracking. When player A starts tracking player B, A
  subscribes to B; when tracking stops, the subscription and any direct route go.
- **Direct links**: the server introduces the two clients; the one with the lower session id
  dials the other over TCP on Minecraft's own Netty event loops and framing. They exchange a
  Peer hello, measure the round trip with three probes, and the server grants a route each way
  when the direct path saves at least 10 ms (spec 9).
- **Packet timing**. After Minecraft queues a gameplay packet on the client thread, LMP
  publishes changed public state. An idle heartbeat keeps the stream active. The original
  packet stays on the server connection. The 40-byte player state can carry up to five
  block changes from Minecraft's local prediction handler.
- **World prediction**. A peer can preview a nearby block edit in a loaded chunk when
  the original state agrees. The collision shape changes with the block. A vanilla block
  update settles the edit. Coverage without a matching update, expiry or tracking loss
  restores the original state. Local interactions take priority. Block entities, additional
  writes beyond the limit, drops and server-side simulation use vanilla networking.
- **Decided operations** (spec 9.8). Actions that need a yes or no go through one general layer.
  LMP names the operation to the server right before vanilla's packet and previews it to nearby
  players. Their client shows it through vanilla's normal packet handler. The server answers
  accepted or rejected when it handles the real packet, and nothing is shown twice whichever
  arrives first. Punching is the first kind. A new one needs a rule in `ClientOperations` and a
  scope around vanilla's handler on the server (`ServerPunchMixin`); the rest is the C3 core's
  stream-2 operations receiver, surfaced as events through `lmp/CoreClient`.
- **Settling**. Each preview has a sequence (`lmp-netplay:seq`). After the vanilla entity
  update the server sends COVERAGE to settle that sequence and earlier ones. The receiving client moves the other
  player to the newest unsettled direct action. Vanilla updates still advance the position
  codec. When coverage catches up, matching targets need no animation and differences correct
  the displayed pose. Swings that come from using an item or placing a block stay vanilla.
- **Safety**: a preview is only shown if its grant, publisher, link and membership generation
  all match (spec 9.6); peers can never send authority.

| Package | What it holds |
| --- | --- |
| `lmp` | Java side of the core: `CoreClient`/`CoreServer` adapters, direct-preview policy, constants, config, coverage gate |
| `natives` | `NativeLmp`: platform library loader, bundled-library extraction and JNI declarations |
| `net` | The payloads and `PeerNet` (direct links on Minecraft's Netty) |
| `action` | Player state and optional block changes |
| `server` | Server side: sessions, tracking as interest, coverage, logging |
| `client` | Client side: publishing, applying direct actions, the HUD overlay, mixins, config |

## Run it

Needs JDK 25.

To run the local demo, read the [Minecraft EULA](https://aka.ms/MinecraftEULA).
If you agree, create `run/server/eula.txt` containing `eula=true` and run
`./run_demo.sh` from this directory. It starts a loopback-only server and
tiles Alice and Bob on the primary display. Press Ctrl+C to stop the demo.
Logs are under `run/demo/`. The launcher creates local offline server settings
on first use and checks existing settings before starting.

`./run_demo.sh --trace` also logs every operation's path through both clients and the server
(types, sequences and times only) and packs the logs into `run/demo/lmp-trace.tar.gz` on exit.

With dependencies already cached, `./run_demo.sh --cached` skips asset downloads
and runs Gradle offline. Missing sounds and other assets will be unavailable
until a normal online run completes.

```sh
./gradlew runServer            # dedicated server with the mod (run/server; accept the EULA there)
./gradlew runClientAlice       # offline client "Alice", joins localhost:25565
./gradlew runClientBob         # offline client "Bob"
./gradlew build                # the mod jar in build/libs, for a real server and clients
```

The local server needs `online-mode=false` for the offline clients. Walk the two players near
each other: the overlay at the top left shows `● direct` for a player whose movement arrives
over a direct route, `◐ relay` through the server relay, `○ server` otherwise, with the route count and the measured lead.

## How another player's action shows early

Every client is a *speculative server*; the real one has the final say. With LMP on, the mod
starts Minecraft's own server inside the client, in the background (a few seconds, once per join).
It has an empty, frozen world and does nothing by itself.

1. Alice breaks a block. Her client sends vanilla's packet to the server as always, and the same
   packet as an LMP operation to Bob.
2. Bob's hidden server gets the blocks around it as Bob's client has them, runs Alice's packet
   under vanilla's rules, and Bob's client plays what comes out at once: blocks, particles,
   sounds, swings. Bob never takes a result from Alice.
3. The real server's results arrive. Events already shown are not played again, missing ones are,
   and its blocks replace any that differ.

Only the immediate result shows early. Item drops, damage, entities, flowing water and anything
else that comes later wait for the real server; so does everything until the hidden server is
ready, or if it cannot start. No chunk is loaded or sent by LMP, and the server shares nothing it
would not send a vanilla client.

## Settings

Fzzy Config, in Mod Menu (LMP Netplay) and in `config/lmp-netplay/{client,server}.toml`. Every
setting applies at once, without rejoining. Server settings are synced to each client's screen;
operators can change them from it.

Or in game: `/config client` and `/config server` list the settings with their values and
ranges; `/config client lmp false` or `/config server processingDelayMs 1000` sets one
(tab completes names and values). `/config server …` needs an operator; it also works from the
server console.

| Client | |
| --- | --- |
| `lmp` | On (default): direct previews where faster, the server relay where there is no route. Off: vanilla display only |
| `showServerHitboxes` | Draw a cyan hitbox at each remote player's last server position (off by default). Enable with `/config client showServerHitboxes true`. |
| `sendingDelayMs` | Everything this client sends (game connection and direct links) is held this long (0 to 2000) |
| `receivingDelayMs` | Everything this client receives (game connection and direct links) is held this long (0 to 2000) |

| Server | |
| --- | --- |
| `processingDelayMs` | Everything each player sends is held this long before the server reads it (0 to 2000) |
| `relayEnabled` | The server forwards each action as it arrives to players with LMP on |

Everything else (route caps, timers, the peer port) is a fixed default in `LmpConfig`, passed
to the native core when a client or server handle is created.

## Native core and JDK 25

The protocol lives in `protocol/src` (C3 core `lmp`; full-profile discovery is the separate
`lmp_full` module used by `examples/netplay`, not by this mod). The JNI library is built for
`macos-aarch64` (`liblmpjni.dylib`), `linux-x86_64` (`liblmpjni.so`) and `windows-x86_64`
(`lmpjni.dll`) by `.github/workflows/mc-mod.yml` and packed into the jar under
`native/<platform>/<library>`. Locally, `./gradlew` builds the host library into
`build/native/<platform>/<library>` when the C3 compiler (`common/c3/c3c` or `C3C`) and a JDK 25
with JNI headers (`JAVA_HOME`) are available; staged libraries are copied into the jar by
`processResources` (`-PlmpNativeDir=...` overrides the staging root). No native binary is
committed.

On JDK 25, `System.load` prints a warning that a restricted native method was called. The mod
still works; pass `--enable-native-access=ALL-UNNAMED` to a client/server run (or through
`JAVA_TOOL_OPTIONS`) to silence it. Future JDKs may require native access to be enabled.

The delays are a Netty stage at the head of each connection, so they hold every packet,
in order, not only movement. The server logs one LMP summary line every 10 s, and each client
logs its route, link and lead counts every 10 s.

## Tests

```sh
./tools-test-lmp.sh            # JUnit: native FFI flow/contracts, coverage gate, settings, delay stage
./tools-bot-check.sh           # headless two-client check against a real server (starts one)
./tools-speculative-check.sh   # whole actions between two bots, one with the hidden server
./tools-client-check.sh        # the hidden server inside the real client, no window needed
```

`LMP_TRACE=1 ./tools-bot-check.sh` also logs every operation's path on the server, and
`-PlmpTrace` does so in any Gradle run (`Trace.java`; metadata only).

`tools-bot-check.sh` runs two bots that log in over Minecraft's own protocol code, run the mod's
real LMP client and peer links, walk near each other, then apart. It passes when routes form
both ways, direct previews arrive ahead of the server's coverage and decode to the other bot's
position, nothing unauthorized is accepted, coverage never precedes the vanilla position it
confirms, every punch is previewed once, ahead of the server's answer, and settled by it
once, a bot switched to relay mode while connected gets
the other's actions relayed (and its routes back when switched to adaptive), and the routes are
revoked once tracking stops. It then types `/config server …` into the server console: a value
is set, an out-of-range one refused, the relay switched off and on, and the change saved.

`tools-client-check.sh` starts the hidden server inside the real game client, with every mod's hooks
in place, and checks what it gives off; it ends before the window opens, so it needs no display.
`tools-speculative-check.sh` plays whole actions between two bots over a real route: breaking,
placing (bedrock too), a door, a lever with a lamp and a piston, a chest, digging in survival, and
two refusals. Each must show early, never play twice, and leave the viewer with the real server's
blocks.

## About the template this mod is built on

A scaffold for a **client-side Fabric mod** wired for multiple Minecraft versions.
Run `./tools.sh setup` once and it becomes your project.

### What's included

- **Gradle + Fabric Loom build** — `build.gradle`, `settings.gradle`,
  `gradle.properties`, the Gradle wrapper, Java 25 toolchain.
- **Cloth Config + Mod Menu** — `ModConfig` (an AutoConfig example option) exposed
  through Mod Menu via `ModMenuIntegration`; deps and repos already declared.
- **Decompiled-source workflow** — `mc_decompiled/` and `fabric_decompiled/` with
  `setup.sh` fetchers and `.index/` + `.knowledge/` note conventions (see each
  `_GUIDE.txt`). `mc_decompiled/setup.sh` downloads the Minecraft client jar and
  decompiles it with CFR; `fabric_decompiled/setup.sh` clones the fabric-api sources
  at the matching tag. Both write to a gitignored `sources/` dir.
- **CI/CD pipeline** — `.github/workflows/`, all gated on the `.github/active`
  flag (ships as `false` so the unconfigured template repo stays quiet;
  `./tools.sh setup_publish` flips it to `true`):
  - `build.yml` — builds + uploads artifacts on every push/PR.
  - `version-guard.yml` — blocks merging a duplicate version into `*-main`
    (skipped for `[skip publish]` PRs).
  - `publish.yml` — on push to `*-main`, publishes to Modrinth + CurseForge +
    GitHub Releases (skipped for `[skip publish]` commits).
  - `.github/rulesets/protect-main-branches.json` — the branch-protection ruleset.
  - `scripts/release.sh` — one-shot release driver (`--skip-publish` to promote
    without releasing). Full release flow is documented in `INSTRUCTIONS.GIT.md`.
  - `scripts/create_mc_version.sh` — create new Minecraft version lines.

### Usage

Everything runs through the **`./tools.sh`** dispatcher — each command is a thin
wrapper around a script in `scripts/`, which you can still call directly:

```
./tools.sh setup              # turn the template into your project      (scripts/setup.sh)
./tools.sh setup_git          # bootstrap the repo + release branches    (scripts/setup_git.sh)
./tools.sh get_decomps        # fetch + decompile the MC/Fabric sources  (*_decompiled/setup.sh)
./tools.sh setup_publish      # set the Modrinth / CurseForge ids        (scripts/setup_publish.sh)
./tools.sh release            # promote staging to main and publish      (scripts/release.sh)
./tools.sh create_mc_version <ver> [base]    # start a new Minecraft version line       (scripts/create_mc_version.sh)
```

`./tools.sh setup` asks only for the mod name, a short description, the GitHub
`owner/repo`, and the Minecraft/Fabric/Cloth/Mod Menu versions (each pre-filled
with a default — press Enter to accept). The mod id, Java package
(`com.<author>.<modid>`), main class, and author are derived automatically; it
then rewrites every `__PLACEHOLDER__` token and renames the package/resource
paths. Piping input (or accepting every default with Enter) works non-interactively.

The scaffolding is split into single-purpose scripts under `scripts/`:

- **`scripts/setup.sh`** — generate the project (tokens + path renames).
- **`scripts/setup_git.sh`** — init the repo, commit, create the `<mc>-staging` /
  `<mc>-main` branches, push, and apply the branch-protection ruleset via the
  `gh` CLI.
- **`scripts/setup_publish.sh`** — write the Modrinth / CurseForge ids into
  `.github/workflows/publish.yml` and flip `.github/active` to `true` to turn the
  CI workflows on (run once those projects exist).
- **`scripts/release.sh`** / **`scripts/create_mc_version.sh`** — release driver + new
  Minecraft-version-line creator (kept for the project's whole life).
- **`scripts/lib.sh`** — the central library every script (and `tools.sh`)
  sources: colors, logging, `run`, prompts, `cd_repo_root`. All scripts are
  bash 3.2-safe (macOS stock bash).

`./tools.sh setup` offers to run `./tools.sh setup_git` when it finishes. Requirements:
`git`, `perl`, and (for the ruleset step) the `gh` CLI.

### Placeholders it fills

| Token                                                                | Meaning                                                                  |
| -------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| `__MOD_ID__`                                                         | mod id (lowercase-hyphens); resource dirs, mixin json names, config name |
| `__MOD_NAME__`                                                       | display name                                                             |
| `__MOD_DESCRIPTION__`                                                | short description                                                        |
| `__PACKAGE__`                                                        | maven group == Java package (also the `src/**/java/<path>` dirs)         |
| `__MAIN_CLASS__`                                                     | main class name (`X` + `XClient`)                                        |
| `__AUTHOR__` / `__GITHUB_OWNER__` / `__GITHUB_REPO__`                | authorship + repo links                                                  |
| `__MC_VERSION__`                                                     | Minecraft version                                                        |
| `__LOADER_VERSION__` / `__LOOM_VERSION__` / `__FABRIC_API_VERSION__` | Fabric toolchain                                                         |
| `__CLOTH_CONFIG_VERSION__` / `__MODMENU_VERSION__`                   | config UI deps                                                           |
| `__MODRINTH_ID__` / `__CURSEFORGE_ID__`                              | publish targets                                                          |

Once you've run them, `scripts/setup.sh`, `scripts/setup_git.sh`, `scripts/setup_publish.sh`,
and this `README.md` are template-only — delete them (keep `tools.sh`,
`scripts/lib.sh`, `scripts/release.sh`, and `scripts/create_mc_version.sh`; you'll still use
`./tools.sh release`, `./tools.sh create_mc_version`, and `./tools.sh get_decomps`). Then
`./gradlew build`, add an icon at `src/main/resources/assets/<mod-id>/icon.png`,
optionally fetch the decompiled sources (`./tools.sh get_decomps`), and release
with `./tools.sh release` (it prompts for your GitHub PAT the first time).
