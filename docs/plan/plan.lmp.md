# Latency Masking Protocol — implementation and evaluation plan

> **Historical design record.** This is the original plan for the four-delivery-policy design. The current protocol is specified in [../spec/lmp.md](../spec/lmp.md) (wire version 4): element streams with server-verified `VERDICT` digests and monotonic `COVERAGE` watermarks replace the four policies, baselines, recovery and decided operations. Keep this document for the original rationale and evaluation plan; where it differs from the specification or current code, the specification and code win.

**Status** Proposed v1 specification for EE-353, following the Stage 2 milestone. This document describes future work. Numerical settings are experiment defaults, not measured results. Revision 2 incorporates the plan audit: a fourth delivery policy for movement, streams decoupled from groups, a separate peer ENet host, a server-relayed preview baseline, a peer handshake record, the headless client and the remaining corrections. The full scope is retained.

## 1. Objective and success criteria

Reduce the time between publication by A and the first useful visible update at B when a direct route beats A → server → B. Preserve the server's ability to reject, modify, reorder or supersede operations. Measure both first visibility and authoritative confirmation. A preview changes the first metric and makes no promise about the second.

Build a reusable C3 protocol core, an ENet adapter, a server discovery service, a movement application adapter and a repeatable headless evaluation harness. Demonstrate application independence with a second, non-spatial ordered-event fixture. Keep the GPUI world as the visual demonstration.

A successful implementation must meet all of these conditions.

- Removing every peer route leaves the server session usable. Applications can start before discovery completes.
- A peer cannot commit state, advance an authoritative sequence, grant membership or keep a dead server session alive.
- An operation received through both paths has one canonical effect. After a final server checkpoint and draining previews, the receiver matches the server.
- The fast-path experiment shows a reproducible improvement in median first-visible latency over both server-only delivery and server-relayed preview delivery, so that the gain is attributable to the direct path rather than to skipping server ticks, snapshot batching and interpolation. Publish tail latency, confirmation cost, incorrect previews and bytes alongside it.
- A slow, disconnected or saturated peer cannot block server submissions. Peer discovery and connection costs remain bounded even for one large group.
- The protocol core knows nothing about coordinates, tick rates, cameras or GPUI.

Initial deployment assumes trusted participants on localhost or a directly reachable IPv4 LAN. Treat previews as unverified. Do not claim Internet-grade identity, confidentiality, NAT traversal, durable offline delivery, arbitrary automatic rollback or optimal peer selection. Exclude relaying, peer gossip, multi-hop routing and host migration from v1.

## 2. Starting point and integration boundaries

The ENet demo lives on the staging line; main still has the earlier HTTP transport, so LMP work starts from staging. It currently has a single upstream peer, two channels, 60 Hz input/simulation, 30 Hz absolute snapshots and six consecutive input directions per redundant batch. The server identifies players by connection, consumes commands in sequence and can skip obsolete commands. The snapshot acknowledges only the recipient. Remote rendering interpolates about two snapshot intervals (about 67 ms) behind.

Several details of the current code constrain the design:

- On the server path a remote input waits up to one tick (16.7 ms) for simulation and up to one snapshot interval (33 ms) for publication, then renders about 67 ms behind. On loopback or a LAN the network itself adds 0–2 ms. Most of the server path's visible delay is therefore batching and interpolation, not transport. The evaluation must separate the two (section 13).
- The client host is opened with one peer slot and no bound address. The bridge exposes a single event per poll with a timeout, and a boolean reliable flag.
- ENet's service call returns events one at a time in arrival order across all peers of a host and reads up to 256 datagrams per call. Prioritization between roles is impossible inside one host.
- ENet connect data is a single u32, currently the protocol version.
- The sending delay holds sampled inputs inside the client before they reach ENet, and the processing delay holds them on the server after receipt. Neither appears in ENet RTT statistics.
- After a stall the server discards non-idle commands beyond the six-sample history without applying them, while coverage advances past them.
- The only headless client is the release probe, which sends two inputs and exits.

These observations identify integration points, not filenames that must survive refactoring.

| Component | Owns | Must remain independent of |
|---|---|---|
| LMP core | Identities, streams, lifecycle, reconciliation events, routing decisions and budgets | ENet layouts, clocks read directly from OS, GUI |
| Discovery service | Authorized membership, sampling, introductions, pair admission and leases | Application payload semantics |
| Transport adapter | Upstream and peer ENet hosts, connection slots, role dispatch, RTT, queues, delivery flags, address handling | Application validation |
| Application | Stream policies, authoritative ordering decisions, state transitions, rendering and rollback | Peer enumeration and packet duplication |
| Evaluation harness | Clocks, path impairment, workloads, tracing, metrics and the headless scripted client | Interactive GUI timing for deterministic tests |

Place reusable code under a dedicated protocol/src module tree. Keep ENet ABI access in common/bindings/enet. Integrate at the client and server network loops. Add a headless client target that shares the client network code without GPUI: it plays a scripted motion workload, selects a delivery mode, and writes structured traces. The integration gates, workloads and evaluation all run on it. Preserve standalone builds, headless server and release probe. Follow current equivalent modules if the checkout evolves. Use a fake clock and in-memory transport for deterministic tests.

## 3. Protocol invariants and vocabulary

- A **group** represents an authorized audience. It is an authorization scope only. A **stream** identifies an ordering and reconciliation context. Each stream has one fixed delivery policy for its lifetime and a registered set of permitted groups. Every operation is published in exactly one of those groups: the publisher's current publication group for that stream, identified by its membership generation. A stream and its sequences are independent of group changes, so a publisher can move between groups without restarting its sequence.
- A **session** is a server-issued 64-bit incarnation ID, fresh on every join. Scope IDs to a server run. Invalidate all old sessions and routes on server restart or reconnect.
- An **operation ID** is (publisher session, stream ID, publisher sequence). Stream IDs are unique within a server run and never reused. Sequence numbers start at one and increase per publisher and stream. Reopen before wraparound.
- A **server revision** is a monotonically increasing canonical position within an ordered stream, distinct from a publisher sequence. Multiple publishers can have sequence 1 concurrently.
- A **route** is a directed permission to send previews on a specified scope. A **connection** is a physical transport association shared by routes in both directions.
- A **near recipient** is relevant, reachable, admitted within budget and expected to see a meaningful improvement. Location alone never qualifies a peer.
- Confirmed state is derived exclusively from server messages. Speculative state is disposable. A transport ACK proves neither application acceptance nor payload agreement.
- No peer forwards another publisher's operation. Every publisher submits its own operations to the server, even if no one is listening.

Each publication targets exactly one stream and is scoped to exactly one group. In v1 a generic stream permits a single group, and the movement stream of each player permits the spatial cell groups (or the single global group before the spatial milestone). Multiple shared groups reuse one connection. Avoid implicit multi-group fan-out of a single logical operation. Model a shared audience as one group when exactly-once application matters across overlapping audiences.

## 4. Application interface

Specify the following operations as C3 functions over explicit client/server contexts. Use byte slices for payloads, typed IDs and tagged result values. These signatures describe the contract rather than compilable declarations.

| Operation | Contract |
|---|---|
| register_stream(groups, policy, bounds) | Server registers a stream, its permitted groups and its payload, pending and recovery limits |
| publish_register(group), subscribe(group, priority) | Request independent publisher/subscriber membership. Activate only after server approval |
| unpublish(group), unsubscribe(group) | Stop local participation immediately and request authoritative removal |
| publish(stream, bytes) | Validate size and policy, reserve upstream queue space, assign ID in the current publication group, return ID or explicit error |
| service(now, events) | Advance transport, protocol timers and admission without blocking application rendering |
| resolve(id, decision, canonical_bytes) | Server application accepts, transforms or rejects a SPECULATIVE or AUTHORITATIVE submission. A transform whose canonical bytes exceed the stream's payload bound is refused as a server error, never sent |
| checkpoint(stream, revision, state, coverage) | Supply an authoritative replacement and the operations it settles. The only settlement for COVERED streams |
| close() | Cancel speculative state and release connections, leases and buffers |

Application events include ready, membership changed, preview, authoritative delivery, commit of matching preview, correction, rejection, expiry, checkpoint, route changed and session lost. Each terminal authoritative event carries enough canonical data to apply it even if its preview was dropped. Emit a single authoritative outcome per operation, not both a normal delivery and a second commit. COVERED streams emit checkpoint events carrying coverage instead of per-operation outcomes. Expiry is a local preview event and never a terminal server outcome.

Copy payload bytes into bounded owned storage before publish returns. Callback slices are valid for the callback duration. Deliver callbacks after protocol state transitions and outside locks. Queue callback-generated publications for the next service iteration. Return explicit errors for invalid stream, unauthorized, not ready, too large and upstream backpressure. Peer queue failure only increments a metric.

### Delivery policies

| Policy | Authoritative path | Preview semantics |
|---|---|---|
| AUTHORITATIVE | Reliable ordered server stream | Never preview. Use for irreversible effects |
| SPECULATIVE | Reliable submissions and canonical decisions ordered by server revision | Reversible events with complete payloads and rejection outcomes |
| LATEST_STATE | Replaceable server checkpoints with monotonic revision | Newest complete value supersedes older values for that publisher and stream |
| COVERED | Unreliable or redundant submissions, settled only by checkpoint coverage per publisher and stream. No per-operation decision, rejection or canonical copy | Incremental operations replayed above the latest covered sequence. A checkpoint that covers a sequence settles it whatever the server did with it |

The movement demo uses COVERED: an application-specific input-history codec on channel 0 and per-player consumed-through coverage in each snapshot. A movement input is an incremental operation, never a replaceable absolute value. COVERED suits operations the server may apply, skip or discard by its own rules without reporting each one, as long as it periodically publishes complete state with coverage. The generic fixture uses SPECULATIVE. Together the two fixtures exercise both settlement models of the same core. The application must explicitly support reconstructing its displayed state. If it cannot, use AUTHORITATIVE. No irreversible external action may run from a preview.

### Second application fixture

Use a headless shared list of byte strings. Two publishers append concurrently. Server accepts some, transforms others and rejects a known subset according to a deterministic script. Display pending entries separately, order committed entries by server revision and remove matching pending IDs. Exercise binary data including empty bytes, embedded zeroes and non-UTF-8 values. No movement or rendering code may be linked into this fixture.

## 5. Directional interests and membership

Let Pᵢ be the groups client i publishes to and Sⱼ the groups client j subscribes to. Direction i → j is relevant precisely when i differs from j and Pᵢ ∩ Sⱼ is nonempty. Publishers need not subscribe. Subscribers never become candidates for each other solely by sharing a subscription.

Example with A publishing groups 1 and 2, B subscribing to 1, C subscribing to both, and D subscribing only to 3. B and C are candidates for A. C uses a single physical connection. A group 2 publication can preview only to C. No reverse right follows automatically.

Maintain dense arrays of publishers and subscribers per group plus ID-to-index maps for swap-delete and random access. Maintain reverse client memberships to support disconnect cleanup. Check application authorization before storing memberships or disclosing an endpoint. Never distribute complete membership directories for discovery.

1. Server approves publication and subscription roles independently. Assign a fresh membership generation on each grant.
2. On subscribe, send a baseline with revision, then deliver canonical changes after that revision. Buffer only bounded in-flight deltas during setup. Restart baseline acquisition on overflow.
3. Enable preview application only after a baseline and a valid directed grant covering both membership generations exist.
4. On unsubscribe, stop accepting affected previews immediately, discard their overlays and retire corresponding grants. Preserve unrelated directions and groups.
5. Notify affected active partners on server-side revocation. Recheck grants against generations upon delayed control messages. Rejoining requires a new baseline. A stale grant cannot revive an old subscription.
6. When a previously empty group becomes relevant, use normal exploration or a coalesced refresh request. Never broadcast join announcements to every member.
7. **Grant transfer.** When a publisher's publication group for a stream changes and an active recipient still subscribes to the new group, the server replaces the directed grant in one control message on the existing route: new grant ID, new publisher generation, same physical connection, no new probe, reservation or acceptance round. The stream and its coverage are unchanged, so the recipient's existing baseline remains valid and no new baseline is needed. Previews scoped to the old generation are dropped from the moment the transfer is sent. Recipients that no longer subscribe lose the grant as in step 4. Full admission is required only for recipients that become newly relevant.

Bound memberships per session to 64 publication and 64 subscription groups initially. Keep group selection uniform in v1. Reserve optional positive weights for publication frequency or explicit priority experiments. Cache weighted sampling tables when weights change. Keep a nonzero exploration probability for every eligible group.

## 6. Bounded candidate discovery

### Sets and constraints

For each publisher define R as the logical set of interested recipients, D as the bounded table of known candidates and N as the active outgoing neighbourhood. After invalidations, N ⊆ D ⊆ R. R is never constructed in full. Incoming-only routes have their own table. Count a peer in D once regardless of shared groups.

| Parameter | Initial default |
|---|---:|
| Outgoing active recipients | 4 |
| Incoming active publishers | 4 |
| Active physical peer links | 8 |
| Candidate records including outgoing active | 8 |
| Extra simultaneous probes or handshakes per endpoint | 2 |
| Bootstrap draws | At most 32 |
| Exploration | 2 fresh candidates every 10 seconds |
| Reevaluation | Every 2 seconds |
| Candidate refresh on membership change | Coalesce to at most one request per 2 seconds |
| Minimum saving to enter / retain | 10 ms / 5 ms |
| Replacement improvement / minimum tenure | 20% / 10 seconds |
| Failed candidate cooldown | 30 seconds, doubling to 5 minutes |

The server connection is reserved separately. These are tunable caps, not target occupancy. Validate limits on startup. Keep candidate capacity at least the outgoing cap and provide exploration space when enabled.

### Sampling algorithm

A request carries the current session, a request ID, desired count and bounded exclusions. Derive the publisher's authorized groups from server state. Exclude self, current candidates, blocked peers and recent failures. Keep at most 16 recent cooldown records in addition to the candidate table. Rate-limit requests per session and jitter exploration timers to avoid synchronized bursts.

    sample(publisher, requested, exclude):
        q = min(requested, candidate_limit)
        result = empty bounded map keyed by session
        if q == 0 or no publication groups: return result
        repeat at most 4*q times:
            g = sample one registered publication group
            if subscriber array of g is empty: continue
            j = random element of subscriber array of g
            if self, excluded, duplicate or departed: continue
            if unauthorized or no feasible capacity: continue
            record j and one matching group g
            if result.size == q: break
        return result even if underfilled

Use a reproducible seed in tests. Intermediate filters can only reduce the returned set. Capacity information is advisory until admission. An existing physical connection can accept a new direction if directional slots remain. Return opaque candidate IDs and a matching group first. Disclose reachable endpoints only after both sides agree to a probe.

Before filtering, the probability of proposing j in one draw equals the sum over shared groups of the probability of choosing that group divided by its subscriber count. This favors small groups and multi-interest pairs. Measure the bias. Repeated independent draws with useful probability p yield chance 1 − (1 − p)^m of at least one success after m draws. Exclusions, churn and capacity invalidate strict independence in live runs.

### Refresh and admission

- Bootstrap after membership approval. Fill vacancies before replacing cached standby records. Do not evict an active route to create exploration space.
- Keep standby metadata without open sockets. Reprobe measurements older than 30 seconds before admission. Remove unselected standby entries after 60 seconds.
- Ask the server for a short-lived paired introduction. Reserve a temporary slot at both endpoints. Expire incomplete probes after 3 seconds. A full recipient declines without disturbing existing traffic.
- For simultaneous proposals, server serializes by unordered session pair. Lower session ID initiates the physical ENet connection. Initiator choice never determines publication direction.
- Bind the peer slot to a server-issued, pair-specific introduction ID and the expected sessions. Peer links connect with their own connect data (the protocol version with bit 7 set, 0x4c4d5083), so a peer host never mistakes a stray server-protocol connection for a peer and the server host refuses peer connect data. Immediately after CONNECT each side sends a Peer hello on channel 3 carrying the introduction ID, both sessions and its role. Drop any channel-2 or probe traffic that arrives before a valid hello from the expected session, and drop the connection if no valid hello arrives within the probe timeout. The introduction advertises the IPv4 address the server observes on the upstream connection together with the peer-host port the client reports when it joins; on a reachable LAN without NAT the pair is the peer host's endpoint. Reject unmatched or expired handshakes.
- After a successful probe, request directional admission. Recheck membership, endpoint capacities and allowed scopes. Server serializes reservations, recipient accepts, then server issues a fresh directed grant ID per approved group. A new shared group on an existing link requires a grant but no new socket.
- Make each reservation idempotent by request ID. Release on timeout, decline or departure. Keep committed reservations until release, disconnect or expiry of a 30-second lease renewed every 10 seconds. Batch renewals per connection.
- For replacement, retain the old route during probing. Reserve a swap tied to its old ID. On approval disable the old direction before enabling the replacement. Release its socket only when no reverse route or other group needs it. If approval fails, retain the old route.
- Loss of all relevant interests, disconnect and revocation bypass tenure. After 30 seconds without useful traffic demote an idle direction. Retry previously unreachable candidates with bounded cooldown. Record declines separately from network failures.

Candidate states are discovered → probing → standby → offered → active. Failed attempts enter cooldown. Store physical connection state independently from each directed grant. Incoming and outgoing budgets apply even when both directions share one physical connection.

## 7. Path measurement and selection

Estimate one-way times from smoothed RTT divided by two until matched application measurements exist. This assumes roughly symmetric links. Include actual upstream queue delay, server processing, simulation and dispatch waits in the indirect estimate. Share only the necessary server RTT and timing estimates for authorized candidates.

ENet RTT never includes the injected delays, so they enter the estimate explicitly. upstream_queue is the publisher's measured time from sampling to ENet send, including any injected sending delay. server_wait is advertised by the server on channel 3 every reevaluation period: its configured processing delay plus the measured mean wait for the next simulation tick and the next snapshot or relay dispatch for that stream. A harness delay applied beneath ENet appears in RTT and must not be added again.

    direct = peer_queue + RTT(i,j)/2
    indirect = upstream_queue + RTT(i,S)/2 + server_wait + RTT(S,j)/2
    estimated_saving = indirect - direct

Take three short request-response probes spaced 100 ms apart, accept two valid replies and use their median. Time out the full attempt after 3 seconds. Refresh active links every 2 seconds using ENet statistics and application feedback. Mark a missing measurement unknown, not zero. On suspected stall stop previewing after two missed reevaluations and recheck reachability.

Once active, match peer and canonical arrivals by operation ID on the receiver's monotonic clock. Record signed lead as canonical arrival minus preview arrival, including negative values for late copies. Retain a bounded recent-ID cache for late measurement even after dropping the preview from application processing. Report per-route aggregates every 2 seconds. Never use peer feedback for authoritative acceptance.

- Track relevant publication rate F, fraction Q of eligible operations that arrived early and matched, and mean positive lead L among those useful previews. Include missed and corrected previews in the denominator of Q. Compute U = F × Q × L, summed across granted groups. Units are milliseconds of useful lead per second.
- Use estimated savings and Q = 1 for unexplored links, with observed group publication rates or an initial rate of one per second. Refresh estimates using an exponentially weighted mean with new sample weight 0.25.
- Enter above 10 ms estimated saving. Retain above 5 ms. Demote on two consecutive evaluations below retention or with zero useful previews despite ongoing publications. Require at least eight resolved samples before judging measured quality.
- When full, replace the lowest eligible route only if challenger utility exceeds 1.2 times its utility after minimum tenure. Break ties by session ID. Recheck physical and directional capacity independently.
- Store estimates separately for each direction. A receiver missing a better candidate because of its incoming cap may decline until a slot becomes free. Report this fairness limitation. The algorithm approximates a useful neighbourhood without global optimization.

For movement, a snapshot covering several inputs gives a common confirmation time. Report checkpoint coverage and visible correction distance separately from exact per-operation matches. Use positive lead and absence of a material positional correction as a labeled proxy for usefulness in this adapter.

## 8. ENet adapter and wire contract

Bump connect data from 0x4c4d5002 to 0x4c4d5003 for client-server connections. Peer links use 0x4c4d5083 (section 6). Require matching builds. Reject unsupported versions cleanly and retain a server-only mode under the same new version. Keep the current release probe operational with peer discovery disabled.

| ENet channel | Delivery | Contents |
|---|---|---|
| 0 | Unreliable sequenced | Demo redundant upstream input histories (COVERED submissions) |
| 1 | Unreliable sequenced | Absolute demo world snapshots (COVERED checkpoints) |
| 2 | Unreliable unsequenced | Peer previews, server-relayed previews in the relay baseline, probe request/reply and replaceable generic data |
| 3 | Reliable ordered | Control, membership, grants, revocation and recovery |
| 4 | Reliable ordered | Generic event submissions and canonical outcomes |

Channel 2 needs explicit application ordering and deduplication. Avoid losing a preview on one stream because an unrelated packet on another stream arrived first. Extend the bridge from a boolean reliable flag to an explicit delivery enum. Test each flag against the vendored ENet version. Never assume ordering across channels. Version and baseline checks control activation.

### Transport work

1. Extend the C bridge and C3 bindings with local host bind on an ephemeral port and lookup of the bound port, connect on an existing host with per-connection connect data, endpoint lookup, RTT statistics, peer-slot lookup, explicit disconnect, the delivery enum in place of the reliable flag, and a wait on several hosts' sockets. Keep ENet struct layouts in C.
2. Give each client two ENet hosts. The **upstream host** has exactly one peer, the server, and keeps today's connect path. The **peer host** is bound to an ephemeral port and sized for the active link budget plus the probe budget plus a small pending-inbound allowance (8 + 2 + 2 at defaults). It accepts only peer connect data and immediately releases unknown connections. Record slot generation and role across reuse. Skip creating the peer host in server-only mode.
3. Replace single-peer receive handling with role-aware dispatch. Role follows the host: only events from the upstream host can carry authority, membership, grants or relayed previews. A peer disconnect, malformed preview or saturated peer queue is local to that route. Only valid server activity refreshes the server deadline.
4. Own both hosts on the client network thread. In each iteration, service the upstream host with a zero timeout until it has no events or a per-iteration bound is reached, then service the peer host up to its own bound of events, then recheck timers. Wait on both sockets together (ENet's socket-set select, or a 1 ms alternation where unavailable) so that neither host's wait delays the other. Because ENet reads up to 256 datagrams per service call, only a separate host isolates server traffic from a peer flood; the per-iteration bounds then limit the time spent on peers. Avoid waiting on discovery in the input loop.
5. Encode the operation body once. Queue the upstream submission before copies for eligible near recipients, then flush once per service iteration. Use separate immutable envelopes where route metadata differs. No synchronous server ACK wait. Queue order is a local invariant, not a guarantee of physical wire order.
6. Keep the upstream queue independent of optional previews. If the authoritative submission cannot be queued, fail the publication and send no previews. Drop optional previews on congestion.
7. **Upstream enqueue** means entry into the upstream queue, including its scheduled part. With an injected sending delay the submission enters the scheduled queue first and leaves it when due, while previews go out immediately. The invariant, and its test, are about queue entry, never about wire order: with sending delay, previews legitimately reach the wire before their upstream copy.

### Encoding

Use explicit big-endian fields and checked lengths. Keep the current 1,200-byte application packet ceiling. Use a compact versioned type tag on multiplexed channels. Retain the dedicated compact movement codecs on channels 0 and 1. Reject invalid channel/type/role combinations, trailing data and oversized messages before allocating. Size the bridge event buffer for the full ceiling.

| Record | Required fields |
|---|---|
| Generic envelope | type u8, flags u8, body length u16 |
| Operation body | session u64, stream u64, sequence u64, payload length u16, bytes |
| Preview | grant u64 followed by operation body |
| Canonical event | revision u64, outcome u8, operation body with canonical payload |
| Rejection | operation identity, reason u16, no committed effect |
| Subscription | group u64, requested role u8, generation u64 on approval |
| Discovery | request u64, count u8, bounded exclusions and candidate records |
| Introduction | pair ID, sessions, IPv4 address, UDP port, relative expiry |
| Grant | ID, publisher, subscriber, group, both generations, lease duration |
| Grant transfer | old grant ID, new grant ID, new group, new publisher generation |
| Peer hello | introduction ID, sender session, expected partner session, role u8 |
| Probe | pair ID, nonce, echoed sender timestamp |
| Server timing | stream, advertised server_wait u32, processing delay u32 |
| Checkpoint | stream, revision, baseline generation, application coverage and state |
| Recovery | stream, generation, last applied revision, reason |

Use u64 for IDs, generations, revisions and nonces, u32 for millisecond durations and u16 for ports. Validate a preview's grant against the publisher's current publication group and generation for that stream, and that group against the stream's registered permitted groups. Never validate against a single group fixed per stream. Verify the publisher against its bound transport role. Introduction IDs correlate trusted-LAN handshakes and do not authenticate hostile Internet peers.

Limit generic payloads to 1,024 bytes in v1. Canonical payloads obey the same bound: a canonical event is 4 + 9 + 26 bytes plus the payload, which fits the 1,200-byte ceiling only while the payload stays at or under 1,024 bytes. Application-defined bytes are opaque. Larger logical values require application segmentation or a later transport extension. Split long control lists into bounded records. For a baseline exceeding one packet, send ordered begin, indexed chunks and end on channel 3, capped at 64 KiB per assembling stream. Discard incomplete baselines after 5 seconds and request a fresh one. Never expose partially assembled state.

### Authority and failure handling

Server validates session, publication permission, stream policy, payload bounds and application rules. Deduplicate submissions by operation ID. For SPECULATIVE and AUTHORITATIVE streams, require consecutive publisher submissions on the reliable channel. COVERED streams accept redundant unreliable submissions, deduplicate by sequence, and settle them only through checkpoint coverage; the server sends no per-operation decision or rejection for them. Cache the most recent 256 decisions per publisher stream, answer known repeats idempotently and require resynchronization for stale unknown repeats. Do not retry old IDs across sessions.

Distribute accepted or transformed events in server revision order to authorized subscribers. Send the publisher its own decision exactly once even if it also subscribes. Deliver explicit rejection to the publisher and current subscribers that may hold a preview, including peers whose route expired during processing. Never rely on a rejected publisher to relay its rejection. For v1, sending rejection IDs to the whole authorized audience avoids maintaining per-operation recipient lists.

On upstream loss stop speculation, discard overlays and grants, notify the application and use the existing reconnect flow. Reconnect obtains a fresh session, subscriptions and baselines. Never silently resubmit unresolved operations. Slow canonical consumers receive a bounded recovery attempt or an explicit disconnect rather than unbounded server queues.

## 9. Continuous reconciliation

Maintain independent confirmed and pending state per stream. The protocol tracks IDs, payloads and deadlines. The application supplies deterministic folding or a disposable rendering overlay. The server's decision is final even if preview expiry already occurred.

    displayed = application_rebuild(confirmed, eligible_pending)

| Event | Receiver action |
|---|---|
| Authorized fresh preview | Store once, timestamp, apply provisionally |
| Duplicate preview | Ignore; never extend the original deadline |
| Same ID with differing peer bytes | Suppress the conflicting copy, record discrepancy and await server |
| Canonical arrives first | Apply once, remember outcome, suppress later previews |
| Same ID and identical canonical bytes | Commit in server order, remove pending entry and rebuild dependent overlays |
| Same ID and changed bytes | Replace with canonical event, remove old preview and replay remaining operations |
| Rejection | Remove pending entry, remember resolved identity and rebuild |
| Revision gap | Suspend affected stream, buffer bounded later events and request baseline |
| Preview expires | Remove provisional effect, suppress duplicate resurrection and allow later canonical delivery |
| Peer disconnect | Stop that route, discard its provisional overlay and continue via server |
| Membership revoked | Remove affected overlay and invalidate generation before accepting new packets |

The table applies to SPECULATIVE and AUTHORITATIVE streams (AUTHORITATIVE has no previews, so only its canonical rows apply). LATEST_STATE follows the rules under Ordering and recovery.

### COVERED streams

A COVERED stream has no per-operation canonical event. The receiver keeps, for each publisher and stream, the latest checkpoint state with its covered-through sequence, plus a ring of unique previewed operations above it.

| Event | Receiver action |
|---|---|
| Authorized fresh preview | Store once by sequence, apply by replaying the contiguous run above coverage |
| Duplicate or overlapping preview batch | Ignore samples already stored; never extend deadlines |
| Checkpoint with coverage c | Replace the base state, discard every stored operation at or below c, replay the rest. Operations at or below c are settled whether the server applied, skipped or discarded them |
| Gap above coverage | Replay only up to the gap; wait for redundant history or the next checkpoint |
| Preview expires | Remove its effect and drop it; the next checkpoint settles it. No suspension is needed while checkpoints keep arriving |
| No checkpoint within the expiry window | Suspend previews for that publisher and stream until a checkpoint arrives |
| Peer disconnect or revoked grant | Drop that publisher's preview ring and fall back to checkpoint state |

Because a server may discard operations without reporting each one (the movement server does so after a stall), a COVERED preview can be correct input and still be corrected. Classify corrections by cause in traces: the server logs each discarded sequence, so the analysis separates stall-induced corrections from genuine disagreements.

### Ordering and recovery

- For ordered events, use server revision for permanent order. Pending order is local arrival order with ID tie-breaks. Buffer same-publisher out-of-order previews only within the window. Apply the contiguous prefix for order-dependent operations. A missing preview never blocks canonical processing.
- Assign consecutive revisions only to committed events. Rejections settle publisher sequences independently. Process publisher decisions in sequence per stream. Carry resolved-through coverage in recovery baselines, including rejected sequences. An authoritative baseline must describe both canonical state and the IDs it settles.
- Keep a resolved-through sequence per publisher plus a bounded sparse window for early decisions. Drop previews at or below that sequence. If coverage is ambiguous or a gap exceeds the window, stop previewing and request a fresh baseline. For publishers joining an existing stream, establish sequence coverage before the first preview.
- For LATEST_STATE compare revisions and replace by full value. Do not replay old values or coalesce incremental operations. Superseded previews need no individual verdict when a canonical replacement explicitly covers them.
- During recovery install a complete baseline atomically, remove covered operations, process any newer contiguous canonical records and enable previews only after coverage is known. Restart recovery on overflow. Independent streams continue normally.
- Default bounds per stream are 256 pending operations and 64 KiB, with a 1 MiB aggregate client preview limit. At capacity refuse new speculative work, never evict confirmed data. Bound recent expired-ID tracking and request fresh coverage before forgetting unresolved expired IDs.
- Initial expiry is 1 second. After eight matches use the smoothed preview-to-confirmation mean plus four estimated deviations clamped to 250 ms–5 seconds. Configure the movement demo's initial allowance to include intentionally injected delays up to 4 seconds combined. Deadlines use local monotonic time.
- On expiry suspend the affected publisher/stream, clear its previews, and request status or a checkpoint. Resume on authoritative coverage through the expired sequence or a fresh baseline and route generation invalidating the old previews. A fabricated high sequence must not permanently poison the stream. Rotate grants on recovery and never advance authoritative coverage from peer claims.
- A timeout expresses insufficient evidence to continue displaying a preview. Only an explicit server decision or covering checkpoint resolves it. Never run a global periodic pause.

### Worked traces

1. Preview A:42 appears. Canonical A:42 has identical bytes. Commit once even if the renderer had already drawn it.
2. B:7 appears locally before A:43, but the server commits A:43 first. Rebuild from canonical A:43 with pending B:7, then commit B:7 in its assigned position.
3. A:44 expires. A retransmitted preview cannot resurrect it. A later canonical acceptance still applies once.
4. A peer sends invented operation A:999. The receiver's window and recovery logic bound its effect. No server watermark changes. The next valid baseline restores the stream.
5. COVERED movement: B previews A:51–53 as three moves. The server stalled and discarded A:51, then publishes a snapshot covering through 53 with two moves applied. B replaces its base, drops 51–53 and shows the server position. The trace classifies the correction as stall-induced, not as a disagreement.

## 10. C3 movement demonstration

### Authority and codec

Preserve 60 Hz local input sampling, normalized movement, existing local reconciliation, server validation, one movement step per tick, 30 Hz snapshots and the six-sample redundant history. Each sampled direction, including idle, has its own sequence. A batch ending at n with length h represents n − h + 1 through n. One overlapping batch must never cause duplicate movement.

Change the snapshot to a recipient u32, server tick u64 and one 16-byte record per player consisting of ID u32, x and y u16 each at existing precision and consumed-through sequence u64. With 32 players the dedicated snapshot body is 524 bytes. Derive the local acknowledgement from the recipient's record. Bind demo player IDs to session incarnations through server control. Do not reuse an ID within a run. Missing mapping disables previews until resolved.

The movement stream of each player is a COVERED stream and the snapshot is its checkpoint. Consumed-through means all preceding commands are settled, including idle, skipped and obsolete commands. It does not mean every command moved the player. Publish coverage even when position did not change. The snapshot position is authoritative. Reject regressing ticks and invalid local acknowledgements. A dropped snapshot cannot prevent decoding the next one.

Keep the compact redundant input body upstream. Wrap the same body with session, stream and grant IDs for peers. Validate every decoded direction and expand sequences before deduplication. Continue repeating recent upstream inputs as today. When upstream delay is injected, build peer histories from newly sampled commands independently of the delayed upstream send cursor. Track each path's cursor separately. Repeating peer history must not depend on a fast upstream ACK.

### Remote rendering

For each remote player keep latest canonical position and coverage, current stream generation, pending input ring and previous rendered position. Keep the existing interpolated history updated even while a preview route is active.

1. Start from the latest confirmed position. Replay only unique contiguous commands above coverage with the same movement function as the server. Wait for redundant history or a checkpoint to fill gaps. Never invent directions or extrapolate indefinitely.
2. When a newer snapshot arrives, replace the base, discard every command at or below coverage and replay the rest. If a checkpoint moves past a missing input, that gap is resolved.
3. Render active near players from this prediction without the normal two-snapshot delay. Smooth visible correction offsets over 100 ms. Snap on spawn, a new session or a discontinuity larger than one box width. Keep the server overlay at the unsmoothed authoritative coordinates.
4. On route loss blend back to ordinary interpolation over 100 ms. Never blend across session IDs. Keep local prediction and camera behaviour unchanged.
5. Verify a horizontal input advances 3.5 world units at 210 units/s and 60 Hz. Starting from 100 at sequence 50, previews 51–53 show 110.5. A snapshot of 107 through 52 still displays 110.5. A snapshot of 103.5 through 52 yields 107 before cosmetic smoothing.

### Spatial interests

Implement global membership first. Then partition the 1000 × 1000 world into 25 cells of 200 × 200. Use the server-confirmed box center, clamped to grid bounds. A player publishes in its current cell and subscribes to that cell and the eight adjacent cells clipped at edges. The server derives spatial rights. A client cannot expand them by reporting a position.

Keep one movement stream, and so one stable sequence, per player across cell changes. The stream permits all 25 cell groups and each operation is published in the player's current cell group (section 3). Scope preview batches to one publication generation and trim earlier samples at cell boundaries. Server history still covers every sample. When a player changes cell, gate previews of the old generation immediately. Recipients that still subscribe to the new cell receive a grant transfer on their existing route (section 5, step 7); the world feed already gives them a baseline, so previews resume after one server-to-recipient control message. Only recipients that become newly relevant go through discovery and admission. Reuse physical connections that retain relevance.

At 210 units/s a player crosses a 200-unit cell in about 0.95 s, so transfers are frequent. Measure the preview-off time per crossing and the transfer message rate, and report them with the spatial results.

For the first spatial experiment keep the same complete 30 Hz server world feed in every mode, including off-screen markers. Cells control speculative eligibility only. Label this clearly as an overlay scaling experiment. Demonstrate actual subscriber-filtered canonical delivery in the generic fixture. A separate follow-up can split the demo into high-rate nearby state and low-rate distant summaries. Do not change authority traffic midway through a latency comparison.

### Operator controls

Expose server-only, server-relayed preview, full mesh, bounded random and adaptive modes through the headless client and a client selector applied on reconnect. In server-relayed preview mode the server forwards each received input batch on channel 2 to the publisher's authorized subscribers as soon as it arrives, before simulation, snapshot or processing delay, and clients replay it with the same remote-rendering path as a peer preview. It needs no peer host, no discovery and no grants beyond membership. Default to server-only until integration gates pass. Keep existing sending and processing delay controls. Label upstream sending delay explicitly and add separate peer delay, loss and jitter controls to the harness. Preserve the headless probe and existing GUI defaults.

Show active incoming/outgoing counts, candidate count, selected route, last smoothed RTT, matched lead, pending previews, corrections and expiry count in a compact optional diagnostics panel. Keep unsmoothed server outlines available. Visualize active links and directed grants in a debug view only. Report unavailable measurements as unknown.

## 11. Resource model and scaling claims

Let n be clients, s average memberships, K physical link cap, M candidate cap, A draw limit, E fresh candidates per interval, f publications per client per second and r mean audience per publication.

| Resource | Cost or upper bound |
|---|---|
| Membership index | O(ns) |
| Candidate records | O(nM) |
| Active direct connections | At most floor(nK/2), excluding n upstream links |
| Temporary probe endpoints | At most 2n at defaults |
| Bootstrap draws | At most nA per bootstrap round |
| Exploration draws | At most 4nE per round, plus rate-limited membership refreshes |
| Ranking | O(nM log M) per evaluation round |
| Optional preview transmissions | At most n × f × outgoing cap per second before headers and redundancy |
| Canonical logical deliveries | O(nfr) for bounded-size events |

Assume indexed constant-time membership checks, bounded groups per session, bounded message sizes and one candidate per sampled draw. Count rejected probes and failed attempts. Include control traffic, candidate reserves, pending histories, transport slots and lease expiry work in measurements. Avoid per-client scans of all sessions even when most candidates are ineligible. Use indexed active routes for revocation and timers or bounded periodic scans of active records.

With fixed budgets the overlay grows linearly. For 10,000 clients and eight physical links, at most 40,000 active peer connections exist versus 49,995,000 in a full mesh. This describes a mathematical cap, not demonstrated capacity. A global audience still implies quadratic logical delivery. The demo's all-player snapshots also have quadratic aggregate state bytes. Do not infer full-system linear scaling from a bounded overlay.

## 12. Verification strategy

### Deterministic tests

| Area | Cases and required assertions |
|---|---|
| Codec | Round trips, binary/empty payload, malformed length, unknown type, excessive size, zero/overflow IDs, invalid role and version |
| Membership | Publisher-only, subscriber-only, mutual, disjoint, shared groups, stale generation, removal during handshake, reconnect |
| Discovery | Empty group, self-only, duplicates, saturated recipients, huge group, seed reproducibility, underfilled response, no more than 4q draws |
| Admission | Simultaneous offers, timeout, declined swap, reverse route reuse, probe flood, stale lease, slot reuse and cleanup, Peer hello mismatch, grant transfer on group change, transfer racing a revocation |
| Estimates | upstream_queue includes injected sending delay; advertised server_wait includes processing delay; a beneath-ENet delay is not counted twice |
| Selection | Fast/slow path, asymmetric estimates, jitter at thresholds, tenure, failed probes, cooldown, idle eviction and changing capacity |
| Dispatch | Upstream queue entry (scheduled part included) precedes every preview, including with injected sending delay; no upstream wait; no preview after upstream refusal; peer backpressure isolated |
| Transport | Upstream events serviced before peer events; peer flood bounded per iteration and unable to delay a snapshot beyond one iteration; peer host refuses server connect data and server host refuses peer connect data; traffic before Peer hello dropped; missing hello times out |
| Reconciliation | All permutations of preview and decision, duplicate history, mismatched payload, rejection, canonical reorder, gap, expiry then late acceptance, baseline restart. COVERED: checkpoint before, between and after previews; coverage past a gap; coverage past discarded operations; no checkpoint within expiry |
| Isolation | One stalled stream cannot pause another. A peer cannot refresh server liveness, submit authority or affect another publisher |
| Movement | Idle coverage, overlapping batches, skipped inputs, stall discard classified as stall-induced, world boundaries, diagonal motion, cell transitions with and without grant transfer, smoothing and fallback |
| Generic fixture | Two publishers, identical per-sender sequence values, canonical reordering, transforms at and over the payload bound, and final list identical at all authorized subscribers |

Add seeded event-sequence tests that reorder, duplicate, delay and drop preview events. End each trace with canonical coverage and assert convergence, at-most-once effects, empty settled overlays and all resource bounds. Print the seed and minimized failing event sequence where available.

### Integration gates

- Build the server, the client and the headless client with the repository C3 toolchain. Run common/c3/c3c test, common/c3/c3c build server, common/c3/c3c build client and the headless client's build where the local setup provides that path. Preserve headless startup and client --probe 127.0.0.1 8080.
- Exercise a real ENet server with at least three headless clients. Verify A → B only, mutual reuse, disjoint C, candidate saturation, peer exit, server exit, reconnection and stale delayed packets.
- Verify the direct socket path on loopback and two LAN hosts where available. Unreachable endpoints must cleanly fall back. Keep synthetic transport tests distinct from real network results.
- Manually verify smooth movement, authoritative outlines, peer diagnostics, peer loss and clean restoration. Check supported platform builds through the existing release workflow.
- Run capacity experiments beyond the 32-player world using the in-memory discovery service with stub endpoints. Do not raise MAX_CLIENTS or exceed the snapshot packet cap to simulate a large network.

## 13. Stage 2 evaluation protocol

### Baselines

1. Server-only with current local prediction and remote interpolation.
2. Server-relayed preview: the server forwards input batches on receipt and clients replay them like peer previews. It removes tick, snapshot and interpolation waits without any direct path, so adaptive LMP minus this baseline is the gain the direct path itself provides. Make it the principal comparison.
3. Full mesh with direct previews regardless of measured benefit. Restrict to small controlled runs and explicitly configure experimental budgets to n − 1.
4. Bounded random peers, same directional eligibility, capacity and reachability checks as adaptive mode, without scoring.
5. Adaptive LMP with sampling, path selection, replacement and continuous reconciliation.

Use the same workload, seed, server frequency, snapshot rate, membership pattern, delay profile and canonical policy in paired trials. Run a matched-rendering control with interpolation disabled for server-only, server-relayed and adaptive modes. Also report arrival-level timing to isolate transport improvement from rendering changes.

### Workloads

| Trial | Configuration and intent |
|---|---|
| Two-client fast path | 80 ms A → server, 90 ms server → B, 3 ms A → B, mirrored reverse paths. Verify early visibility against server-relayed preview, not only server-only |
| Unimpaired LAN | No injected delay on loopback and on two LAN hosts. Report how much of the saving over server-only the relay baseline already captures |
| Slow peer | 10 ms per server leg, 150 ms direct. Verify no sustained speculative route |
| Mid-run loss | Disable peer path halfway, keep both server paths alive. Verify continued authoritative movement |
| Changing conditions | Ramp direct delay from 5 to 200 ms and back. Measure switching delay and churn |
| Impairments | Sweep extra jitter 0/10/30 ms and independent loss 0/1/5% on direct and server paths separately |
| Disagreement | Deterministic transformation, rejection, reorder, missing preview and delayed confirmation |
| Changing interests | Cross cell boundaries and rapidly unsubscribe/resubscribe while operations remain pending |
| Discovery scale | 10, 100, 1,000 and 10,000 simulated sessions. Uniform small groups, skewed groups, one popular publisher, one popular subscriber and one global group |
| Budget sweep | Outgoing and incoming caps 1, 2, 4, 8 and 16. Scale physical cap and candidate pool to twice the directional cap. Compare benefit and cost |

Use a seeded delay scheduler in the harness. For transport-loss experiments impair datagrams beneath ENet so retransmissions remain meaningful. Where practical repeat selected trials with isolated Linux NetEm paths. Label post-delivery application drops separately. Never apply network impairment to unrelated host traffic.

Start with 5 seconds warmup, 60 seconds measurement and 10 paired seeds for principal comparisons. Use longer 180-second runs for exploration and churn. Record startup separately. Inject identifiable motion onsets separated by idle periods plus continuous movement. Do not count idle commands as visible events.

### Metrics and artifacts

Record monotonic timestamps for generation, upstream enqueue, actual dispatch, server receipt, decision, peer receipt, canonical receipt, display submission and correction. Include trial ID, seed, mode, session, stream, operation, group, path and server revision. Use a verified common monotonic timebase on one machine. Across machines use receiver-local matched lead unless clock synchronization uncertainty has been measured. Label render submission as a proxy unless frame presentation is instrumented.

- First-visible latency = first frame reflecting the operation minus generation time. Record operations never visible, coalesced or rejected separately.
- Confirmation latency = canonical receipt minus generation time. Report accepted and rejected operations separately.
- Arrival lead = canonical receipt minus matching preview receipt. Report late arrivals, missed previews and previews expired before authority.
- Useful visible saving = paired baseline first-visible time minus LMP first-visible time for matching workload events, reported against both server-only and server-relayed preview. Separate erroneous early displays from successful previews.
- Correctness metrics include mismatch rate, rollback count and distance with stall-induced corrections reported separately, duration of incorrect display, convergence after recovery and unresolved operations at teardown.
- Spatial metrics include preview-off time per cell crossing and grant-transfer rate.
- Resource metrics include payload and transport bytes by path, packets, peak memory, sample attempts, candidate checks, active/probing degrees, discovery success, utilization, churn, time to first beneficial route and per-client benefit distribution.

Write run configuration, revision, raw structured traces, per-run summaries and reproducible analysis scripts. Report medians and p95, paired differences by seed and counts for excluded or missing observations. Plot useful savings against connection budget, control overhead against population, route selection over time and correction frequency against impairment. Do not present projected values as observations.

## 14. Delivery order and exit gates

| Milestone | Deliverable | Exit gate |
|---|---|---|
| 0. Baseline | Headless scripted client with mode flag and traces; record existing behaviour, deterministic workload and timing points | Reproducible server-only trace from three headless clients and passing release probe |
| 1. Core | IDs, streams with permitted groups, all four policies, event contracts, wire codecs, fake transport and clocks | Ordered list fixture converges under duplicate, reject, correction and reorder tests; COVERED tests pass |
| 2. Authority | Versioned ENet channels, bridge extensions, upstream and peer hosts, per-player coverage, membership registry, baseline recovery, server timing and server-relayed preview mode | Server-only and server-relayed modes work end to end after upgrade |
| 3. Discovery | Inverted index, bounded sampling, introductions, Peer hello, role dispatch, leases and capacity enforcement | Directional three-client test and large synthetic membership test pass |
| 4. Direct delivery | Upstream-first queues, peer events, remote input replay, expiry and fallback | Two-client fast-path demo shows early movement with exact final convergence |
| 5. Adaptation | Measurement, scoring, exploration, hysteresis, replacement and diagnostics | Slow, broken and changing peer paths recover automatically |
| 6. Interests | Spatial adapter, dynamic grants with grant transfer, shared connections and non-spatial subscriber filtering | No stale preview on resubscription and no irrelevant preview delivery |
| 7. Evaluation | Five modes, impairment matrix, scale harness and report artifacts | Reproducible results with accuracy, bandwidth and scaling limits disclosed |

Keep each milestone runnable in server-only mode. If peer functionality regresses, disable discovery, retire grants, clear overlays and continue through the server without changing the negotiated wire version. A wire downgrade requires matching client and server builds.

## 15. Definition of done

- The same core serves movement (COVERED) and the opaque ordered-event fixture (SPECULATIVE).
- Direct routing is directional, interest-authorized, measurable and bounded at both endpoints.
- Every authoritative submission proceeds independently of peer admission, packet loss and optional queue pressure.
- Preview lifetime, correction, expiry and recovery are tested without periodic global pauses.
- Server-only clients and clients with unreachable peers remain functional.
- The project includes an implementation guide, packet and state diagrams, parameter reference, repeatable experiments, measured results and known limitations.
- The final report answers how much useful early visibility a bounded neighbourhood retains relative to full mesh, how much of it the direct path adds over server-relayed preview, what it costs, and when server-only delivery performs better.
