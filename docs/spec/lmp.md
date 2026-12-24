# LMP wire specification, version 3

This is the normative description of the Latency Masking Protocol (LMP) on the wire: what a
conforming implementation sends, accepts and refuses. The design and its reasoning are in
[../plan/plan.lmp.md](../plan/plan.lmp.md); the working guide is [../lmp.md](../lmp.md). The
implementation lives in C3 under `protocol/src`: the profile-neutral core (`lmp`), the full
discovery profile (`lmp_full`, in `protocol/src/full`) and the direct-preview profile used by
the Minecraft integration. Conformance vectors (section 12) are generated from the C3 codec.

The key words MUST, MUST NOT, SHOULD and MAY are used as in RFC 2119.

## 1. Roles and paths

- The **server** is the only authority. Confirmed state comes only from server messages.
- A **client** holds one **upstream** connection to the server and zero or more **peer links**
  to other clients.
- A **publisher** sends each operation upstream first. When it holds a **grant** (a directed
  permission) to a subscriber, it MAY also send a **preview** of the operation over the peer
  link to that subscriber.
- A **subscriber** shows a preview only as a guess, and settles it when the server's decision
  or coverage arrives (section 7).
- No peer forwards another publisher's operation. A peer MUST NOT send any record that carries
  authority (section 11).

## 2. Identities and numbers

| Name | Width | Meaning |
| --- | --- | --- |
| session | u64 | Issued by the server at every join, fresh each time; never reused within a run |
| player | u32 | The application's id for the player behind a session |
| stream | u64 | An ordering and reconciliation context with one fixed policy |
| group | u64 | An authorized audience; an authorization scope only |
| generation | u64 | Changes whenever a membership changes; stale generations invalidate grants |
| sequence | u64 | Per publisher and stream, starting at 1, strictly increasing |
| revision | u64 | Server order of committed events within an ordered stream |
| grant, pair | u64 | Server-issued ids of a route and of a paired introduction |

An operation is identified by (publisher session, stream, sequence). A copy that arrives both
directly and through the server MUST be applied once.

Durations in fields are microseconds when the field name ends in `us`, milliseconds when it ends
in `ms`. Ports are u16, IPv4 addresses u32 in network order.

## 3. Record codec

Every record is an envelope followed by a body:

| Offset | Field | Width |
| --- | --- | --- |
| 0 | type | u8 (section 4) |
| 1 | flags | u8 (meaning per type; 0 unless stated) |
| 2 | body length | u16 |
| 4 | body | `body length` bytes, laid out by the type's schema |

All integers are big-endian. A schema is a string of letters, one per field, in order:

| Letter | Encoding |
| --- | --- |
| `b` | u8 |
| `h` | u16 |
| `w` | u32 |
| `q` | u64 |
| `p` | payload: u16 length, then that many bytes; length at most 1024 (`MAX_PAYLOAD`) |
| `l` | list: u8 count, then count × u64; count at most 16 (`MAX_LIST`) |

A whole record MUST NOT exceed 1200 bytes (`PACKET_CEILING`).

An encoder MUST refuse a record whose field value does not fit its width, whose payload or list
is over its bound, or whose size would exceed the ceiling. A decoder MUST reject, before acting
on any field, a record that:

1. is shorter than 4 bytes or longer than 1200;
2. has type 0 or an unknown type;
3. arrives on a channel other than its type's channel (section 5);
4. has a body length different from the bytes that follow the envelope;
5. ends inside a field, or has a payload over 1024 bytes or a list over 16 entries;
6. has bytes left over after the last field.

Values are unsigned: a `q` field carries the full 64-bit range, and comparisons are unsigned.

## 4. Record types

Codes are fixed; a new type gets a new code. "Ch" is the channel (section 5).

| Code | Type | Schema | Ch | Fields |
| --- | --- | --- | --- | --- |
| 1 | HELLO | `bhw` | 3 | mode (1 relay, 2 peers), peer port, client tag |
| 2 | WELCOME | `qwwh` | 3 | session, player, observed IPv4, observed port |
| 3 | SUBSCRIBE | `qbq` | 3 | group, role, request id |
| 4 | SUBSCRIPTION | `qbqb` | 3 | group, role, generation, status |
| 5 | UNSUBSCRIBE | `qb` | 3 | group, role |
| 6 | STREAM | `qbhl` | 3 | stream, policy, payload bound, permitted groups |
| 7 | BASELINE_BEGIN | `qqqw` | 3 | stream, revision, generation, total length |
| 8 | BASELINE_CHUNK | `qhp` | 3 | stream, index, bytes |
| 9 | BASELINE_END | `qqh` | 3 | stream, revision, chunk count |
| 10 | COVERAGE | `qqq` | 3 | stream, publisher session, covered-through sequence |
| 11 | RECOVERY | `qqqb` | 3 | stream, generation, last applied revision, reason |
| 12 | DISCOVER | `qbl` | 3 | request id, count, excluded sessions |
| 13 | CANDIDATES | `ql` | 3 | request id, (candidate, group) pairs |
| 14 | PROBE_ASK | `qq` | 3 | candidate session, group |
| 15 | INTRODUCTION | `qqwhwb` | 3 | pair, partner session, IPv4, port, expiry ms, initiator (1/0) |
| 16 | PROBE_DONE | `qqwb` | 3 | pair, partner session, rtt us, ok (1/0) |
| 17 | ADMIT_ASK | `qqqwq` | 3 | request id, recipient, group, estimated saving us, replaced grant |
| 18 | ADMIT_OFFER | `qqqw` | 3 | request id, publisher, group, estimated saving us |
| 19 | ADMIT_REPLY | `qb` | 3 | request id, accept |
| 20 | GRANT | `qqqqqqw` | 3 | grant, publisher, subscriber, group, publisher gen, subscriber gen, lease ms |
| 21 | GRANT_TRANSFER | `qqqq` | 3 | old grant, new grant, new group, new publisher gen |
| 22 | REVOKE | `qb` | 3 | grant, reason |
| 23 | RENEW | `l` | 3 | grants |
| 24 | RELEASE | `qb` | 3 | grant, reason |
| 25 | SERVER_TIMING | `qww` | 3 | stream, server wait us, processing delay us |
| 26 | RTT_REPORT | `w` | 3 | rtt to the server us |
| 27 | PEER_TIMING | `qw` | 3 | session, its rtt to the server us |
| 28 | PEER_HELLO | `qqqb` | 3 | pair, sender session, partner session, role |
| 29 | SUBMIT | `qqqp` | 4 | session, stream, sequence, payload |
| 30 | CANONICAL | `qbqqqp` | 4 | revision, outcome, session, stream, sequence, payload |
| 31 | REJECT | `qqqh` | 4 | session, stream, sequence, reason |
| 32 | RESYNC | `qq` | 4 | stream, resolved-through sequence |
| 33 | PREVIEW | `qqqqp` | 2 | grant, publisher session, stream, sequence, payload |
| 34 | RELAY | `qqqp` | 2 | publisher session, stream, sequence, payload |
| 35 | PROBE | `qqq` | 2 | pair, nonce, sender timestamp |
| 36 | PROBE_REPLY | `qqq` | 2 | pair, nonce, echoed timestamp |
| 37 | REPORT | `qqww` | 3 | grant, matched count, mean lead us, useful count |
| 38 | PLAYER | `qwb` | 3 | session, player, present (section 4.1) |

### 4.1 Codes in fields

| Field | Values |
| --- | --- |
| policy | 0 AUTHORITATIVE, 1 SPECULATIVE, 2 LATEST_STATE, 3 COVERED |
| role | 1 publish, 2 subscribe |
| SUBSCRIPTION status | 0 ok, 1 denied, 2 removed |
| REVOKE / RELEASE reason | 1 session ended, 2 membership changed, 3 released, 4 moved, 5 lease expired, 6 replaced |
| HELLO mode | Bits: 1 relay (server-relayed previews), 2 peers (direct links); direct-preview profile only: 4 mesh, 8 random (section 9.7), 16 decided operations (section 9.8) |
| PLAYER present | 0 the session is gone, else bit 1 present; direct-preview profile only: bit 2 understands decided operations (section 9.8) |
| HELLO client tag | The client's caps: outgoing << 16, incoming << 8, physical links |

### 4.2 PREVIEW flags

Bit 7 (0x80) marks a COVERED batch (section 7.2). The low seven bits are then the element size
in bytes (1 to 127), and the payload holds `n` whole elements for sequences
`sequence − n + 1 … sequence`, oldest first. A payload that is not a whole number of elements
MUST be dropped. Previews of other policies carry flags 0 and one operation's payload.

## 5. Channels

| Channel | Carries | Delivery the binding MUST provide |
| --- | --- | --- |
| 0 | Application input (the binding's own codec) | Unreliable or reliable, per the application |
| 1 | Application snapshots (the binding's own codec) | Unreliable or reliable, per the application |
| 2 | PREVIEW, RELAY, PROBE, PROBE_REPLY | Unreliable or reliable; late copies are tolerated |
| 3 | Control records | Reliable and ordered |
| 4 | SUBMIT, CANONICAL, REJECT, RESYNC | Reliable and ordered |

A record on the wrong channel is invalid (section 3, rule 3).

## 6. Session and membership

1. A client sends HELLO as its first LMP record. The server MUST NOT send LMP records to a
   connection before its HELLO. A later HELLO on the same session changes only its mode, peer
   port and caps (settings changed while connected); the server answers nothing, and when the
   peers bit is gone it revokes the session's grants (reason 3) and drops its pending pairs.
2. The server answers WELCOME with a fresh session, then STREAM for each stream the client may
   use, its SUBSCRIPTIONs, SERVER_TIMING and a PLAYER record for every other present session
   (and tells the others about the new one).
3. A SUBSCRIPTION with status 0 carries the membership generation. Grants name the generations
   they were issued for; a change of generation invalidates them (section 9.5).
4. On disconnect the server revokes the session's grants (reason 1), removes it from every
   group (SUBSCRIPTION status 2 to those concerned) and sends PLAYER with present = 0.

## 7. Delivery policies and settlement

### 7.1 SPECULATIVE, AUTHORITATIVE, LATEST_STATE

The publisher SUBMITs on channel 4. The server answers with CANONICAL in revision order (outcome
accept or transform) or REJECT; the publisher gets its own decision once. A subscriber applies a
preview provisionally and settles it on the matching CANONICAL or REJECT. AUTHORITATIVE streams
are never previewed. LATEST_STATE keeps only the newest canonical value. Revision gaps lead to
RECOVERY and a baseline (BASELINE_BEGIN, CHUNK…, END; at most 64 KiB, discarded after 5 s if
incomplete).

### 7.2 COVERED

For small, frequent operations (movement, block-state deltas and player status). There is no
per-operation decision.

- The publisher sends each operation upstream (the binding defines how) and, on each grant,
  a COVERED PREVIEW batch with the newest elements (the reference sends the newest 3).
- The server sends COVERAGE (stream, publisher, c) once its authoritative state for that
  publisher includes everything up to sequence c, and after that state on the same ordered path.
- A subscriber stores each element once by sequence. Elements at or below the latest coverage
  are late and MUST be ignored. Duplicates MUST NOT extend deadlines.
- COVERAGE c settles every sequence ≤ c, whether the server applied, skipped or discarded it.
- An element not settled within the expiry window (1 s by default) is dropped.

## 8. Budgets and timers

Defaults of the reference and the Minecraft profile; a deployment MAY tune them.

| Name | Default |
| --- | --- |
| Outgoing routes per client | 4 |
| Incoming routes per client | 4 |
| Physical peer links per client | 8 |
| Introductions in flight per client | 2 |
| Saving needed to enter a route | 10 ms |
| Probe timeout (introduction expiry) | 3 s |
| Probes per measurement, spacing | 3, 100 ms |
| Measurement considered stale after | 30 s |
| Grant lease, renewed every | 30 s, 10 s |
| Idle route demoted after | 30 s |
| Preview expiry | 1 s |

## 9. Routes

### 9.1 Introduction

The server picks a candidate pair: relevant to each other (the application decides relevance),
within both clients' caps and within the probe budget. It sends INTRODUCTION to both sides with
the same pair id, the other side's session and endpoint (the IPv4 address the server observes
on the upstream connection and the peer port from HELLO) and the expiry. Exactly one side has
initiator = 1: the lower session id. The initiator opens the peer link; the other side waits.
An existing link between the two is reused and only re-measured.

### 9.2 Peer hello

Right after a peer link opens, each side MUST send PEER_HELLO (pair, its own session, the
expected partner session, role). A receiver MUST drop the link when the hello does not name a
live introduction, when the sender is not the introduced partner, or when the partner field is
not its own session. Before a valid hello, every other record on the link MUST be dropped. A
link with no valid hello by the introduction's expiry MUST be closed.

### 9.3 Measurement

The initiator sends 3 PROBEs, 100 ms apart, each with a fresh nonce and its send time; the other
side answers each with PROBE_REPLY echoing pair, nonce and timestamp. With 3 replies the
round-trip time is the median of the samples, with 2 their mean; fewer by the expiry is a
failure. The initiator sends PROBE_DONE (pair, partner, rtt, ok) upstream.

### 9.4 Admission and grants

The server estimates the one-way saving of the direct path from publisher P to subscriber S:

    saving = rtt(P, server)/2 + server wait + processing delay + rtt(server, S)/2 − rtt(P, S)/2

and grants a route when the saving is at least the entry threshold (10 ms) and both caps allow
it. The full reference asks the recipient first (ADMIT_ASK, ADMIT_OFFER, ADMIT_REPLY); the
direct-preview profile (section 9.7) grants directly. GRANT goes to both sides. Each direction
is a separate grant; both directions share one link.

### 9.5 Leases and revocation

The publisher renews its grants with RENEW (a list of grant ids) every 10 s; the server extends
each lease by 30 s and revokes a grant whose lease lapses (reason 5). The server MAY revoke a
grant at any time; it MUST when the publisher and subscriber stop being relevant to each other
(reason 2), when either session ends (reason 1), or on a membership change. A publisher MAY
RELEASE a grant it no longer wants. GRANT_TRANSFER moves a grant to a new group without a new
link or probe. After REVOKE the publisher MUST stop sending on it, and the subscriber MUST drop
the publisher's stored previews.

### 9.6 Preview authorization and display

A subscriber MUST accept a PREVIEW only if all of these hold:

1. the grant id is a grant it holds, with itself as subscriber;
2. the record's publisher session is the grant's publisher;
3. the link it arrived on was bound by PEER_HELLO to that publisher's session;
4. the subscriber's membership generation equals the grant's subscriber generation;
5. the policy matches the stream (COVERED batches carry flag 0x80).

Previews failing these checks MUST be dropped; a preview on a grant revoked within the last
second MAY be dropped without counting it as an error (it was in flight).

Display rule: the subscriber shows confirmed state plus the newest unexpired, unsettled preview
(for COVERED, the newest element above coverage). When newer confirmed state arrives, the newer
of the two is shown; a preview older than what the server has confirmed is never shown.

### 9.7 Profiles

- **Full (reference, `protocol/src` + `protocol/src/full`)**: everything in this document, including discovery
  (DISCOVER, CANDIDATES, PROBE_ASK), admission rounds, adaptive selection and REPORTs.
- **Direct-preview (core profile, `protocol/src/direct.c3`)**: the server decides interest (the application tells it
  who is relevant to whom), introduces relevant pairs itself and grants without an admission
  round. Each publisher has one group whose id is its session; STREAM lists no groups.
  COVERED streams are registered with a fixed element size and payload bound; the Minecraft
  binding registers streams 1 (movement), 3 (single block-state delta) and 4 (player status),
  with their element layouts in 10.3. Stream 2 carries decided operations (9.8) and exists only
  when both sides offer it; the Minecraft binding neither registers nor offers stream 2. The
  server is matchmaker and authority only: it authorizes membership and interest, introduces
  pairs, issues and revokes routes, tracks COVERED coverage and emits COVERAGE, and never
  simulates gameplay or computes previewed states. The subscriber's HELLO mode picks the grant rule: peers alone
  (adaptive) needs the saving of 9.4; with bit 8 (random) any reachable pair is granted within
  the caps; with bit 4 (mesh) every reachable pair is granted, caps aside. With bit 1 (relay) the
  server forwards each publisher's action element to the subscriber as RELAY (flags as in 4.2)
  on receipt; relayed previews are settled by COVERAGE like direct ones. The server MAY pause
  LMP: it then revokes every grant (reason 3) and introduces nothing until resumed. A
  direct-preview client MUST still enforce sections 9.2, 9.3 and 9.6 in full.

### 9.8 Decided operations (direct-preview profile)

Stream 2, SPECULATIVE, carries discrete actions that need an answer each. It exists between a
client that set HELLO bit 16 and a server that announced it with STREAM; anyone else never
receives it. There is no baseline and no RECOVERY: an operation is an event, not state.

- **Publish.** SUBMIT (session, 2, sequence, payload of 1 to 64 bytes) goes upstream immediately
  before the application's own message that performs the action, on the same ordered path. It
  names that message and MUST NOT be executed. The same payload goes as a PREVIEW with flags 0
  on every grant whose subscriber set PLAYER bit 2. Sequences rise by one per publisher.
- **Relay.** The server forwards the payload as RELAY (stream 2, flags 0) to interested
  subscribers in relay mode. Direct and relayed copies are one operation.
- **Decide.** The server answers each SUBMIT once, in order, to every interested subscriber and
  the publisher. CANONICAL (accepted) goes immediately before the server handles the application
  message, so every result follows it on the same ordered path; an accepted operation MAY have
  no result. REJECT says it will not be handled: a SUBMIT whose message never came is rejected
  when the next one arrives.
- **Complete.** COVERAGE (stream 2, publisher, sequence) goes to the subscribers once every result
  of the accepted operations up to that sequence has been sent. It is not movement coverage.
- **Receive.** A preview passes section 9.6, except that its flags are 0. A subscriber shows each
  (publisher, sequence) at most once, and never one at or below the newest settled sequence, so
  the server MAY win the race. It settles on CANONICAL, REJECT, 5 s without either, loss of the
  membership or a mode change, and keeps at most 32 pending per publisher. Between CANONICAL and
  COVERAGE (or 5 s) the subscriber MUST NOT play again a result it already showed for that
  operation, and plays any it did not. At COVERAGE, state the server did not confirm gives way to
  the server's. After REJECT or expiry it is taken back at once.
- The payload is the publisher's request, never its result. The subscriber works the result out
  itself under the application's own rules and MUST take the acting player from the preview's
  session, never from the payload.

## 10. Transport bindings

### 10.1 ENet (reference)

- Five ENet channels map one to one to section 5. Channel 2 is sent unsequenced and unreliable,
  channels 3 and 4 reliable.
- Upstream connect data is `VERSION` = 0x4c4d5003. Peer links use a separate ENet host and
  connect data `PEER_VERSION` = 0x4c4d5083; a host MUST refuse connect data of the other kind.
- Each ENet packet holds exactly one record.

### 10.2 Minecraft

- **Upstream**: a custom payload `lmp-netplay:lmp` in the play phase, both directions,
  holding one channel byte then the record bytes (at most 1200). The game connection is TCP,
  so every channel is reliable and ordered.
- **Streams**: the Minecraft binding registers COVERED streams 1 (movement, element size 40,
  payload bound 3 × 40), 3 (single block-state delta, element size 12, payload bound 3 × 12)
  and 4 (player status, element size 123, payload bound 3 × 123). It does not register or offer
  stream 2; clients omit HELLO bit 16 (`MODE_OPERATIONS`) and servers omit PLAYER bit 2
  (`PRESENT_OPERATIONS`).
- **Operations**: vanilla packets carry gameplay operations. For a COVERED state change the
  triggering vanilla packet goes upstream first. A serverbound payload `lmp-netplay:seq`
  follows it and gives the stream id, sequence and element to relay:
  `stream id (u8) | sequence (varlong) | element length (varint, 1..127) | element bytes`
  (at most 1+10+1+127 bytes). The server associates it with the publisher session and stream; it
  does not decode or simulate the element. The server's coverage for a player and stream is the
  highest sequence it had received for that stream when vanilla last evaluated that player for
  its viewers (every second tick, not every tick), sent after that update. A decided operation's
  SUBMIT goes right before its vanilla packet instead.
- **Peer links**: TCP on the game's own Netty event loops, framed with the game's varint-21
  length prefix. The dialer first sends the 4-byte `PEER_VERSION`; the acceptor MUST close a
  link that starts with anything else. Each later frame is one channel byte then one record.
- **Relevance**: the server's entity tracking. When player A starts tracking player B, A becomes
  B's subscriber; when tracking stops, the subscription and any grant go.

### 10.3 Minecraft COVERED elements

Streams 1, 3 and 4 have fixed element sizes. A receiver MUST drop an element whose size does not
match its stream and shorter elements. Stream 1 additionally rejects non-finite coordinates or
angles.

#### Stream 1: movement (40 bytes)

The Minecraft movement COVERED element starts with a 40-byte big-endian prefix.

| Offset | Field | Type |
| --- | --- | --- |
| 0 | x, y, z | 3 × f64 |
| 24 | yaw, pitch, head yaw | 3 × f32 (degrees) |
| 36 | flags: 1 on ground, 2 sneaking, 4 sprinting, 8 swimming, 16 elytra | u8 |
| 37 | reserved, 0 (an arm-swing counter in older clients) | u8 |
| 38 | reserved, 0 | u16 |

A receiver MUST drop shorter elements and non-finite coordinates or angles, and ignore any bytes
after the prefix (older clients put predicted blocks there).

#### Stream 3: block-state delta (12 bytes)

One literal block-state change at one block position; no neighbour updates, block entity data,
events, sounds or particles.

| Offset | Field | Type |
| --- | --- | --- |
| 0 | block position (`BlockPos.asLong`) | u64 |
| 8 | block-state registry id (`Block.getId(state)`) | u32 |

The receiver validates the block-state registry id against its registry and drops invalid or
unknown ids. Block states with block entities are excluded on both publish and receive.

#### Stream 4: player status (123 bytes)

Minimal remote display status: using-item flags and the two hand stacks.

| Offset | Field | Type |
| --- | --- | --- |
| 0 | living flags (bit 0 using item, bit 1 offhand using) | u8 |
| 1 | main-hand length `n` (0 = no preview, 1..60 = following bytes) | u8 |
| 2 | main-hand `ItemStack.OPTIONAL_STREAM_CODEC` bytes | 60, padded/unused after `n` |
| 62 | off-hand length `n` (0 = no preview, 1..60 = following bytes) | u8 |
| 63 | off-hand `ItemStack.OPTIONAL_STREAM_CODEC` bytes | 60, padded/unused after `n` |

A stack whose encoded length exceeds 60 bytes is omitted for that hand (length 0), never
truncated; an empty hand is a valid 1-byte empty stack and can be previewed. A receiver ignores
a hand with length 0 (keeping the confirmed/vanilla stack) and rejects trailing or oversized
bytes.

### 10.4 Minecraft operation kinds

The payload of a decided operation (section 9.8) is a kind byte and the body of the player's own
vanilla packet, in vanilla's encoding.

| Kind | Vanilla packet | Body |
| --- | --- | --- |
| 1 punch | `punch` | none |
| 2 dig | `player_action`: start, stop or abort digging only | action, block, face, sequence |
| 3 use on | `use_item_on` | hand, block hit, sequence |
| 4 use | `use_item` | hand, sequence, yaw, pitch |

The subscriber runs the packet as that player on a server of its own that holds only the blocks
around the action as the subscriber's client has them, and shows what vanilla sends a viewer in
the same tick: blocks, block events, sounds, particles and swings. Everything else (items,
entities, damage, later ticks) waits for the server. An event is the same one when its type,
place and data are; random details such as a sound's pitch are not compared. The server sends
COVERAGE at the end of the tick after the one that handled the packet, when blocks moved by a
piston have been sent too.

A receiver MUST ignore kinds it does not know.

## 11. Security rules

LMP assumes a trusted LAN; pair ids correlate handshakes and do not authenticate hostile peers.
Even so, a conforming client MUST:

- never act on a record from a peer link that only the server may send (GRANT, REVOKE,
  COVERAGE, CANONICAL, INTRODUCTION and every other record outside PEER_HELLO, PROBE,
  PROBE_REPLY, PREVIEW and REPORT);
- never advance confirmed state or coverage from a peer's claim;
- refuse previews that fail section 9.6, and links that fail section 9.2.

The server MUST validate every upstream record (section 3) and MUST NOT let a client's
PROBE_DONE, RENEW or RELEASE affect a pair or grant it is not part of.

## 12. Conformance vectors

`docs/spec/vectors.json` is generated by `tools/spec/vectors.c3` from the reference codec:

```sh
common/c3/c3c compile protocol/src/*.c3 tools/spec/vectors.c3 --build-dir build/spec --output-dir build/spec -o vectors
./build/spec/vectors > docs/spec/vectors.json
```

- `valid`: for every type, a full-width record and an empty one (plus a COVERED batch), with
  channel, type, flags, fields (unsigned decimal strings), payload and list, and the exact bytes.
  An implementation MUST decode the bytes to those values and encode the values to those bytes.
- `invalid`: records every decoder MUST reject (bad length, unknown type, wrong channel, trailing
  data, oversized payload, oversized list, truncated field).

The C3 codec generates them with `tools/spec/vectors.c3`; every implementation MUST pass them.
