# LMP MC

Fabric mod integration for the reduced LMP client-preview surface.

- **Minecraft:** 26.4.1 (Fabric Loader 0.20.1, Fabric API 0.170.0+26.4.1, Loom 1.19.7)
- **Java:** 25
- **Mod id:** `lmp-mc`
- **Package:** `com.mmujtabamain.lmpmc`
- **Entrypoints:** `LmpMc`, `com.mmujtabamain.lmpmc.client.LmpMcClient`
- **Bundled config deps:** Cloth Config (`26.4.173`) + Mod Menu (`22.0.0-rc.3`)

## Wiring

- **Native core (ABI v2):** `com.mmujtabamain.lmpmc.natives.NativeLmp` declares the JNI surface,
  `NativeLoader` loads the staged host `liblmpjni`, and `CoreClient` / `CoreServer` are thin
  owner-thread wrappers that drain native outboxes/events into bounded Java queues.
- **Client:** `ClientLmp` owns one `LmpClientSession` per play join. It registers
  `lmp-netplay:lmp` and `lmp-netplay:seq`, starts a direct `PeerLinkManager` listener before
  HELLO, publishes local movement/status/predicted-block observations (streams 1/3/4) through
  `publish_covered` plus upstream `lmp-netplay:seq`, drains peer events/dials/hangups on the
  client thread, and maps core events into `PreviewPolicy`.
- **Client apply:** `ClientPreviewHooks` and the client mixins implement direct remote movement
  snap/head/flags, literal block apply (`UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE` only), status
  living-flags/hand-stack setters, authoritative replacement barriers, and coverage/expiry/route
  loss restoration. Local player state is never written.
- **Server:** `ServerLmp` / `LmpServerSession` run one `CoreServer` per server run, connect and
  disconnect players, feed upstream LMP records from captured snapshots on the server thread,
  track minimal player tracking interest from AddEntity/RemoveEntities packets, apply a
  deterministic mesh/random grant/introduction rule, emit per-stream coverage at tick end, and
  drain outbox records to each player's `LmpPayload`. Stream 2, relay, gameplay simulation and
  config UI are intentionally not wired.

## Native staging and tests

```sh
# From examples/mc-mod: build the host library into build/native/<platform>/
./gradlew --offline buildNative
# Then compile/test everything (native tests skip gracefully if not staged):
./gradlew --offline build
```

`NativeLoader` searches, in order: `-Dlmp.native.path=<file>`, `-Dlmp.native.dir` /
`-DlmpNativeDir` / Gradle `-PlmpNativeDir`, `LMP_NATIVE_DIR`, and
`build/native/<platform>/liblmpjni.*` relative to the working directory or parent. A missing,
unloadable or ABI-mismatched library logs a clear warning and disables preview; gameplay stays
vanilla.

From the repository root, also run:

```sh
./tools/test_protocol.sh
protocol/ffi/build_native.sh examples/mc-mod/build/native auto
javac -d /tmp/lmp-ffi-smoke protocol/ffi/smoke/NativeLmp.java
java --enable-native-access=ALL-UNNAMED -cp /tmp/lmp-ffi-smoke \
  -Dlmp.native.path=examples/mc-mod/build/native/macos-aarch64/liblmpjni.dylib \
  com.mmujtabamain.lmpmc.natives.NativeLmp
```

## Local demo

Needs JDK 25 and a local Minecraft EULA acceptance (the launcher never accepts it for you).
Read the [Minecraft EULA](https://aka.ms/MinecraftEULA); if you agree, create `run/server/eula.txt`
containing `eula=true`, then run `./run_demo.sh` from this directory (or from the repository root as
`examples/mc-mod/run_demo.sh`). It builds and stages the host native core, starts a loopback-only
offline server on `127.0.0.1:25565`, and launches offline clients Alice and Bob tiled side by side
on the primary display. Press Ctrl+C to stop; logs are under `run/demo/`.

- `./run_demo.sh --cached` runs Gradle offline and skips asset downloads.
- `./run_demo.sh --trace` packs the server and both client logs into
  `run/demo/lmp-trace.tar.gz` on exit.

Individual runs are also available: `./gradlew runServer`, `./gradlew runClientAlice`,
`./gradlew runClientBob` (accept the EULA in `run/server/eula.txt` first).

## Manual verification still required

Automated tests do not launch Minecraft or accept the Minecraft EULA. A two-client LAN/loopback
playtest against a modded Fabric server with `buildNative` staged is still manual:

1. Movement stream 1 preview before the server packet, direct replacement on authoritative
   movement with no interpolation, and direct restoration on coverage/expiry/revocation.
2. Literal block-state stream 3 preview with no neighbor/redstone/sound/particle/block-entity
   effects, and direct reversion on a rejected or overridden placement.
3. Status stream 4 living flags/hand stacks (over-60-byte stacks omitted) and no health/inventory
   changes.
4. Disconnect/respawn/world-change/link-loss cleanup across repeated joins without leaked links or
   native handles; LMP disabled or native absent behaves like vanilla.

Runtime diagnostics are logged on session start/stop with publish/drop/inbound/peer/outbound/tick
failure counters, and are exposed through `ClientLmp`, `ServerLmp` and `LmpServerSession` metric
accessors.
