# LMP wire specification, version 4

This is the normative description of the Latency Masking Protocol (LMP) on the wire: what a
conforming implementation sends, accepts and refuses. The original design record is
[../plan/plan.lmp.md](../plan/plan.lmp.md); the working guide is [../lmp.md](../lmp.md). The
reference implementation lives in C3 under `protocol/src`: the shared core (`lmp`), the full
discovery profile (`lmp_full`, in `protocol/src/full`) and the direct-preview profile core
(`protocol/src/direct.c3`) used by the Minecraft integration. Conformance vectors (section 12)
are generated from the C3 codec.

Wire version 4 replaces the earlier delivery-policy model (ordered decisions, baselines,
recovery/resync and decided operations) with element streams: publishers submit elements,
consumers verify them and answer with digest verdicts, and the server emits monotonic coverage
watermarks. Core codec, validation and relay live in the protocol core; provisional preview
state, display and rollback belong to the application consumer (section 7.7).

The key words MUST, MUST NOT, SHOULD and MAY are used as in RFC 2119.

## 1. Roles and paths

- The **server** is the only authority. Confirmed state comes only from server messages.
- A **client** holds one **upstream** connection to the server and zero or more **peer links**
  to other clients.
- A **publisher** sends each element upstream first: as `SUBMIT` on the ordered events channel
  (section 7.2), or over the application's own ordered upstream channel when the application
  settles through coverage (the netplay example's input channel). When it holds a **grant** (a
  directed permission) to a subscriber, it MAY also send a **PREVIEW** of the element over the
  peer link to that subscriber.
- A **server consumer** runs on the server host. It receives every validated submission from
  the core, verifies the submitted element against the authoritative outcome of what the server
  actually did, and answers with a `VERDICT` (section 7.3). It also supplies coverage (section
  7.4) and may relay elements explicitly (section 7.5). The protocol core never simulates
  gameplay and never computes previews on the server.
- A **subscriber** treats a preview only as a guess owned by its consumer. The consumer applies
  or replays it provisionally and settles, confirms or restores it on the server's `VERDICT`
  or `COVERAGE` and on `DISCARD` (sections 7.6 and 7.7). The core stores no preview elements,
  deadlines, settlement state or rollback state.
- No peer forwards another publisher's element. A peer MUST NOT send any record that carries
  authority (section 11).

## 2. Identities and numbers

| Name | Width | Meaning |
| --- | --- | --- |
| session | u64 | Issued by the server at every join, fresh each time; never reused within a run |
| player | u32 | The application's id for the player behind a session |
| stream | u64 | A registered element stream: one fixed element size or variable length, a payload bound and permitted groups |
| group | u64 | An authorized audience; an authorization scope only |
| generation | u64 | Changes whenever a membership changes; stale generations invalidate grants |
| sequence | u64 | Per publisher and stream, starting at 1, strictly increasing |
| grant, pair | u64 | Server-issued ids of a route and of a paired introduction |

An element is identified by its **operation ID**: (publisher session, stream, sequence). A copy
that arrives both directly and through the server MUST be counted once by the consumer that
stores pending previews. Sequences are per publisher and stream; different publishers can use
sequence 1 on the same stream concurrently. A publisher MUST NOT reuse or wrap a sequence within
a session; a new session starts again at 1.

Durations in fields are microseconds when the field name ends in `us`, milliseconds when it ends
in `ms`. Ports are u16, IPv4 addresses u32 in network order.

## 3. Record codec

Every LMP record on channels 2-4 is an envelope followed by a body:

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
2. has type 0 or an unknown type (greater than 32 in version 4);
3. arrives on a channel other than its type's channel (section 5);
4. has a body length different from the bytes that follow the envelope;
5. ends inside a field, or has a payload over 1024 bytes or a list over 16 entries;
6. has bytes left over after the last field.

Values are unsigned: a `q` field carries the full 64-bit range, and comparisons are unsigned.

## 4. Record types

Codes are fixed; a new type gets a new code. "Ch" is the channel (section 5).

| Code | Type | Schema | Ch | Fields |
| --- | --- | --- | --- | --- |
| 1 | HELLO | `bhw` | 3 | mode, peer port, client tag |
| 2 | WELCOME | `qwwh` | 3 | session, player, observed IPv4, observed port |
| 3 | SUBSCRIBE | `qbq` | 3 | group, role, request id |
| 4 | SUBSCRIPTION | `qbqb` | 3 | group, role, generation, status |
| 5 | UNSUBSCRIBE | `qb` | 3 | group, role |
| 6 | STREAM | `qbhl` | 3 | stream, element size (0 = variable), payload bound, permitted groups |
| 7 | COVERAGE | `qqq` | 3 | stream, publisher session, covered-through sequence |
| 8 | DISCOVER | `qbl` | 3 | request id, count, excluded sessions |
| 9 | CANDIDATES | `ql` | 3 | request id, (candidate, group) pairs |
| 10 | PROBE_ASK | `qq` | 3 | candidate session, group |
| 11 | INTRODUCTION | `qqwhwb` | 3 | pair id, partner session, IPv4, port, expiry ms, initiator (1/0) |
| 12 | PROBE_DONE | `qqwb` | 3 | pair id, partner session, rtt us, ok (1/0) |
| 13 | ADMIT_ASK | `qqqwq` | 3 | request id, recipient session, group, estimated saving us, replaced grant |
| 14 | ADMIT_OFFER | `qqqw` | 3 | request id, publisher session, group, estimated saving us |
| 15 | ADMIT_REPLY | `qb` | 3 | request id, accept |
| 16 | GRANT | `qqqqqqw` | 3 | grant, publisher, subscriber, group, publisher gen, subscriber gen, lease ms |
| 17 | GRANT_TRANSFER | `qqqq` | 3 | old grant, new grant, new group, new publisher gen |
| 18 | REVOKE | `qb` | 3 | grant, reason |
| 19 | RENEW | `l` | 3 | grants |
| 20 | RELEASE | `qb` | 3 | grant, reason |
| 21 | SERVER_TIMING | `qww` | 3 | stream, server wait us, processing delay us |
| 22 | RTT_REPORT | `w` | 3 | rtt to the server us |
| 23 | PEER_TIMING | `qw` | 3 | session, its rtt to the server us |
| 24 | PEER_HELLO | `qqqb` | 3 | pair id, sender session, partner session, role (0) |
| 25 | SUBMIT | `qqp` | 4 | stream, sequence, element bytes |
| 26 | VERDICT | `qqqbp` | 4 | stream, publisher session, sequence, accepted (0/1), digest payload (empty on rejected) |
| 27 | PREVIEW | `qqqqp` | 2 | grant, publisher session, stream, sequence, element bytes |
| 28 | RELAY | `qqqp` | 2 | publisher session, stream, sequence, element bytes |
| 29 | PROBE | `qqq` | 2 | pair id, nonce, sender timestamp |
| 30 | PROBE_REPLY | `qqq` | 2 | pair id, nonce, echoed timestamp |
| 31 | REPORT | `qqww` | 3 | grant, matched count, mean lead us, useful count |
| 32 | PLAYER | `qwb` | 3 | session, player, present |

The `SUBMIT` record carries no session field: the server uses the session bound to the upstream
connection that sent it.

### 4.1 Codes in fields

| Field | Values |
| --- | --- |
| role | 1 publish, 2 subscribe |
| SUBSCRIPTION status | 0 ok, 1 denied, 2 removed |
| REVOKE reason | 1 session ended, 2 membership changed, 3 released, 4 moved, 5 lease expired, 6 replaced |
| RELEASE reason | 3 released, 7 peer link lost, 8 route demoted; the server answers every RELEASE with REVOKE reason 3 |
| HELLO mode | Bits: 1 relay (server-relayed previews), 2 peers (direct links and discovery), 4 mesh, 8 random (direct-preview profile policy hints; section 9.6) |
| HELLO client tag | Capabilities: outgoing << 16, incoming << 8, physical peer links; each 0..255, defaults 4/4/8 when zero |
| PLAYER present | 0 the session is gone, 1 present |
| ADMIT_ASK flags | Bit 0: field 4 is the replaced grant id; otherwise field 4 is 0 |
| GRANT_TRANSFER | The old grant is retired and the new grant carries the new group and generation |
| VERDICT accepted | 1 accepted with a 32-byte digest payload, 0 rejected with an empty payload |
| PEER_HELLO role | Currently 0; receivers ignore the field beyond schema validation |

### 4.2 Flags

Every record carries flags 0 unless stated above. `ADMIT_ASK` uses bit 0 to mark a replacement
request and carries the replaced grant in its fifth field; all other bits MUST be 0. `PREVIEW`
and `RELAY` MUST have flags 0: a client drops a preview or relay whose flags are nonzero.

## 5. Channels

| Channel | Carries | Delivery the binding MUST provide |
| --- | --- | --- |
| 0 | Application input (the binding's own codec) | Unreliable or reliable, per the application |
| 1 | Application snapshots (the binding's own codec) | Unreliable or reliable, per the application |
| 2 | PREVIEW, RELAY, PROBE, PROBE_REPLY | Unreliable or reliable; late copies are tolerated |
| 3 | Control records | Reliable and ordered |
| 4 | SUBMIT, VERDICT | Reliable and ordered |

A record on the wrong channel is invalid (section 3, rule 3). In the reference transport,
channel 2 is unreliable unsequenced, channels 3 and 4 are reliable, and channels 0 and 1 use
the application's delivery choice (the netplay example sends inputs and snapshots unreliable
sequenced). A client accepts control and authority records only from the server on its
upstream connection; a server accepts client records only from upstream client connections.

## 6. Session and membership

1. A client sends HELLO as its first LMP record. The server MUST NOT send LMP records to a
   connection before its HELLO. A later HELLO on the same session changes only its mode, peer
   port and caps; the server answers nothing to it. In the direct-preview profile a repeated
   HELLO that leaves the peers bit unset or clears the peer port revokes the session's grants
   (reason 3) and drops its pending introductions and measurements (section 9.6).
2. The server answers WELCOME with a fresh session (and the player id it bound to the
   connection). It then advertises element streams with STREAM as follows:
   - In the direct-preview profile, immediately after WELCOME: STREAM for every registered
     stream, a SUBSCRIPTION with status 0 and the client's publish generation for its own session
     group (the publisher's group is its session id), SERVER_TIMING for every stream, and PLAYER
     records for the other present sessions (and tells those sessions about the newcomer).
   - In the full profile, when a SUBSCRIBE succeeds: STREAM for every registered stream whose
     permitted groups include the subscribed group. The server records the most recently
     approved publication group for each stream the client may publish.
3. A SUBSCRIPTION with status 0 carries the membership generation. A denied subscription carries
   status 1; a removal carries status 2. A second SUBSCRIBE for an existing membership issues a
   fresh generation and revokes grants that depended on the old generation (reason 2).
   Grants name the generations they were issued for; a change of generation invalidates them
   (section 9.5).
4. On disconnect the server revokes the session's grants (reason 1), announces PLAYER with
   present 0, forgets its introductions and measurements and removes it from every group. In
   the direct-preview profile it also sends a SUBSCRIPTION with status 2, the subscriber role
   and the publisher session id as the group, to the departing publisher's subscribers so they
   discard provisional state.
5. PLAYER binds an application player id to a session incarnation. Clients use it to map
   previews and grants keyed by session onto application entities. A PLAYER with present 0
   forgets the binding; in the direct-preview profile it also forgets the publisher's preview
   state, revokes routes involving that session and closes its peer links. A client MUST NOT
   accept a PLAYER record from a peer link.

## 7. Element previews, verdicts and coverage

This is the whole preview model of version 4. There are no per-stream delivery policies,
ordered decisions, baselines, recovery records or decided-operation messages.

### 7.1 Element streams and elements

An element stream is registered on the server with:

- a non-zero `stream` id;
- an **element size**: `0` for variable-length elements, or a fixed size from 1 to 127
  (`MAX_ELEMENT`);
- a **payload bound** from 1 to 1024 (`MAX_PAYLOAD`); a fixed element size MUST NOT exceed the
  bound;
- a list of **permitted groups** (at most 16 appear in a STREAM record; the server may keep up
  to 32). An empty list means any group and is allowed only in the direct-preview profile.

A STREAM record advertises `(stream, element size, payload bound, permitted groups)` to a
client. A client MUST ignore a STREAM with stream 0, a bound outside 1..1024, an element size
above 127 or above the bound, or a group list above the wire limit. Repeated STREAM records for
the same stream update its element size, payload bound and permitted groups. Streams are
application-defined; the Minecraft binding's formats are in section 10.3.

An **element** is a non-empty byte string whose length is at most the stream's payload bound and
equals the fixed element size when the stream has one. Both the receiving client and the
server MUST validate every element against its stream before delivering it to the consumer or
acting on it; malformed or over-bound elements are refused and counted. Compression, state
serialization and semantics of element bytes are the application's concern.

The publisher assigns each element a sequence starting at 1 per stream. `publish` assigns the
next consecutive sequence and returns it; explicit previews (`preview_element`) take a
sequence from the application (the netplay example uses the input sequence). The server
requires submitted sequences to be consecutive per publisher and stream (section 7.2) and
coverage sequences to be monotonic (section 7.4).

### 7.2 Publishing: SUBMIT and direct PREVIEW

To publish a verdict-bearing element the publisher queues `SUBMIT(stream, sequence, element)`
upstream on channel 4, reliable and ordered, before sending any preview copy of that element.
The publisher's core validates, in order:

1. the stream exists and has a receiver;
2. the client is welcomed;
3. the publisher holds a publication membership in a group the stream permits (its current
   publication group for that stream) and has a live generation for it;
4. the payload is not larger than the payload bound and is a valid element of the stream;
5. outbox space exists.

A failure returns an explicit status (`invalid stream`, `not ready`, `unauthorized`, `too
large`, `invalid` or `backpressure`) and does not consume a sequence; a peer preview drop is
only a metric, never a local publish failure. On success the core assigns the next sequence,
queues SUBMIT upstream first, updates the publisher's sequence counter, and then sends one
`PREVIEW(grant, publisher session, stream, sequence, element)` on channel 2 to each active
outgoing grant of the publisher whose group is the stream's current publication group and whose
subscriber has a ready peer link. The same element bytes are used in both; `PREVIEW` flags are
0.

Applications that only need coverage (the netplay movement example) may instead send the
upstream element over their own reliable channel and publish previews explicitly with
`preview_element(stream, group, sequence, element)`: the core validates the stream, nonzero
sequence, group permitted by the stream, a live publication generation for that group and the
element, then sends `PREVIEW` on each active outgoing grant of that group to ready peer
links. It sends no `SUBMIT` and assigns no sequence.

### 7.3 Server verification and VERDICT

On receiving `SUBMIT` on a client's upstream connection the server core validates: known
stream, non-zero sequence, welcomed session, valid element for the stream, a current
publication group for the publisher in which the stream is permitted and a live publish
generation. The sequence MUST be greater than the publisher's coverage watermark and equal to
the last submitted sequence plus one; duplicates, gaps and late submissions are invalid and
ignored. On acceptance the server:

1. stores the SHA-256 digest of the exact submitted element in a bounded submission ledger
   (16 pending slots per publisher and stream, indexed by sequence modulo 16);
2. advances the last submitted sequence;
3. if server relay is enabled and the server is not paused, queues `RELAY` for eligible
   subscribers (section 7.5);
4. notifies the server consumer with the publisher's session, stream, sequence and element
   bytes.

The server core does not know what the element means and never executes it as an action. For
every validated submission the server consumer MUST determine whether the submitted element
matches the authoritative outcome of what the server actually did, and answer with a verdict:

- accepted only when the submitted element matches; the verdict carries the 32-byte SHA-256
  digest of that exact element (section 3, `p` payload of 32 bytes);
- rejected otherwise; the verdict carries an empty digest.

The core checks every `VERDICT` answer against the ledger: an accepted verdict is honored only
when its digest is exactly 32 bytes and equals the stored SHA-256 digest of the submitted
element. An empty digest offered as accepted, or any mismatching digest, is relayed as a
rejection and counted as a mismatch. A rejected verdict is honored whenever the submission is
still pending. A verdict for an unknown, already answered or overwritten ledger entry is
refused.

An accepted or rejected verdict is sent as `VERDICT(stream, publisher session, sequence,
accepted, digest)` on channel 4 to the publisher and to every subscriber of the publisher's
current publication group (once each; the publisher receives it even if it does not subscribe
to that group). Accepted carries the 32-byte digest; rejected carries an empty payload. The
verdict names only one sequence and contains no rollback state.

On the client, `VERDICT` is accepted only from the upstream connection. The client core
requires a known stream, non-zero publisher session, non-zero sequence, a 32-byte payload when
accepted and an empty payload when rejected; anything else is invalid. It emits a `VERDICT`
consumer event with the accepted flag and digest payload (empty on rejection), and increments
accepted/rejected counters. It does not modify coverage or stored previews. A consumer that
keeps pending previews compares the accepted digest with its own digest of the element it
applied; an accepted verdict with a mismatching digest settles as a rejection (the Minecraft
consumer does this in section 10.2).

### 7.4 Coverage

`COVERAGE(stream, publisher session, covered-through sequence)` on channel 3 is the server's
monotonic watermark: every sequence of that publisher on that stream at or below the watermark
is settled by authoritative state. The server consumer calls the core's coverage function for a
publisher with a non-zero sequence after its authoritative state includes everything through
that sequence (the Minecraft server calls it at tick end for each stream; the netplay example
uses the applied input sequence).

The server core requires a welcomed session, a known stream, a non-zero sequence and a current
publication group for the publisher in which the stream is permitted. Coverage MUST be strictly
greater than the current watermark for that publisher and stream; equal or lower values are
refused, and coverage never moves backwards. The core updates the watermark and sends
`COVERAGE` to the subscribers of the publisher's current publication group (not to the
publisher itself unless it also subscribes). Coverage may name sequences that were never
submitted or previewed; every sequence crossed becomes covered, and a submission at or below
coverage is invalid.

On the client, `COVERAGE` is accepted only from the upstream connection. It requires a known
stream, non-zero publisher session and non-zero sequence; a value at or below the receiver's
current watermark is ignored. The receiver records the new watermark (for diagnostics, it
credits crossed sequences and samples the lead between preview arrival and coverage), clears
its arrival-window entries for crossed sequences, and emits a `COVERAGE` consumer event. The
coverage event tells the consumer to settle every pending preview at or below the watermark;
the core itself does not settle, expire or restore consumer state.

### 7.5 Relaying

When relay is enabled and the server is not paused, the server sends `RELAY(publisher session,
stream, sequence, element)` on channel 2 to every subscriber of the publisher's current
publication group whose HELLO mode has bit 1 (relay) set, excluding the publisher itself.
Relay is optional:

- automatic relay: on each validated `SUBMIT`, the server queues RELAY to those subscribers
  before notifying its consumer (section 7.3);
- explicit relay: the server consumer calls the core's relay function with a publisher's
  session, stream, non-zero sequence and valid element. The core validates the stream, element
  and publication group; if the publisher already has a receiver record and the sequence is at
  or below coverage, it is refused. When relay is enabled and the server is not paused it
  sends RELAY; when disabled or paused it sends nothing and still reports success. Explicit
  relay does not create a submission ledger entry and does not update the last submitted
  sequence.

The publisher's core never sends RELAY and a client never accepts RELAY from a peer link. On
receiving RELAY from upstream, a client requires a known stream, flags 0, a non-zero publisher
session different from its own, a subscription matching the stream (`subscribed_to`: an active
subscribe membership in one of the stream's permitted groups, or any subscribe membership for a
stream with an empty permitted-group list) and a valid element for the stream. It then passes
the element through the stream's receiver exactly like a fresh preview (emitting a `PREVIEW`
consumer event if the receiver accepts it) and records the relay arrival for diagnostics.
Direct and relayed elements are the same operation ID; the receiver's coverage/late/duplicate
filtering applies to both.

Server pause is a direct-preview profile control: while paused the server revokes all grants
(reason 3), releases introductions and clears measurements, refuses new grants and
introductions, and stops automatic and explicit relay (section 9.6). Relay enable/disable is
independent of pause.

### 7.6 Preview authorization and reception

A `PREVIEW(grant, publisher session, stream, sequence, element)` arrives on channel 2 over a
peer link. A client MUST accept it only if all of these hold:

1. the stream exists and has a receiver;
2. the grant id is a grant this client holds with itself as subscriber, and the record's
   publisher session equals the grant's publisher;
3. the record arrived on the ready peer link bound to that publisher's session;
4. the stream permits the grant's group;
5. the client's current subscribe-membership generation for the grant's group equals the
   grant's subscriber generation;
6. the record flags are 0 and the payload is a valid element of the stream.

A preview failing the grant, link, group or generation checks is dropped: if the grant id was
revoked (or transferred away) within the last 2 seconds it is counted as a stale preview (an
in-flight copy), otherwise as an unauthorized preview. A preview that passes authorization but
has nonzero flags or an invalid element is dropped as malformed. Previews on a peer link before
a valid `PEER_HELLO` are always dropped (section 9.2). The same `PREVIEW` record arriving from
the server upstream is invalid.

Accepted previews and relayed elements enter the stream's **element receiver**, one per client
stream, which enforces:

- non-zero sequence and valid element (non-empty, within payload bound, exact fixed element
  size when fixed);
- at most 64 publishers tracked per stream;
- **late drop**: sequences at or below the publisher's coverage watermark are dropped;
- **bounded window**: a sequence more than 256 above the publisher's coverage watermark is
  dropped (out of window);
- **duplicate suppression**: a sequence whose arrival slot already holds that sequence within
  the 256-sequence window is dropped;
- otherwise the receiver records the arrival timestamp (and latest relay arrival), updates the
  newest preview sequence for diagnostics, and emits a `PREVIEW` consumer event carrying the
  stream, publisher session, sequence, element length and element bytes.

The receiver keeps only a coverage watermark, a 256-entry arrival-timestamp ring, the newest
preview sequence, a last-relayed timestamp and diagnostic counters per publisher. It never
stores element bodies, deadlines, settlement or rollback state. Event payload slices are valid
only for the duration of the callback; a consumer that retains an element MUST copy it.

Coverage from the server never decreases and remains in force after route loss, revocation or
reconnection of a route, so a late preview arriving after a route returns is still filtered.

### 7.7 Client events and consumer reconciliation

The client core surfaces these consumer events (the C ABI mapping in `protocol/ffi/lmp_abi.h`
uses the same order; flags bit 0 is accepted and bit 1 is transfer):

| Event | Meaning | Fields |
| --- | --- | --- |
| PREVIEW | A fresh, authorized, validated direct or relayed element | stream, publisher session, sequence, element length, element bytes |
| VERDICT | The server consumer's answer for one submission | stream, publisher session, sequence, accepted flag, 32-byte digest on accept or empty on reject |
| COVERAGE | Server coverage watermark for a publisher on a stream | stream, publisher session, crossed-through sequence, stream element size |
| DISCARD | Drop provisional consumer state for a publisher on a stream | stream, publisher session, sequence 0, stream element size |
| GRANT | A route was granted or transferred | publisher session, subscriber session, grant id, group, transfer flag |
| REVOKE | A route was revoked or forgotten locally | publisher session, subscriber session, grant id, group, reason |

The core emits `DISCARD` when an incoming route is forgotten or revoked, when a publisher's
peer link is lost, when the publisher leaves, or when a matching subscription is removed. A
discard clears the receiver's arrival window and clamps its newest preview down to coverage
but keeps the coverage watermark; the consumer MUST drop its provisional state for that
publisher/stream. Evicting a receiver (for example on a mode switch) clears receiver state
without a wire record.

The protocol core deliberately does not reconcile previews. Consumers own the following
responsibilities:

- **Provisional application and display.** Apply a preview only as provisional state on top of
  authoritative state; never commit it as confirmed or advance authoritative sequences. Bound
  pending state by publisher, stream and sequence.
- **Settlement.** On `COVERAGE`, treat every sequence at or below the watermark as covered:
  stop showing or drop provisional entries for that range and adopt authoritative state. On
  `VERDICT`, an accepted digest naming the element's SHA-256 confirms that entry without
  reapplying it; a rejection, or an accepted digest that does not match the pending element,
  restores the authoritative values for the fields that entry still owns. Keep entries for
  sequences covered by a newer authoritative snapshot consistent with the snapshot's coverage.
- **Expiry.** Preview TTL is consumer-owned: a consumer MUST expire provisional entries that
  were neither confirmed nor covered within its own bounded time (the Minecraft consumer uses
  8 seconds; the netplay store uses 4.5 seconds) and MUST NOT let expiry commit a preview.
- **Duplicates and ordering.** The core filters sequences at or below coverage and duplicates
  inside its arrival window; a consumer that keeps state across a wider range or across
  reconnects MUST still key entries by operation ID so an element is applied at most once and an
  older reply cannot override a newer acknowledged state.
- **Route loss and resets.** On `DISCARD`, `REVOKE`, peer link loss, mode change or session
  reset, drop provisional entries for the affected publisher/stream and restore authoritative
  values; never keep a preview across a session change.
- **Server-side verification.** The server consumer MUST verify each validated submission
  against the actual authoritative outcome (payload bytes, not a simulated preview), answer
  `VERDICT` with the digest of the submitted element on a match or an empty digest on a
  mismatch, and drive coverage from authoritative state. It MUST NOT execute the submitted
  element as an action.

Section 10 describes how the two reference consumers implement this boundary.

## 8. Budgets and timers

Defaults of the reference and the direct-preview profile; a deployment MAY tune them.

| Name | Default |
| --- | --- |
| Outgoing routes per client (`outgoing_cap`) | 4 |
| Incoming routes per client (`incoming_cap`) | 4 |
| Physical peer links per client (`physical_cap`) | 8 |
| Candidate table size (`candidate_cap`) | 8 |
| Introductions in flight per client (`probe_budget`) | 2 |
| Bootstrap candidate draws (`bootstrap_draws`) | 32 |
| Exploration interval, draws (`explore_interval`, `explore_count`) | 10 s, 2 |
| Reevaluation interval (`reevaluate_interval`) | 2 s |
| Membership refresh coalescing (`refresh_coalesce`) | 2 s |
| Saving needed to enter a route (`enter_saving`) | 10 ms |
| Saving needed to retain a route (`retain_saving`) | 5 ms |
| Replacement factor, minimum tenure (`replace_factor`, `min_tenure`) | 1.2, 10 s |
| Probe timeout, spacing (`probe_timeout`, `probe_spacing`) | 3 s, 100 ms |
| Measurement considered stale (`stale_measurement`) | 30 s |
| Standby entry expiry (`standby_expiry`) | 60 s |
| Grant lease, renewal interval (`lease`, `lease_renew`) | 30 s, 10 s |
| Idle route demoted after (`idle_demote`) | 30 s |
| Cooldown initial, maximum, records (`cooldown_initial`, `cooldown_max`, `cooldown_records`) | 30 s, 300 s, 16 |
| Element size ceiling, payload bound ceiling, record ceiling | 127, 1024, 1200 bytes |
| Element receiver duplicate/late window (`LEAD_WINDOW`) | 256 sequences |
| Server pending submission ledger (`SUBMISSION_RING`) | 16 entries per publisher and stream |
| Client publishers tracked per stream | 64 |
| Revoked-grant memory (`REVOKED_MEMORY`, `REVOKED_WINDOW`) | 16 grants, 2 s |

Preview expiry is not a protocol timer (section 7.7). Server-side limits: 256 sessions, 64
streams, 32 permitted groups per stream (16 on the wire), 1024 grants, 256 introductions and
256 stored pair measurements. Client-side limits: 32 streams, 128 grants, 64 subscriptions,
32 peer links and 256 player bindings.

## 9. Routes

### 9.1 Introduction

The server picks a candidate pair and introduces it: both clients advertise the peers bit and
a non-zero peer port, the publisher has a publish membership in the group and the subscriber a
subscribe membership in the same group, both have an introduction/probe slot within
`probe_budget`, and no introduction for the pair is already in flight. It sends INTRODUCTION
to both sides with the same pair id, the other side's session and endpoint (the IPv4 address
the server observes on the upstream connection and the peer port from HELLO), the remaining
expiry and an initiator bit. Exactly one side has initiator = 1: the lower session id. The
initiator opens the peer link; the other side waits. An existing link between the two is reused
and only re-measured. An introduction is released when it expires, when a side sends
`PROBE_DONE` for the pair, or when either session disconnects. In the full profile a pair that
cannot be introduced gets an INTRODUCTION with pair 0 (declined) and the profile records the
decline; the direct-preview profile returns no introduction to the consumer.

### 9.2 Peer hello

Right after a peer link opens, each side MUST send `PEER_HELLO(pair, its own session, the
expected partner session, role)` on channel 3 (role 0). A receiver MUST reject a hello that
does not name a live introduction, whose sender is not that introduction's partner, or whose
partner field is not the receiver's own session, and MUST keep the link unready. Before a
valid hello, every other record on the link MUST be dropped. A link with no valid hello within
the hello timeout (3 s) MUST be closed. The peer link's transport connect data MUST match
`PEER_VERSION` (section 10); a host MUST refuse connections carrying the server's `VERSION` or
any other value.

### 9.3 Measurement

The initiator probes the direct path with 3 PROBEs, 100 ms apart, each carrying the pair id, a
fresh nonce and its send time; the other side answers each with PROBE_REPLY echoing pair,
nonce and timestamp. In the direct-preview profile only the initiator starts probes; in the
full profile the profile starts probing when a candidate link becomes ready. With 3 replies
the round-trip time is the median of the samples, with 2 their mean; fewer than 2 replies by
the probe deadline is a failure. The probing side sends `PROBE_DONE(pair, partner session, rtt
us, ok)` upstream. In the direct-preview profile the server core validates the pair and partner
session and stores a pair measurement (rtt, ok, expiry after `stale_measurement`) that its
consumer queries (replacing any earlier measurement for the unordered pair). In the full
profile `PROBE_DONE` releases the reserved probe slots and the client selection uses its own
measured RTT.

### 9.4 Admission and grants

The publisher estimates the one-way saving of the direct path from publisher P to subscriber S
from path measurements:

    saving = rtt(P, server)/2 + server wait + processing delay + rtt(server, S)/2 − rtt(P, S)/2

where the server wait and processing delay come from the server's timing (the reference
adaptive selection uses the largest advertised server wait among the group's streams; the
Minecraft binding adds its advertised server wait and live processing delay separately). The
RTTs are the publisher's and subscriber's reported RTT to the server and the measured direct
RTT. The full profile's adaptive selection requests admission only when the estimated saving
is at least the entry threshold (10 ms), a measured direct link exists and the outgoing budget
allows it. The direct-preview profile's consumer applies its own admission rule; the core only
requires the memberships and generations described below.

The full profile requests admission with `ADMIT_ASK(request id, recipient session, group,
estimated saving us, replaced grant)` from the publisher. The server rechecks both memberships,
counts existing outgoing grants at the publisher and incoming grants at the recipient against
their advertised caps, and (for a replacement flagged in bit 0) verifies the named old grant
belongs to the publisher and excludes it from the outgoing count. It sends `ADMIT_OFFER`
(request id, publisher session, group, estimated saving us) to the recipient. The recipient
answers `ADMIT_REPLY(request id, accept)`; the recipient accepts while its incoming budget
remains. On acceptance the server revokes the replaced grant (reason 6), issues the new grant
and answers the publisher with `ADMIT_REPLY(request id, 1)`; on refusal or expiry it answers
the publisher with `ADMIT_REPLY(request id, 0)`. If an active grant for the same publisher,
subscriber and group already exists, the server answers `ADMIT_REPLY(request id, 1)` without a
new admission.

A **grant** is a directed permission for one publisher session to send previews to one
subscriber session in one group. The server issues `GRANT(grant, publisher session,
subscriber session, group, publisher generation, subscriber generation, lease ms)` to both
sides. The core's grant operation requires non-self distinct publisher and subscriber slots
with live publish and subscribe generations for the group; it fixes the lease to now + `lease`.
In the direct-preview profile the consumer calls it directly after its own eligibility check;
it returns the existing grant id for an active identical grant and refuses while paused. Each
direction is a separate grant; both directions may share one physical link.

### 9.5 Leases and revocation

The publisher renews its grants with `RENEW` (a list of at most 16 grant ids) every 10 s; the
server extends each named grant's lease by 30 s when the sender is one of its parties and
ignores unknown ids and ids it is not party to. The server revokes a grant whose lease lapses
(reason 5). The server MAY revoke a grant at any time; it MUST when the publisher and
subscriber stop being relevant to each other (reason 2, membership removed), when either
session ends (reason 1), when a publication moves to a group the subscriber does not subscribe
to (reason 4), or when a membership generation it was issued for changes. A publisher or
subscriber MAY `RELEASE` a grant it holds; the server revokes it (reason 3). In the full
profile a replacement admission revokes the old grant (reason 6).

`GRANT_TRANSFER(old grant, new grant, new group, new publisher generation)` moves an active
grant to a new group without a new link or probe. Both parties receive it; the old grant id is
retired and the new grant carries the new group and publisher generation (the subscriber
generation is the current subscribe generation for the new group). The server sends this when
a publisher's publication group moves and the subscriber already subscribes to the new group;
otherwise it revokes the old grant (reason 4). A client remembers recently revoked and
transferred-away grant ids for 2 seconds to classify late in-flight previews as stale.

After `REVOKE`, the publisher MUST stop sending previews on that grant, and the subscriber's
core forgets the grant, emits a `REVOKE` event, and — for an incoming route — emits `DISCARD`
for that publisher on every stream (section 7.7). A subscriber's peer link loss also emits
`DISCARD` for publishers on that link and sends `RELEASE` upstream for affected grants.

Timing and feedback records are advisory and never carry authority:

- `RTT_REPORT` carries a client's measured RTT to the server upstream; the server stores it for
  path estimates and `PEER_TIMING`. The direct-preview client reports about once per second
  when it knows its RTT; the full-profile client reports at most once per reevaluation period.
- `SERVER_TIMING(stream, server wait us, processing delay us)` advertises per-stream server
  timing: sent in the direct-preview profile on welcome and renewed to every hello session when
  advertised, and in the full profile when the server calls advertise-timing. Clients store it
  per stream for saving estimates.
- `PEER_TIMING(session, rtt us)` tells a publisher a candidate's RTT to the server (0 means
  unknown). The full-profile server sends it after `CANDIDATES` for each returned candidate, and
  answers a request naming a session that shares a group.
- `REPORT(grant, matched count, mean lead us, useful count)` is sent by a subscriber to its
  publisher over the peer link every reevaluation period for an incoming active route: the
  count of newly settled elements, the mean lead in microseconds among the useful ones (0 when
  none) and the useful count. The publisher accepts it only from the bound subscriber link of
  one of its outgoing grants and uses it only for selection. The server ignores reports that
  arrive upstream.

### 9.6 Profiles

Both profiles use the same core records, codec, element streams, preview authorization,
verdict, coverage, relay, session, membership, grant and pair mechanics. They differ in who
decides routes:

- **Full (reference, `protocol/src` + `protocol/src/full`)** — Everything in this document,
  including bounded candidate discovery (`DISCOVER`, `CANDIDATES`, `PROBE_ASK`), admission
  rounds (`ADMIT_ASK`, `ADMIT_OFFER`, `ADMIT_REPLY`), adaptive selection with `REPORT` and
  replacement, and spatial publication moves. `ServerDiscovery` performs server sampling,
  introduction bookkeeping and admission; `Discovery` on the client maintains the bounded
  candidate table, cooldowns, probing, admission requests and forwarding `REPORT`s over peer
  links. The netplay example uses this profile for discovery and movement previews; it
  publishes movement through the application input channel with explicit `relay` and
  `coverage`, not through `SUBMIT`/`VERDICT`.
- **Direct-preview (core profile, `protocol/src/direct.c3`)** — The server consumer tells the
  core who is relevant to whom and drives admission; the core supplies the direct-preview
  mechanics:
  - On first HELLO the server sends WELCOME, STREAM for every registered stream,
    SUBSCRIPTION(status 0, publish, own session group) and SERVER_TIMING for each stream, and
    PLAYER announcements. Every publisher's publication group for a stream is its session id.
  - `interest(publisher, subscriber, on)`: on adds a subscribe membership for the subscriber
    in the publisher's session group and sends SUBSCRIPTION(status 0); off removes it, sends
    SUBSCRIPTION(status 2) and revokes grants between the pair (reason 2). No directory is
    sent anywhere.
  - `introduce(publisher, subscriber, group)` sends paired INTRODUCTION records for a relevant
    pair within the probe budget; the consumer retries as needed. `probe_done` records the
    measured direct RTT/ok per pair.
  - `grant(publisher, subscriber, group)` issues a GRANT to both sides when both membership
    generations exist. The consumer chooses the rule (the Minecraft binding uses adaptive
    saving-based admission with `MODE_PEERS`, and understands `MODE_MESH` and `MODE_RANDOM`
    for tests; the core itself does not score paths).
  - `coverage`, `verdict`, `relay` and `submit` behave as in sections 7.2–7.5. The core
    exposes the server's timing, relay toggle, pause, sessions, grants, members and
    measurements through its API.
  - Pause revokes all grants (reason 3), releases introductions and clears measurements while
    paused; grants and introductions are refused until resumed, relay sends nothing while
    paused, and the server window/consumer can resume at will.
  - Client mode update: `set_mode` sends a fresh HELLO once welcomed. Clearing the peers bit
    revokes local grants (REVOKE event reason 3), clears introductions and closes links;
    changing the peers bit or leaving neither peers nor relay set frees the per-stream
    receiver publisher records.
  - The server consumer never simulates gameplay and core never computes previews on the
    server. All reconciliation happens on the client consumer.

The flat C ABI library exposes the core (including `direct.c3` with `direct_preview` enabled);
`lmp_full` is never linked into it (section 10.2).

## 10. Transport bindings

### 10.1 ENet (reference)

- Five ENet channels map one to one to section 5. Channel 2 is sent unsequenced and unreliable;
  channels 3 and 4 are reliable and ordered; channels 0 and 1 are application-defined (the
  netplay example uses unreliable sequenced inputs and snapshots on channels 0 and 1).
- Upstream connect data is `VERSION` = 0x4c4d5004. Peer links use a separate ENet host and
  connect data `PEER_VERSION` = 0x4c4d5084; a host MUST refuse connect data of the other kind.
- Each ENet packet holds exactly one record for channels 2–4. The netplay example's
  `examples/netplay/src/shared/wire.c3` input/snapshot codecs are application payloads on
  channels 0 and 1, not LMP records.

### 10.2 Minecraft

The Fabric integration lives in `examples/mc-mod` (wiring, settings and tests in its README).
It uses the flat C ABI version 3 (`protocol/ffi/lmp_abi.h`) over the core direct-preview
profile; `lmp_full` is not linked into that library.

- **Upstream**: a custom payload `lmp-netplay:lmp` in the play phase, in both directions,
  holding one channel byte (0..4) then one whole LMP record (4..1200 bytes). The game
  connection is TCP, so every channel is reliable and ordered. The payload decoder accepts
  only bodies of 5..1201 bytes; a payload holds exactly one record.
- **Streams**: the binding registers three element streams, all with fixed element sizes and
  payload bounds of three elements: stream 1 movement (element 40 bytes, payload bound 120),
  stream 3 block-state delta (element 12 bytes, payload bound 36) and stream 4 player status
  (element 123 bytes, payload bound 369). The core validates element length against the fixed
  size; consumers additionally validate the encoded fields (section 10.3). Stream 2 is not
  registered or offered, and there is no decided-operation protocol, `lmp-netplay:seq` marker or
  `lmp-mc:verdict` payload.
- **Publication**: client capture is read-only; events come from immutable snapshots taken at
  the start of a vanilla send and are dispatched on the client thread at send return (the
  asynchronous capture worker is outside the publication path). The vanilla action packet goes
  first and the binding's preview consumer encodes the resulting observation as a stream
  element. For each observation the client core's `publish` queues the LMP
  `SUBMIT(stream, sequence, element)` upstream on the ordered game TCP connection inside
  `lmp-netplay:lmp` and sends the matching `PREVIEW(grant, session, stream, sequence, element)`
  to every granted subscriber's ordered TCP peer link. The core assigns the per-publisher,
  per-stream sequence, so a newly subscribed viewer needs no replay of previous actions to
  receive the next one. The binding ignores observations when LMP is disabled or no grant is
  present in the core.
- **Verification and verdicts**: on the server the typed play receiver feeds upstream records
  to the server core on the server thread. Each tick the binding polls the core's validated
  `SUBMIT` submissions, checks the submitted element read-only against the vanilla outcome of
  the player's preceding action (movement pose within 0.001 and rotation within 2 degrees,
  loaded block state near the player without block entity, sneaking/standing state, swing
  outcome, living flags and hand stacks), and answers with `lmp_server_verdict`: an accepted
  verdict carries the 32-byte SHA-256 digest of the checked element; a rejection carries an
  empty digest. The core independently verifies that digest equals the SHA-256 of the submitted
  element, relays the verdict to the publisher and subscribers, and treats empty or mismatching
  accepted digests as rejections. The verdict carries no rollback state.
- **Relevance and admission**: the server consumer derives subscriber interest from Fabric's
  entity tracking (`START_TRACKING`/`STOP_TRACKING`; clientbound player spawn packets may be
  bundled so packet capture is only a fallback). Tracking start adds interest in the
  publisher's session group; tracking stop removes it and revokes the pair's grants. The
  consumer introduces interested pairs, waits for a successful direct measurement, reapplies
  interest after both sides have said HELLO, and grants when its rule allows: with HELLO bit 2
  (peers/adaptive) the estimated saving (section 9.4, with the server's 50 ms advertised wait
  and live processing delay) must be at least `enter_saving` (10 ms); with bit 4 (mesh) any
  reachable pair is granted; with bit 8 (random) a deterministic pair is granted; per-client
  outgoing/incoming caps are enforced. The mod's clients use adaptive peers mode; server relay
  is not wired (no client sets HELLO bit 1).
- **Coverage**: after processing submissions and verdicts, the server consumer emits per-stream
  `COVERAGE` for each link's highest submitted sequence above its last covered sequence (tick
  end). Clients use verdicts and coverage to settle their own packet reconciliation.
- **Consumer reconciliation**: `PreviewPolicy`/`PacketReconciler` on the client owner thread
  keeps pending packet predictions keyed by (publisher entity/player, stream, sequence). An
  applied preview records the affected fields and the immutable element bytes; accepted
  verdicts confirm the entry only when the accepted digest equals the digest of those bytes
  and remove it without a second write; rejection or a mismatching accepted digest restores
  the current authoritative values only for fields still owned by that entry. Local 8-second
  expiry and `DISCARD` restore owned fields the same way; `COVERAGE` advances a per-stream
  watermark that filters late previews independently of the per-packet verdict. Vanilla updates
  maintain the latest authoritative values independently. Explicit teleports supersede in-flight
  movement. The core itself stores none of this state.
- **Peer links**: TCP on the game's own Netty event loops, framed with the game's varint-21
  length prefix. The dialer's first varint-21 frame carries the 4-byte `PEER_VERSION`; the
  acceptor MUST close a link whose first frame is not 4 bytes long or differs. Each later frame
  is one channel byte then one whole LMP record (4..1200 bytes). Peer links carry only records
  allowed by section 11; LMP frames are decoded and validated by the core on the client owner
  thread, never on Netty threads.

### 10.3 Minecraft element formats

Streams 1, 3 and 4 use fixed element sizes. The core drops a payload whose length is not the
exact element size (or is empty/over-bound); the consumer then validates fields as below. All
multi-byte integers are big-endian.

#### Stream 1: movement (40 bytes)

| Offset | Field | Type |
| --- | --- | --- |
| 0 | x, y, z | 3 × f64 |
| 24 | yaw, pitch, head yaw | 3 × f32 (degrees) |
| 36 | flags: 1 on ground, 2 sneaking, 4 sprinting, 8 swimming, 16 elytra | u8 |
| 37 | reserved, 0 | u8 |
| 38 | reserved, 0 | u16 |

A receiver MUST reject non-finite coordinates or angles and flags with reserved bits set. The
element is exactly 40 bytes; there are no trailing bytes in a valid element. Real players'
movement may be previewed on stream 1 and reconciled as a provisional display pose while
vanilla authoritative updates remain the base.

#### Stream 3: block-state delta (12 bytes)

One literal block-state change at one block position; no neighbour updates, block entity data,
events, sounds or particles.

| Offset | Field | Type |
| --- | --- | --- |
| 0 | block position (`BlockPos.asLong`) | u64 |
| 8 | block-state registry id (`Block.getId(state)`) | u32 |

The receiver validates the block-state registry id against its registry and drops invalid or
unknown ids, unloaded chunks and block-entity states; block states with block entities are
excluded on both publish and receive. The server validator additionally requires the position
to be within 8 blocks of the player, in world bounds, in a loaded chunk, without a block entity,
and matching the live block state's registry id. A previewed block is applied literally and
restored when its pending preview is rejected, expires or is discarded.

#### Stream 4: player status (123 bytes)

Minimal remote display status: living-item flags and the two hand stacks.

| Offset | Field | Type |
| --- | --- | --- |
| 0 | living flags (bit 0 using item, bit 1 offhand using) | u8 |
| 1 | main-hand length `n` (0 = no preview, 1..60 = following bytes) | u8 |
| 2 | main-hand `ItemStack.OPTIONAL_STREAM_CODEC` bytes | 60 bytes, padded/unused after `n` |
| 62 | off-hand length `n` (0 = no preview, 1..60 = following bytes) | u8 |
| 63 | off-hand `ItemStack.OPTIONAL_STREAM_CODEC` bytes | 60 bytes, padded/unused after `n` |

A stack whose encoded length exceeds 60 bytes is omitted for that hand (length 0), never
truncated; an empty hand is a valid 1-byte empty stack and can be previewed. Living flags MUST
use only bits 0 and 1. A receiver MUST reject a length above 60; a hand with length 0 keeps the
confirmed/vanilla stack; bytes after the declared length within the fixed slot are ignored.

**Discrete actions** use the same 123-byte status element with a first byte in 0x80..0x84 and
122 zero bytes:

| Tag | Previewed action |
| --- | --- |
| 0x80 | sneak (shift press) |
| 0x81 | stand (shift release) |
| 0x82 | punch (one main-hand attack animation) |
| 0x83 | use on/with main hand (interaction animation) |
| 0x84 | use on/with off hand (interaction animation) |

A receiver MUST reject an unknown tag or nonzero padding. The client applies the action
provisionally (pose flag or swing animation) and suppresses matching vanilla swing echoes while
that preview is pending. The server validator checks the actual outcome: sneak/stand must match
the player's current shift state; punch, main-hand use and off-hand use require that the
corresponding vanilla packet handler actually started a new swing on that hand. A use packet
may predict a swing that vanilla declines; the rejection restores the authoritative state.
Damage, inventory changes and other side effects stay with vanilla.

## 11. Security rules

LMP assumes a trusted LAN; pair ids correlate handshakes and do not authenticate hostile peers.
Even so, a conforming client MUST:

- never act on any record from a peer link except `PEER_HELLO`, `PROBE`, `PROBE_REPLY`,
  `PREVIEW` and `REPORT`; in particular it MUST reject `GRANT`, `REVOKE`, `COVERAGE`,
  `VERDICT`, `SUBMIT`, `INTRODUCTION`, `RELAY` and every other record from a peer;
- accept server records (`VERDICT`, `COVERAGE`, `RELAY`, `GRANT`, `REVOKE` and the other
  session/control records the server sends) only from the upstream server connection, and
  accept `PREVIEW` only from a peer link bound by `PEER_HELLO` to the publisher's session;
- never advance confirmed state or coverage from a peer's claim; `REPORT` is advisory
  selection feedback only, never authority;
- refuse previews that fail section 7.6 and links that fail section 9.2;
- treat every preview as provisional consumer state and never commit it without server
  `VERDICT` or `COVERAGE`; expire and restore it as section 7.7 requires.

The server MUST validate every upstream record (section 3 and its record's rules) and MUST NOT
let a client's `PROBE_DONE`, `RENEW` or `RELEASE` affect a pair or grant it is not part of.
The server consumer MUST check each submitted element against what the server actually did,
never execute an untrusted element, and MUST answer verdicts with the digest of the exact
submitted element it verified. The protocol core verifies that digest before relaying an
acceptance.

## 12. Conformance vectors

`docs/spec/vectors.json` is generated by `tools/spec/vectors.c3` from the reference codec:

```sh
common/c3/c3c compile protocol/src/*.c3 tools/spec/vectors.c3 --build-dir build/spec --output-dir build/spec -o vectors
./build/spec/vectors > docs/spec/vectors.json
```

- The JSON header carries `"version": "4c4d5004"` and `"peer_version": "4c4d5084"`.
- `valid`: for every type, a full-width record and an all-zero-fields/empty-payload record,
  plus one extra element `PREVIEW` with flags 0 and a 5-byte element payload, with channel,
  type, flags, fields (unsigned decimal strings), payload bytes, list and the exact wire
  bytes. An implementation MUST decode the bytes to those values and encode the values to
  those bytes.
- `invalid`: records every decoder MUST reject (wrong channel, truncated body, short envelope,
  trailing byte, unknown type, type zero, list longer than 16, payload length over 1024).

The C3 codec generates them with `tools/spec/vectors.c3`; every implementation MUST pass them.
