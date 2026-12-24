module bot;

import enet;
import game;
import lmp;
import lmp_full;
import shared;
import std::core::mem;
import std::io;
import std::math;
import std::time;
import std::time::clock;

// Headless scripted client. It runs the same session, prediction and remote display model as the
// GUI client, plays a seeded motion script in a chosen delivery mode and writes a JSON-lines
// trace for the evaluation. Render submission (the display proxy below) stands in for frame
// presentation, which a headless process does not have.
struct Options
{
	String host;
	int port;
	ulong seed;
	double duration;
	ScriptKind script;
	String trace;
	int send_delay_ms;
	Mode mode;
	double list_rate;
	bool trace_previews;
	int outgoing_cap;
	int incoming_cap;
	bool spatial;
	int peer_port;
	shared::Impairments impair;
	bool latest_only;
}

fn void usage()
{
	io::eprintn("Usage: bot [--host <address>] [--port <port>] [--seed <n>] [--duration <seconds>]");
	io::eprintn("           [--script onsets|continuous|idle] [--trace <file>] [--send-delay <ms>]");
	io::eprintn("           [--mode server|relay|mesh|random|adaptive] [--list-rate <per second>]");
	io::eprintn("           [--trace-previews 1] [--caps <outgoing> <incoming>] [--spatial 1] [--peer-port <port>]");
	io::eprintn("           [--render interpolated|latest]");
	io::eprintn("           [--impair upstream|peer[:<port>][@<start ms>]=<delay ms>[/<jitter ms>[/<loss %>]]]...");
}

fn bool parse(String[] args, Options* options)
{
	*options = { .host = shared::DEFAULT_HOST, .port = shared::DEFAULT_PORT, .seed = 1, .duration = 10,
		.script = ScriptKind.ONSETS, .mode = Mode.SERVER };
	for (int i = 1; i < (int)args.len; i++)
	{
		String arg = args[i];
		if (i + 1 >= (int)args.len) return false;
		String value = args[++i];
		switch (arg)
		{
			case "--host": options.host = value;
			case "--port":
				options.port = value.to_int() ?? 0;
				if (options.port <= 0 || options.port > 65535) return false;
			case "--seed": options.seed = (ulong)(value.to_long() ?? 1);
			case "--duration": options.duration = value.to_double() ?? 0;
			case "--trace": options.trace = value;
			case "--send-delay":
				options.send_delay_ms = value.to_int() ?? -1;
				if (options.send_delay_ms < 0 || options.send_delay_ms > shared::MAX_DELAY_MS) return false;
			case "--mode":
				if (!game::parse_mode(value, &options.mode)) return false;
			case "--list-rate": options.list_rate = value.to_double() ?? 0;
			case "--trace-previews": options.trace_previews = value == "1";
			case "--spatial": options.spatial = value == "1";
			case "--render":
				if (value != "interpolated" && value != "latest") return false;
				options.latest_only = value == "latest";
			case "--peer-port":
				options.peer_port = value.to_int() ?? -1;
				if (options.peer_port < 0 || options.peer_port > 65535) return false;
			case "--impair":
				if (!options.impair.add(value)) return false;
			case "--caps":
				if (i + 1 >= (int)args.len) return false;
				options.outgoing_cap = value.to_int() ?? -1;
				options.incoming_cap = args[++i].to_int() ?? -1;
				if (options.outgoing_cap < 1 || options.incoming_cap < 1) return false;
			case "--script":
				switch (value)
				{
					case "onsets": options.script = ScriptKind.ONSETS;
					case "continuous": options.script = ScriptKind.CONTINUOUS;
					case "idle": options.script = ScriptKind.IDLE;
					default: return false;
				}
			default:
				return false;
		}
	}
	return options.duration > 0;
}

// Display proxy for one remote player: whether the drawn position just started moving after a rest.
struct Watched
{
	int id;
	Position shown;
	long still_since;
	bool resting;
}

const long REST_US = 200_000;
const long FRAME_US = 4_000;

struct Bot
{
	Options* options;
	Session session;
	shared::Trace trace;
	RemoteView remote;
	SnapshotHistory history;
	// The generic list (LIST_STREAM) as this subscriber sees it.
	long list_count;
	ulong list_hash;
	long list_previews;
	long list_published;
	// Spatial relevance, judged against this bot's latest authoritative snapshot.
	int[shared::MAX_CLIENTS + 1] cell;          // by player ID, -1 unknown
	long[shared::MAX_CLIENTS + 1] cell_changed; // when the cell last changed, microseconds
	long relevant_previews;
	long irrelevant_previews;
}

const long CELL_GRACE_US = 300_000;

// A movement preview is relevant when the publisher's cell is in this player's 3x3 neighbourhood.
// Around a cell change the server's rights and this snapshot can disagree for up to one control
// round trip, so previews within the grace period of either player's change are not judged.
fn void judge_preview(Bot* bot, ulong publisher, long now)
{
	int from = bot.session.core.player_of(publisher);
	int self = bot.session.world.self_id;
	if (from <= 0 || from > shared::MAX_CLIENTS || self <= 0 || self > shared::MAX_CLIENTS) return;
	if (bot.cell[from] < 0 || bot.cell[self] < 0) return;
	if (now - bot.cell_changed[from] < CELL_GRACE_US || now - bot.cell_changed[self] < CELL_GRACE_US) return;
	if (shared::cells_adjacent(bot.cell[from], bot.cell[self]))
	{
		bot.relevant_previews++;
	}
	else
	{
		bot.irrelevant_previews++;
		bot.trace.event(now, "irrelevant", "\"from\":%d,\"cell\":%d,\"self_cell\":%d", from, bot.cell[from], bot.cell[self]);
	}
}

fn void track_cells(Bot* bot, WorldState* world, long now)
{
	foreach (&box : world.boxes[:world.count])
	{
		if (box.id <= 0 || box.id > shared::MAX_CLIENTS) continue;
		int cell = shared::cell_of(box.x, box.y);
		if (cell != bot.cell[box.id])
		{
			bot.cell[box.id] = cell;
			bot.cell_changed[box.id] = now;
		}
	}
}

fn void on_event(void* context, lmp::Event* e)
{
	Bot* bot = (Bot*)context;
	long now = shared::now_us();
	if (e.stream == shared::MOVEMENT_STREAM)
	{
		if (e.type == EventType.PREVIEW)
		{
			bot.remote.on_preview(bot.session.core, e.id.session, now);
			if (bot.options.spatial) judge_preview(bot, e.id.session, now);
			if (bot.options.trace_previews)
			{
				bot.trace.event(now, "pv", "\"id\":%d,\"seq\":%d", bot.session.core.player_of(e.id.session), e.id.sequence);
			}
		}
		return;
	}
	if (e.stream != shared::LIST_STREAM) return;
	switch (e.type)
	{
		case EventType.PREVIEW:
			bot.list_previews++;
		case EventType.DELIVER:
			bot.list_count++;
			bot.list_hash = mix(bot.list_hash, e.payload);
		default:
	}
}

// Baselines carry the committed count; the running hash covers entries delivered after it.
fn void on_install(void* context, ulong stream, ulong revision, char[] state)
{
	Bot* bot = (Bot*)context;
	if (stream != shared::LIST_STREAM || state.len < 4) return;
	bot.list_count = (long)state[0] << 24 | (long)state[1] << 16 | (long)state[2] << 8 | (long)state[3];
	// The baseline carries the retained tail of entries in order; the hash restarts from it.
	bot.list_hash = 0;
	usz at = 4;
	while (at < state.len)
	{
		usz length = state[at++];
		if (at + length > state.len) break;
		bot.list_hash = mix(bot.list_hash, state[at:length]);
		at += length;
	}
	bot.trace.event(shared::now_us(), "baseline", "\"stream\":%d,\"revision\":%d,\"count\":%d", stream, revision, bot.list_count);
}

fn ulong mix(ulong hash, char[] bytes)
{
	ulong h = hash ^ 0x9E3779B97F4A7C15;
	foreach (b : bytes) h = (h ^ b) * 0x100000001B3;
	return h ^ ((ulong)bytes.len * 0x2545F4914F6CDD1D);
}

fn lmp::Config session_config(Options* options)
{
	lmp::Config config = lmp::default_config();
	if (options.outgoing_cap)
	{
		config.outgoing_cap = options.outgoing_cap;
		config.incoming_cap = options.incoming_cap;
		config.physical_cap = options.outgoing_cap + options.incoming_cap;
		int larger = options.outgoing_cap > options.incoming_cap ? options.outgoing_cap : options.incoming_cap;
		config.candidate_cap = 2 * larger;
	}
	if (options.mode == Mode.MESH)
	{
		// Full mesh: experimental budgets of n - 1 in every direction.
		config.outgoing_cap = shared::MAX_CLIENTS - 1;
		config.incoming_cap = shared::MAX_CLIENTS - 1;
		config.physical_cap = shared::MAX_CLIENTS - 1;
		config.candidate_cap = shared::MAX_CLIENTS - 1;
	}
	// The movement demo allows for intentionally injected delays of up to four seconds combined.
	config.expiry_initial = 4 * lmp::SEC + 500 * lmp::MS;
	return config;
}

fn int run(Options* options)
{
	Bot* bot = mem::new(Bot);
	defer mem::free(bot);
	bot.options = options;
	foreach (&c : bot.cell) *c = -1;
	bot.remote.latest_only = options.latest_only;
	if (!bot.trace.start(options.trace, "bot"))
	{
		io::eprintfn("Could not open trace %s", options.trace);
		return 1;
	}
	defer bot.trace.stop();

	Session* session = &bot.session;
	enet::lmp_impair_seed(options.seed * 0x2545F4914F6CDD1D + 7);
	if (!session.open(options.host, options.port, options.mode, session_config(options),
		{ .context = bot, .on_event = &on_event, .install = &on_install }, options.peer_port, options.spatial))
	{
		io::eprintn("Could not connect to the server.");
		return 1;
	}
	defer session.close();
	// The publisher's measured sampling-to-send time includes the injected sending delay.
	session.core.upstream_queue = (long)options.send_delay_ms * lmp::MS;

	Prediction prediction;
	Script script;
	script.init(options.script, options.seed);
	Watched[shared::MAX_CLIENTS] watched;
	int watched_count;
	long tick_index;
	Clock next_tick;
	Clock stop_at;
	long next_frame;
	long next_routes;
	long pending_onset;
	long next_list;
	game::Rng list_rng = { options.seed * 77 + 5 };
	WorldState world;
	bot.trace.event(shared::now_us(), "start", "\"mode\":\"%s\",\"seed\":%d,\"send_delay_ms\":%d",
		options.mode.name(), options.seed, options.send_delay_ms);

	long started_us = shared::now_us();
	while (true)
	{
		Clock now = clock::now();
		long elapsed = shared::now_us() - started_us;
		bot.options.impair.apply(shared::ImpairHost.UPSTREAM, &session.upstream, elapsed, &bot.trace);
		bot.options.impair.apply(shared::ImpairHost.PEER, &session.peers, elapsed, &bot.trace);
		bot.options.impair.report(shared::now_us(), &bot.trace);
		if (stop_at && now >= stop_at) break;
		PollResult result = session.poll(1);
		if (result == PollResult.FAILED)
		{
			bot.trace.event(shared::now_us(), "lost");
			io::eprintn(session.id ? "Connection to the server was lost." : "Could not join the server.");
			return 1;
		}
		if (result == PollResult.SNAPSHOT)
		{
			long at = shared::now_us();
			Clock received = clock::now();
			WorldState next = session.world;
			if (!stop_at)
			{
				stop_at = received + time::ms((long)(options.duration * 1000));
				next_tick = received;
				next_list = at;
				bot.trace.event(at, "join", "\"id\":%d", next.self_id);
				if (options.list_rate > 0) session.core.subscribe(shared::LIST_GROUP, lmp::ROLE_PUBLISH);
			}
			BoxState* self = game::local_box(&next);
			prediction.reconcile({ self.x, self.y }, session.applied);
			bot.history.record(&next, received);
			track_cells(bot, &next, at);
			bot.remote.on_snapshot(&next, session.movement(), session.core, at);
			@pool()
			{
				bot.trace.event(at, "snap", "\"tick\":%d,\"ack\":%d,\"moved\":[%s]%s", next.tick, session.applied,
					moved_list(&world, &next), options.trace_previews ? coverage_list(&next) : "");
			};
			world = next;
		}
		if (!stop_at) continue;

		now = clock::now();
		if (now - next_tick > 4 * shared::TICK) next_tick = now;
		bool sampled;
		while (now >= next_tick)
		{
			bool onset;
			MoveInput direction = script.sample(tick_index++, &onset);
			Clock ready = next_tick + time::ms(options.send_delay_ms);
			if (!prediction.push(direction, ready))
			{
				io::eprintn("Input history exhausted.");
				return 1;
			}
			sampled = true;
			if (onset)
			{
				pending_onset = prediction.sequence;
				bot.trace.event(shared::clock_us(next_tick), "gen", "\"seq\":%d,\"dir\":%d", prediction.sequence,
					shared::direction_code(direction));
			}
			next_tick = next_tick + shared::TICK;
		}
		// Upstream first: every sampled command entered the scheduled upstream queue (the
		// prediction history, held there by any injected sending delay) before it is previewed.
		MoveInput[shared::INPUT_HISTORY] inputs;
		long newest;
		int count = prediction.batch(session.sent, now, inputs[..], &newest);
		if (count)
		{
			if (!session.send_inputs(newest, inputs[:count]))
			{
				io::eprintn("Could not send input.");
				return 1;
			}
			if (pending_onset && newest >= pending_onset)
			{
				bot.trace.event(shared::now_us(), "dispatch", "\"seq\":%d", pending_onset);
				if (!session.mode.peers()) pending_onset = 0;
			}
		}
		if (sampled && session.mode.peers())
		{
			// Peer histories are built from newly sampled commands, independent of the upstream cursor.
			int n = prediction.recent(inputs[..], &newest);
			int routes = session.preview_inputs(newest, inputs[:n]);
			if (pending_onset && newest >= pending_onset)
			{
				if (routes) bot.trace.event(shared::now_us(), "preview_sent", "\"seq\":%d,\"routes\":%d", pending_onset, routes);
				pending_onset = 0;
			}
		}

		long at = shared::now_us();
		if (options.list_rate > 0 && at >= next_list)
		{
			next_list = at + (long)(1_000_000 / options.list_rate);
			char[12] entry;
			int length = list_rng.range(0, 12);
			for (int i = 0; i < length; i++) entry[i] = (char)list_rng.range(0, 255);
			OpId id;
			if (session.core.publish(shared::LIST_STREAM, entry[:length], &id) == Status.OK) bot.list_published++;
		}
		if (session.mode.peers() && at >= next_routes)
		{
			next_routes = at + 1_000_000;
			trace_routes(bot, session);
		}
		if (at >= next_frame)
		{
			next_frame = at + FRAME_US;
			for (int i = 0; i < world.count; i++)
			{
				BoxState* box = &world.boxes[i];
				if (box.id == world.self_id) continue;
				Position shown = bot.remote.display(box, &bot.history, session.movement(), now, at);
				Watched* seen = find(watched[:watched_count], box.id);
				if (!seen)
				{
					if (watched_count == shared::MAX_CLIENTS) continue;
					seen = &watched[watched_count++];
					*seen = { box.id, shown, at, true };
					continue;
				}
				if (shown.x == seen.shown.x && shown.y == seen.shown.y)
				{
					if (!seen.resting && at - seen.still_since >= REST_US) seen.resting = true;
					continue;
				}
				if (seen.resting) bot.trace.event(at, "vis", "\"id\":%d,\"x\":%.2f,\"y\":%.2f", box.id, shown.x, shown.y);
				seen.resting = false;
				seen.shown = shown;
				seen.still_since = at;
			}
		}
	}
	// Let in-flight decisions settle before reporting the final state.
	Clock drain_until = clock::now() + time::ms(800);
	while (clock::now() < drain_until) (void)session.poll(1);
	long final_at = shared::now_us();
	@pool()
	{
		DString shown = dstring::temp();
		foreach (&box : session.world.boxes[:session.world.count])
		{
			if (box.id == session.world.self_id) continue;
			Position p = bot.remote.display(box, &bot.history, session.movement(), clock::now(), final_at);
			if (shown.len()) shown.append(",");
			shown.appendf("[%d,%.2f,%.2f,%.2f,%.2f]", box.id, p.x, p.y, box.x, box.y);
		}
		bot.trace.event(final_at, "final", "\"remote\":[%s]", shown.str_view());
	};
	trace_routes(bot, session);
	BoxState* self = game::local_box(&session.world);
	lmp::ClientMetrics* cm = &session.core.metrics;
	RemoteMetrics* rm = &bot.remote.metrics;
	session.upstream.add_traffic(&session.metrics.upstream_traffic);
	session.peers.add_traffic(&session.metrics.peer_traffic);
	enet::Traffic up = session.metrics.upstream_traffic;
	enet::Traffic peer = session.metrics.peer_traffic;
	shared::ImpairCounters impaired = bot.options.impair.report(shared::now_us(), &bot.trace, true);
	bot.trace.event(shared::now_us(), "end",
		"\"id\":%d,\"x\":%.2f,\"y\":%.2f,\"seq\":%d,\"ack\":%d,\"previews_sent\":%d,\"previews_dropped\":%d,\"relayed\":%d,\"unauthorized\":%d,\"stale_previews\":%d,\"corrections\":%d,\"correction_distance\":%.2f,\"snaps\":%d,\"fallbacks\":%d,\"list_count\":%d,\"list_hash\":\"%x\",\"list_published\":%d,\"list_previews\":%d,\"upstream_events\":%d,\"peer_events\":%d,\"peer_bounded\":%d,\"relevant\":%d,\"irrelevant\":%d,\"cell_changes\":%d,\"transfers\":%d,\"transfer_off_us\":%d,\"transfer_off_max_us\":%d,\"up_sent\":%d,\"up_received\":%d,\"up_packets\":%d,\"peer_sent\":%d,\"peer_received\":%d,\"peer_packets\":%d,\"impair_dropped\":%d,\"impair_delayed\":%d,\"impair_overflow\":%d,\"render\":\"%s\"",
		session.world.self_id, self ? self.x : 0, self ? self.y : 0, prediction.sequence, session.applied,
		cm.previews_sent, cm.previews_dropped, cm.relayed_received, cm.unauthorized_previews, cm.stale_previews, rm.corrections,
		rm.correction_distance, rm.snaps, rm.fallbacks, bot.list_count, bot.list_hash, bot.list_published,
		bot.list_previews, session.metrics.upstream_events, session.metrics.peer_events, session.metrics.peer_bounded,
		bot.relevant_previews, bot.irrelevant_previews, session.metrics.cell_changes, cm.transfers,
		cm.transfer_off_count ? cm.transfer_off_sum / cm.transfer_off_count : -1, cm.transfer_off_max,
		up.sent, up.received, up.packets_sent + up.packets_received, peer.sent, peer.received,
		peer.packets_sent + peer.packets_received, impaired.dropped, impaired.delayed, impaired.overflow, options.latest_only ? "latest" : "interpolated");
	io::printfn("bot %d (%s) finished: %d inputs, %d acknowledged", session.world.self_id, options.mode.name(),
		prediction.sequence, session.applied);
	return 0;
}

fn Watched* find(Watched[] items, int id)
{
	foreach (&item : items) if (item.id == id) return item;
	return null;
}

// Players whose authoritative position changed since the previous snapshot, as JSON triples.
fn String moved_list(WorldState* before, WorldState* after)
{
	DString out = dstring::temp();
	foreach (&box : after.boxes[:after.count])
	{
		int index = before.box_index(box.id);
		if (index >= 0 && before.boxes[index].x == box.x && before.boxes[index].y == box.y) continue;
		if (out.len()) out.append(",");
		out.appendf("[%d,%.2f,%.2f]", box.id, box.x, box.y);
	}
	return out.str_view();
}

fn String coverage_list(WorldState* world)
{
	DString out = dstring::temp();
	out.append(",\"cov\":[");
	foreach (i, &box : world.boxes[:world.count])
	{
		if (i) out.append(",");
		out.appendf("[%d,%d]", box.id, box.coverage);
	}
	out.append("]");
	return out.str_view();
}

// Route table and discovery counters, traced every second and at the end.
fn void trace_routes(Bot* bot, Session* session)
{
	@pool()
	{
		lmp::ClientCore* core = session.core;
		DString routes = dstring::temp();
		routes.append("\"out\":[");
		int n;
		foreach (&g : core.grants)
		{
			if (!g.used || g.publisher != core.session) continue;
			if (n++) routes.append(",");
			routes.appendf("[%d,%d]", core.player_of(g.subscriber), g.group);
		}
		routes.append("],\"in\":[");
		n = 0;
		foreach (&g : core.grants)
		{
			if (!g.used || g.subscriber != core.session) continue;
			if (n++) routes.append(",");
			routes.appendf("[%d,%d]", core.player_of(g.publisher), g.group);
		}
		lmp_full::DiscoveryMetrics* dm = session.full ? &session.full.metrics : null;
		int candidates = session.full ? session.full.candidate_count() : 0;
		long discover = dm ? dm.discover_requests : 0;
		long introductions = dm ? dm.introductions : 0;
		long declined_intro = dm ? dm.declined_introductions : 0;
		long probe_ok = dm ? dm.probe_successes : 0;
		long probe_failed = dm ? dm.probe_failures : 0;
		long admissions = dm ? dm.admissions : 0;
		long admission_declines = dm ? dm.admission_declines : 0;
		long offers_accepted = dm ? dm.offers_accepted : 0;
		long offers_declined = dm ? dm.offers_declined : 0;
		long hellos_rejected = dm ? dm.hellos_rejected : 0;
		long refused = dm ? dm.refused_connections : 0;
		long replacements = dm ? dm.replacements : 0;
		long demotions = dm ? dm.demotions : 0;
		routes.appendf("],\"links\":%d,\"candidates\":%d,\"discover\":%d,\"introductions\":%d,\"declined_intro\":%d,\"probe_ok\":%d,\"probe_failed\":%d,\"admissions\":%d,\"admission_declines\":%d,\"offers_accepted\":%d,\"offers_declined\":%d,\"hellos_rejected\":%d,\"refused\":%d,\"replacements\":%d,\"demotions\":%d",
			core.link_count(), candidates, discover, introductions,
			declined_intro, probe_ok, probe_failed, admissions, admission_declines,
			offers_accepted, offers_declined, hellos_rejected, refused, replacements, demotions);
		bot.trace.event(shared::now_us(), "routes", "%s", routes.str_view());
	};
}

fn int main(String[] args)
{
	Options options;
	if (!parse(args, &options))
	{
		usage();
		return 2;
	}
	if (enet::enet_initialize() != 0) return 1;
	defer enet::enet_deinitialize();
	return run(&options);
}
