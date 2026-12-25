# LMP MC

Fabric mod integration for the reduced LMP client-preview surface.

- **Minecraft:** 26.4.1 (Fabric Loader 0.20.1, Fabric API 0.170.0+26.4.1, Loom 1.19.7)
- **Java:** 25
- **Mod id:** `lmp-mc`
- **Package:** `com.mmujtabamain.lmpmc`
- **Entrypoints:** `LmpMc`, `com.mmujtabamain.lmpmc.client.LmpMcClient`
- **Optional client config deps:** Cloth Config (`26.4.173`) + Mod Menu (`22.0.0-rc.3`)
  are `compileOnly`; dedicated servers and bare clients load without them.

## Wiring

- **Native core (ABI v3):** `com.mmujtabamain.lmpmc.natives.NativeLmp` declares the JNI surface,
  `NativeLoader` loads the staged host `liblmpjni`, and `CoreClient` / `CoreServer` are thin
  owner-thread wrappers that drain native outboxes/events/submissions into bounded Java queues.
  `CoreServer` also exposes `setTiming` / `advertiseTiming` wrappers over
  `lmp_server_set_timing` / `lmp_server_advertise_timing`.
- **Client events** come from immutable snapshots taken at the start of a vanilla send.
  At send return, `PreviewPacketFilter` dispatches registered serverbound packets on the
  client thread. The asynchronous capture worker is outside the publication path.
- **Publication** uses the LMP element-stream records. The vanilla action goes first, then
  `core.publish` queues the LMP `SUBMIT` record upstream on the ordered game TCP connection
  inside `lmp-netplay:lmp` framing and sends the matching `PREVIEW` to every granted subscriber
  on ordered TCP peer links. The core assigns the per-publisher, per-stream sequence. A newly
  subscribed viewer never needs to replay a previous click to receive the next one.
- **Reconciliation** is consumer-owned: one bounded `PacketReconciler` per play session. The key
  is `(publisher entity ID, stream, sequence)`. Successful application records the affected
  fields and immutable preview bytes. Vanilla updates maintain the latest authoritative
  values independently. An accepted verdict removes the packet without a second write.
  Rejection, client-side preview expiry, discard or route loss restores the current server
  values only for fields still owned by that packet. Explicit teleports take priority.
  LMP `VERDICT`, `COVERAGE` and `DISCARD` events filter late arrivals independently of the
  per-packet verdict; the core stores no preview or rollback state.
- **Server:** `ServerLmp` / `LmpServerSession` run one `CoreServer` per server run, connect and
  disconnect players, feed upstream `lmp-netplay:lmp` records from the typed play receiver on the
  server thread, poll validated `SUBMIT` submissions each tick and answer them with
  `ServerPreviewValidator` outcome checks and SHA-256 digest verdicts, derive player tracking
  interest from Fabric's `EntityTrackingEvents` (clientbound player spawn packets may be
  bundled, so packet capture is only a fallback), apply adaptive saving-based direct-preview
  admission (plus mesh/random mode support and caps), emit per-stream coverage at tick end,
  and drain outbox records to each player's `LmpPayload`. Stream 2, server relay and gameplay
  simulation are not wired.

## Minecraft event binding

Use this build on both clients and the server. Element streams 1, 3 and 4 are bound through
the LMP `SUBMIT`, `PREVIEW`, `VERDICT` and `COVERAGE` records carried inside the single
`lmp-netplay:lmp` payload (channel byte plus one LMP record). Tagged player actions select the
effect; the stream sizes are fixed by the core (40/12/123 bytes). Vanilla remains responsible
for all gameplay effects.

| Captured event | Peer preview |
| --- | --- |
| Move player | Position and rotation via vanilla interpolation on stream 1 |
| Use item, use on block, player action | Predicted block on stream 3 when the vanilla action sequence matches |
| Held slot, use, interaction, player action | Changed use flags and hands on stream 4 |
| Player input | Shift press or release, including when stationary |
| Punch | One main-hand attack animation per punch packet |
| Use item, use on block, interact | Interaction animation for the indicated hand |

Stream 4 retains the 123-byte status format. Discrete actions use a first byte of
`0x80` (sneak), `0x81` (stand), `0x82` (punch), `0x83` (main-hand use) or
`0x84` (off-hand use) followed by 122 zero bytes. A use packet can predict a swing
that vanilla declines. The server checks whether the corresponding handler actually
started a new swing. The client suppresses matching vanilla swing echoes while the
preview is pending. Damage, inventory changes and other side effects stay with vanilla.

The server polls each validated LMP `SUBMIT` for the player's preceding vanilla action and
answers with `lmp_server_verdict`. On the wire the LMP `VERDICT` record carries the stream,
publisher session, sequence, accepted flag and length-prefixed digest. An empty digest rejects
the preview. Success carries the SHA-256 digest of the checked submitted element so a different
peer payload cannot pass under that ID. The verdict contains no rollback state. Core events feed
the consumer policy: `PREVIEW` applies a provisional element, `VERDICT` confirms or restores it,
`COVERAGE` advances the watermark and `DISCARD` drops provisional state. Pending previews expire
client-side after eight seconds. No `lmp-netplay:seq` marker or `lmp-mc:verdict` payload is
registered.

To add a vanilla trigger for an existing effect, register its snapshot class in
`PreviewPacketFilter`. New types of effects also need an encoding, a client display
adapter and a server outcome check. All effects use the same pending packet queue.

## Settings

The Minecraft-free, thread-safe models (`com.mmujtabamain.lmpmc.config`) are validated and
persisted atomically as JSON under the Minecraft config directory:

- Client: `config/lmp-mc/client.json`
- Server (dedicated and integrated): `config/lmp-mc/server.json`

| Side | Setting | Type | Default | Range |
| --- | --- | --- | --- | --- |
| Client | `lmp` | bool | `true` | `true|false` |
| Client | `showHud` | bool | `true` | `true|false` |
| Client | `showServerHitboxes` | bool | `false` | `true|false` |
| Client | `sendingDelayMs` | int | `0` | `0..2000` |
| Client | `receivingDelayMs` | int | `0` | `0..2000` |
| Client | `peerSendingDelayMs` | int | `0` | `0..2000` |
| Client | `peerReceivingDelayMs` | int | `0` | `0..2000` |
| Server | `processingDelayMs` | int | `0` | `0..2000` |

Missing files use defaults; malformed JSON falls back to defaults; out-of-range integers are
clamped with a warning and wrong types keep the default with a warning. There is no legacy
`Mode` selector, `relayEnabled`, stream-2/adaptive operation, legacy per-player HUD overlay, or
Fzzy/Kotlin dependency.

The server processing delay is the server setting `processingDelayMs` in
`config/lmp-mc/server.json` (default `0`), changed with
`/lmp-config server processingDelayMs <0..2000>` by an operator/gamemaster or the server
console. It holds every player's inbound packets for that many milliseconds before the server
reads them and updates/advertises the native server timing live. On join and whenever it changes,
the server sends the value to modded clients for the HUD (`srv <ms>ms`).

### Cloth Config / Mod Menu

When Cloth Config (`cloth-config`) is loaded, Mod Menu opens the LMP MC screen built by
`ModConfig` with all seven client options, labels and tooltips from `en_us.json`. Saving the
screen applies each value to the live model immediately, writes `client.json`, and updates
runtime state without rejoining. Existing `client.json` files without the peer delay keys load
zero for both peer delays. Bare clients without Cloth Config still use the command below.

### `/lmp-config` commands

- `/lmp-config client [setting] [value]` works on the client with tab completion even without
  Cloth Config. Setting names are suggested after `client`; after a boolean setting the value
  suggestions are `true/false/on/off`, and after a delay setting they are presets within
  `0..2000` (`0`, `50`, `100`, `250`, `500`, `1000`, `2000`). Values accept
  `true/false/on/off/1/0` for booleans and `0..2000` for delays; invalid values are refused with
  a message and do not change the setting. Changes apply live and save immediately.
- `/lmp-config server [setting] [value]` is completed locally by the client (setting names plus
  the same value suggestions) and forwarded as an `lmp-config server ...` server command; the
  server also registers `/lmp-config` for console/direct use with server-side suggestions. It
  requires gamemaster/op permission on the server side, supports the console, validates/clamps
  the same `0..2000` range, saves `server.json` immediately, and applies timing live.
  Client-typed commands cannot bypass the server-side permission check.

## Top-bar HUD

When `showHud` is true (default), `ClientHud` draws a compact centered top bar in-game through
`HudElementRegistry`: LMP on/off, the server-confirmed `processingDelayMs` (`srv 100ms`, synced
from the server via `lmp-mc:server-delay`), client game-connection and peer-link in/out delays,
live links/routes (`core.links()` / `core.grants()`), observations published/dropped, inbound
records, core events and failure count. Counts are sampled on the client thread; rendering never
throws into the frame loop. Toggle it with `/lmp-config client showHud false` or the Cloth
Config screen. The top bar and `showServerHitboxes` remain independent of the `lmp` preview
toggle.

## Simulated delays

`com.mmujtabamain.lmpmc.net.DelayHandler` is a Minecraft-free Netty `ChannelDuplexHandler`
named `lmp_mc_delay`. It holds inbound and outbound messages independently with live delay
suppliers, FIFO order per direction, monotonic due times, and no jitter. A live shrink to zero
never reorders messages behind earlier ones; negative supplier values clamp to zero; removing
the handler cancels scheduled releases and releases held buffers.

- **Client game connection:** installed once at the head of the play `Connection` pipeline on
  join, with live `receivingDelayMs` inbound and `sendingDelayMs` outbound. These two settings
  apply only to the game/server connection. It stays installed while `lmp=false`; delays
  simulate the connection independently of the LMP preview toggle. Null/in-memory/duplicate
  installs are ignored.
- **Direct peer links:** `PeerLinkManager` installs the same delay stage first in each direct
  peer-link pipeline, with live `peerReceivingDelayMs` inbound and `peerSendingDelayMs` outbound
  from the client settings. Peer delays are separate from the game/server connection delays.
  The default constructor keeps the existing no-delay behavior for tests.
- **Server:** an inbound `DelayHandler` using live `processingDelayMs` is installed at the head
  of every player connection on join, independent of native availability; null/in-memory/
  duplicate installs are ignored. `LmpServerSession.applyTiming` sets server wait to `50000`
  microseconds (about 50 ms) and processing delay to `ms * 1000` microseconds on session start
  and on every `processingDelayMs` change, advertising the new timing when it changes.

### Capture seam ordering (read-only, undelayed)

The packet capture seam itself remains strictly read-only and never delays, mutates, cancels
or reorders packets. Because the delay stage sits at the pipeline head:

- Client **outbound** capture runs in `Connection.send` HEAD before the outbound delay stage,
  so it sees sends before outbound delay.
- Client **inbound** capture runs at `Connection.channelRead0` after the inbound delay stage,
  and server capture (both directions) runs after the server's inbound delay stage, so inbound
  capture sees packets after the inbound delay.
- Direct **peer-link** delay is on separate peer connections and is outside capture entirely.

## Blue server-hitbox boxes

`ServerHitboxRenderer` runs on the client tick when `showServerHitboxes` is true and uses
Minecraft's per-tick `Gizmos` to draw cyan (`0xFF00E5FF`, stroke `2f`) boxes for tracked remote
players that are not local and not invisible to the local player. The box is placed at the
server-confirmed pose using `player.getPositionCodec().getBase()` offset from the displayed
position via the pure `ServerHitboxGeometry` helper, and uses the server-confirmed pose
dimensions when a preview policy is active so a previewed crouch/swim does not resize the
server box early. While a preview moves the display ahead, the box stays on the authoritative
server position; authoritative movement replacement (including `onMoveVehicle`) keeps the
position-codec base in sync. This works with LMP on or off and with native unavailable, and never
throws into the tick loop.

## LMP on/off toggle (`lmp`)

`lmp` applies live without rejoining and all state changes happen on the client owner thread.
One native client core/session is created per play join and kept across toggles so server
session identity and later HELLO mode updates continue to work.

- **On disable:** active previews/overlays are restored/cleared immediately through
  `PreviewPolicy.onModeChange()`; local observation publishing stops; inbound LMP payloads and
  peer preview events are ignored/dropped; preview hooks resolve to a null policy so vanilla
  handles authoritative packets; peer links/listener are closed and dials/traffic are
  suppressed; the core mode is set to `0` so the next HELLO revokes/clears server grants.
  Logs the transition.
- **On enable:** the peer listener is recreated with a fresh port if closed, the core mode is
  set back to `MODE_PEERS` (adaptive) with the current/new peer port, and observations/apply
  resume as the server re-grants on following ticks. No rejoin is needed.
- **Fail closed:** a missing native library or failed peer listener leaves LMP off. Repeated
  toggles, toggling while a preview is active, before welcome, during respawn/world change or
  disconnect, and commands while off do not leak links/handles, apply previews, or crash.
- `showServerHitboxes` and the delay settings are independent and continue to work while
  `lmp=false`.

### Adaptive direct-preview admission

With `lmp=true` the client advertises `MODE_PEERS` (adaptive). Each client reports its measured
server RTT via `clientSetRtt` (fed from Minecraft player latency once per tick) and the C3 direct
core sends `RTT_REPORT`. The server introduces interested pairs, waits for a successful direct
probe measurement, then grants a route only when the expected saving is at least `enterSaving`
(10 ms):

`publisher_rtt/2 + serverWait + processingDelay + subscriber_rtt/2 - direct_rtt/2`

Caps are enforced per publisher/subscriber. Raising `processingDelayMs` (or either endpoint's
server RTT) therefore makes an otherwise borderline pair eligible and a direct peer route is
granted as soon as its probe completes; lowering it below the threshold stops new grants.
`MODE_MESH` / `MODE_RANDOM` remain understood by the server policy for explicit tests, but the
mod itself uses adaptive mode (`MODE_PEERS`). Server relay is not used.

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

Automated tests include `DelayHandlerTest`, `SettingsTest`, `ConfigSurfaceTest`,
`ServerHitboxGeometryTest`, toggle/session wiring tests, peer-loopback delay tests, preview
policy restore-on-disable coverage, and all existing capture/protocol-coexistence tests.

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
- Alice and Bob are written to `run/server/ops.json` as level-4 operators on launch, so
  `/lmp-config server …` works from either client's chat.

Individual runs are also available: `./gradlew runServer`, `./gradlew runClientAlice`,
`./gradlew runClientBob` (accept the EULA in `run/server/eula.txt` first).

## Manual verification still required

Automated tests do not launch Minecraft or accept the Minecraft EULA. These items require an
in-game pass:

1. Cloth Config / Mod Menu screen appearance (requires installing optional Cloth Config +
   Mod Menu on the client) and immediate apply/save of all seven client fields, plus
   `/lmp-config` tab completion (setting names and values) with and without Cloth Config.
2. Visual cyan server-hitbox boxes at the authoritative server pose while preview display
   moves ahead, during vehicle movement, and with `lmp=false`.
3. Top-bar HUD: `showHud` toggle, centered bar/readability, synced `srv <ms>ms` update after
   `/lmp-config server processingDelayMs`, and live delay/link/route/preview counters.
4. A two-client LAN/loopback playtest against a modded Fabric server with `buildNative` staged:
   movement stream 1 preview before the server packet, no rewind on delayed older results,
   and direct correction on rejection, expiry or revocation.
5. Literal block-state stream 3 preview with no neighbor/redstone/sound/particle/block-entity
   effects, and direct reversion on a rejected or overridden placement.
6. Status stream 4 living flags and hands, stationary Shift press/release, repeated punches
   and both use hands. Check for a single swing per click with a one-second server delay.
7. Live `lmp` toggling without rejoin (off restores previews/links and server grants; on
   re-grants without rejoining), repeated toggles, and toggles during respawn/world change/
   disconnect.
8. Simulated delay changes live with separate controls for the game/server connection
   (`sendingDelayMs`, `receivingDelayMs`) and direct peer links (`peerSendingDelayMs`,
   `peerReceivingDelayMs`), plus server `processingDelayMs` + advertised timing, including
   shrinking to zero and disconnect cleanup.
9. Disconnect/respawn/world-change/link-loss cleanup across repeated joins without leaked links or
   native handles; LMP disabled or native absent behaves like vanilla.

Runtime diagnostics are logged on session start/stop with publish/drop/inbound/peer/outbound/tick
failure counters, and are exposed through `ClientLmp`, `ServerLmp` and `LmpServerSession` metric
accessors.
