module lmp_test_receiver;

import lmp;
import std::core::mem;

// Records receiver events so tests can assert what the application was told.
struct Recorder
{
	Event[64] events;
	char[64][128] payloads;
	int count;
}

fn void record(void* context, Event* e)
{
	Recorder* r = (Recorder*)context;
	if (r.count >= r.events.len) return;
	int i = r.count;
	r.events[i] = *e;
	int length = (int)e.payload.len;
	if (length > 128) length = 128;
	if (length) r.payloads[i][:length] = e.payload[:length];
	r.events[i].payload = r.payloads[i][:length];
	r.count++;
}

fn int Recorder.count_of(&self, EventType type)
{
	int n;
	for (int i = 0; i < self.count; i++) if (self.events[i].type == type) n++;
	return n;
}

fn Event* Recorder.last(&self) => &self.events[self.count - 1];

const ulong STREAM = 9;
const ulong A      = 100;
const ulong B      = 200;

fn ElementRx* make_rx(Recorder* r, int element = 4, int bound = 8)
{
	ElementRx* rx = mem::new(ElementRx);
	rx.init(STREAM, element, bound, { &record, r });
	return rx;
}

fn void free_rx(ElementRx* rx)
{
	rx.free();
	mem::free(rx);
}

fn void previews_are_validated_against_coverage_duplicates_and_window() @test
{
	Recorder r;
	ElementRx* rx = make_rx(&r);
	defer free_rx(rx);
	char[4] bytes       = { 1, 2, 3, 4 };
	char[3] short_bytes = { 1, 2, 3 };
	assert(rx.on_element(A, 1, bytes[..], 0));
	assert(r.count == 1 && r.last().type == EventType.PREVIEW && r.last().id.session == A);
	assert(r.last().id.sequence == 1 && r.last().element == 4 && r.last().payload.len == 4);
	// Duplicates are suppressed without extending or re-emitting.
	assert(!rx.on_element(A, 1, bytes[..], 50));
	assert(rx.metrics.duplicates == 1 && r.count == 1);
	// Wrong element size, zero sequence and far-future sequences are refused.
	assert(!rx.on_element(A, 2, short_bytes[..], 0));
	assert(!rx.on_element(A, 0, bytes[..], 0));
	assert(!rx.on_element(A, 1 + lmp::LEAD_WINDOW + 1, bytes[..], 0));
	assert(rx.metrics.refused == 2 && rx.metrics.out_of_window == 1);
	// Coverage settles the preview and makes late copies invalid.
	assert(rx.on_coverage(A, 1, 100));
	assert(r.count == 2 && r.last().type == EventType.COVERAGE && r.last().id.sequence == 1);
	assert(rx.coverage(A) == 1);
	assert(!rx.on_element(A, 1, bytes[..], 110));
	assert(rx.metrics.late == 1);
	// Coverage never moves backwards.
	assert(!rx.on_coverage(A, 1, 120));
	assert(!rx.on_coverage(A, 0, 120));
	// A fresh sequence above coverage is accepted again.
	assert(rx.on_element(A, 2, bytes[..], 130));
	assert(r.count == 3);
}

fn void coverage_tracks_useful_previews_and_lead_diagnostics() @test
{
	Recorder r;
	ElementRx* rx = make_rx(&r);
	defer free_rx(rx);
	char[4] bytes = { 9, 8, 7, 6 };
	assert(rx.on_element(A, 1, bytes[..], 0));
	assert(rx.on_element(A, 2, bytes[..], 10));
	assert(rx.on_coverage(A, 2, 100));
	ElementPublisher* p = rx.publisher(A, false);
	assert(p && p.eligible == 2 && p.useful == 2 && p.lead_sum == 190);
	assert(rx.recent_lead(100) == 95);
	// Coverage past sequences that were never previewed still counts them as eligible.
	assert(rx.on_coverage(A, 5, 200));
	assert(p.eligible == 5 && p.useful == 2);
	// Discard clears provisional diagnostics but keeps the monotonic watermark.
	rx.discard(A);
	assert(r.last().type == EventType.DISCARD && r.last().id.session == A && r.last().id.sequence == 0);
	assert(rx.coverage(A) == 5);
	assert(!rx.on_element(A, 3, bytes[..], 210));
	assert(rx.on_element(A, 6, bytes[..], 220));
	// Forgetting removes the publisher record.
	rx.forget(A);
	assert(rx.publisher(A, false) == null && rx.publisher_count == 0);
}

fn void client_core_validates_routes_sizes_verdicts_and_relays() @test
{
	Recorder r;
	Config config = lmp::default_config();
	ClientCore core;
	core.init(config, lmp::MODE_PEERS, 40001, { .context = &r, .on_event = &record });
	defer core.free();
	char[lmp::PACKET_CEILING] bytes;
	Msg welcome = lmp::msg(MsgType.WELCOME, 100, 7, 0, 0);
	int n       = lmp::encode(&welcome, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_CONTROL, bytes[:n], 0);
	Msg stream = lmp::msg(MsgType.STREAM, STREAM, 4, 8);
	stream.list[0] = 5;
	stream.list_len = 1;
	n = lmp::encode(&stream, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_CONTROL, bytes[:n], 0);
	Msg sub = lmp::msg(MsgType.SUBSCRIPTION, 5, lmp::ROLE_SUBSCRIBE, 11, 0);
	n = lmp::encode(&sub, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_CONTROL, bytes[:n], 0);
	Msg grant = lmp::msg(MsgType.GRANT, 55, B, 100, 5, 1, 11, 30000);
	n = lmp::encode(&grant, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_CONTROL, bytes[:n], 0);
	assert(r.count == 1 && r.last().type == EventType.GRANT && r.last().grant == 55);
	assert(core.bind_peer(B, 1));
	ClientStream* s = core.stream(STREAM);
	assert(s && s.rx && s.rx.element == 4 && s.rx.payload_bound == 8);

	char[4] element = { 1, 2, 3, 4 };
	Msg preview     = lmp::msg(MsgType.PREVIEW, 55, B, STREAM, 1);
	preview.payload = element[..];
	n = lmp::encode(&preview, bytes[..]);
	core.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], 10);
	assert(r.count == 2 && r.last().type == EventType.PREVIEW && r.last().id.session == B);
	assert(r.last().id.sequence == 1 && r.last().payload.len == 4 && r.last().payload[0] == 1);
	// Duplicate preview is suppressed by the receiver.
	core.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], 20);
	assert(r.count == 2 && s.rx.metrics.duplicates == 1);
	// Wrong grant id is unauthorized.
	Msg forged = lmp::msg(MsgType.PREVIEW, 999, B, STREAM, 2);
	forged.payload = element[..];
	n = lmp::encode(&forged, bytes[..]);
	core.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], 30);
	assert(core.metrics.unauthorized_previews == 1 && r.count == 2);
	// Valid grant over the wrong link is unauthorized.
	n = lmp::encode(&preview, bytes[..]);
	core.on_receive(2, lmp::CHANNEL_PREVIEW, bytes[:n], 30);
	assert(core.metrics.unauthorized_previews == 2);
	// Wrong element size and nonzero flags are invalid.
	Msg wrong_size      = lmp::msg(MsgType.PREVIEW, 55, B, STREAM, 2);
	char[3] short_bytes = { 1, 2, 3 };
	wrong_size.payload = short_bytes[..];
	n = lmp::encode(&wrong_size, bytes[..]);
	core.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], 40);
	assert(core.metrics.peer_invalid == 1 && r.count == 2);
	Msg bad_flags = lmp::msg(MsgType.PREVIEW, 55, B, STREAM, 2);
	bad_flags.flags = 1;
	bad_flags.payload = element[..];
	n = lmp::encode(&bad_flags, bytes[..]);
	core.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], 40);
	assert(core.metrics.peer_invalid == 2 && r.count == 2);

	// Coverage propagates to the consumer and filters late previews.
	Msg coverage = lmp::msg(MsgType.COVERAGE, STREAM, B, 1);
	n = lmp::encode(&coverage, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_CONTROL, bytes[:n], 50);
	assert(r.count == 3 && r.last().type == EventType.COVERAGE && r.last().id.sequence == 1);
	assert(core.metrics.coverage_received == 1 && s.rx.coverage(B) == 1);
	n = lmp::encode(&preview, bytes[..]);
	core.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], 60);
	assert(r.count == 3 && s.rx.metrics.late == 1);

	// Accepted verdict carries the digest; malformed accepted verdicts are dropped.
	char[32] digest = lmp::element_digest(element[..]);
	Msg verdict     = lmp::msg(MsgType.VERDICT, STREAM, B, 1, 1);
	verdict.payload = digest[..];
	n = lmp::encode(&verdict, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_EVENTS, bytes[:n], 70);
	assert(r.count == 4 && r.last().type == EventType.VERDICT && r.last().accepted);
	assert(r.last().payload.len == 32 && mem::equals(r.last().payload.ptr, (char*)&digest, 32));
	assert(core.metrics.verdicts_accepted == 1);
	Msg bad_verdict = lmp::msg(MsgType.VERDICT, STREAM, B, 1, 1);
	n = lmp::encode(&bad_verdict, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_EVENTS, bytes[:n], 70);
	assert(core.metrics.upstream_invalid == 1 && r.count == 4);
	Msg reject = lmp::msg(MsgType.VERDICT, STREAM, B, 2, 0);
	n = lmp::encode(&reject, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_EVENTS, bytes[:n], 70);
	assert(r.count == 5 && r.last().type == EventType.VERDICT && !r.last().accepted && r.last().payload.len == 0);
	assert(core.metrics.verdicts_rejected == 1);

	// Relayed previews follow subscription rules and emit PREVIEW events.
	Msg relay = lmp::msg(MsgType.RELAY, B, STREAM, 2);
	relay.payload = element[..];
	n = lmp::encode(&relay, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_PREVIEW, bytes[:n], 80);
	assert(r.count == 6 && r.last().type == EventType.PREVIEW && r.last().id.sequence == 2);
	assert(core.metrics.relayed_received == 1 && s.rx.publisher(B, false).last_relayed == 80);
	Msg relay_self = lmp::msg(MsgType.RELAY, 100, STREAM, 3);
	relay_self.payload = element[..];
	n = lmp::encode(&relay_self, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_PREVIEW, bytes[:n], 80);
	assert(core.metrics.peer_invalid == 3);

	// Revocation emits REVOKE and DISCARD; in-flight previews on the old grant are stale.
	Msg revoke = lmp::msg(MsgType.REVOKE, 55, 2);
	n = lmp::encode(&revoke, bytes[..]);
	core.on_receive(lmp::UPSTREAM, lmp::CHANNEL_CONTROL, bytes[:n], 90);
	assert(r.count == 8 && r.events[6].type == EventType.REVOKE && r.events[7].type == EventType.DISCARD);
	assert(core.grant(55) == null);
	n = lmp::encode(&preview, bytes[..]);
	core.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], 100);
	assert(core.metrics.stale_previews == 1);
}