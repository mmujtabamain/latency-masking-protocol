module bot;

import enet;
import game;
import shared;
import std::io;
import std::math;
import std::thread;
import std::time;
import std::time::clock;

// Headless scripted client. It runs the same transport, prediction and remote display model as
// the GUI client, plays a seeded motion script and writes a JSON-lines trace for the evaluation.
struct Options
{
	String host;
	int port;
	ulong seed;
	double duration;
	ScriptKind script;
	String trace;
	int send_delay_ms;
	String mode;
}

fn void usage()
{
	io::eprintn("Usage: bot [--host <address>] [--port <port>] [--seed <n>] [--duration <seconds>]");
	io::eprintn("           [--script onsets|continuous|idle] [--trace <file>] [--send-delay <ms>] [--mode server]");
}

fn bool parse(String[] args, Options* options)
{
	*options = { .host = shared::DEFAULT_HOST, .port = shared::DEFAULT_PORT, .seed = 1, .duration = 10,
		.script = ScriptKind.ONSETS, .mode = "server" };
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
				if (value != "server") return false;
				options.mode = value;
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

// Display proxy for one remote player: what a renderer would draw now, and whether that
// drawing just started moving after a rest. Render submission is a proxy for presentation.
struct Watched
{
	int id;
	Position shown;
	long still_since;
	bool resting;
}

const long REST_US = 200_000;
const long FRAME_US = 4_000;

fn int run(Options* options)
{
	shared::Trace trace;
	if (!trace.start(options.trace, "bot"))
	{
		io::eprintfn("Could not open trace %s", options.trace);
		return 1;
	}
	defer trace.stop();

	Connection connection;
	if (!connection.open(options.host, options.port))
	{
		io::eprintn("Could not connect to the server.");
		return 1;
	}
	defer connection.close();

	Prediction prediction;
	SnapshotHistory remote;
	Script script;
	script.init(options.script, options.seed);
	WorldState world;
	Watched[shared::MAX_CLIENTS] watched;
	int watched_count;
	long tick_index;
	Clock next_tick;
	Clock stop_at;
	long next_frame;
	long pending_onset;
	long last_snapshot_tick;
	trace.event(shared::now_us(), "start", "\"mode\":\"%s\",\"seed\":%d,\"send_delay_ms\":%d",
		options.mode, options.seed, options.send_delay_ms);

	while (true)
	{
		Clock now = clock::now();
		if (stop_at && now >= stop_at) break;
		// Drain every waiting event before sampling, so input never waits behind a backlog.
		for (int drained = 0; drained < 64; drained++)
		{
			WorldState next;
			ReceiveStatus status = connection.receive(&next, drained ? 0 : 1);
			if (status == ReceiveStatus.FAILED)
			{
				trace.event(shared::now_us(), "lost");
				io::eprintn(connection.id ? "Connection to the server was lost." : "Could not join the server.");
				return 1;
			}
			if (status != ReceiveStatus.SNAPSHOT) break;
			long at = shared::now_us();
			Clock received = clock::now();
			BoxState* self = game::local_box(&next);
			if (!connection.tick || !stop_at)
			{
				if (!stop_at)
				{
					stop_at = received + time::ms((long)(options.duration * 1000));
					next_tick = received;
					trace.event(at, "join", "\"id\":%d", next.self_id);
				}
			}
			prediction.reconcile({ self.x, self.y }, connection.applied);
			remote.record(&next, received);
			@pool()
			{
				trace.event(at, "snap", "\"tick\":%d,\"ack\":%d,\"moved\":[%s]", next.tick, connection.applied,
					moved_list(&world, &next));
			};
			world = next;
			last_snapshot_tick = next.tick;
		}
		if (!stop_at) continue;

		now = clock::now();
		if (now - next_tick > 4 * shared::TICK) next_tick = now;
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
			if (onset)
			{
				pending_onset = prediction.sequence;
				trace.event(shared::clock_us(next_tick), "gen", "\"seq\":%d,\"dir\":%d", prediction.sequence,
					game::direction_code(direction));
			}
			next_tick = next_tick + shared::TICK;
		}
		MoveInput[shared::INPUT_HISTORY] inputs;
		long newest;
		int count = prediction.batch(connection.sent, now, inputs[..], &newest);
		if (count)
		{
			if (!connection.send(newest, inputs[:count]))
			{
				io::eprintn("Could not send input.");
				return 1;
			}
			if (pending_onset && newest >= pending_onset)
			{
				trace.event(shared::now_us(), "dispatch", "\"seq\":%d", pending_onset);
				pending_onset = 0;
			}
		}

		long at = shared::now_us();
		if (at >= next_frame)
		{
			next_frame = at + FRAME_US;
			for (int i = 0; i < world.count; i++)
			{
				BoxState* box = &world.boxes[i];
				if (box.id == world.self_id) continue;
				Position shown = remote.sample(box, now);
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
				if (seen.resting) trace.event(at, "vis", "\"id\":%d,\"x\":%.2f,\"y\":%.2f", box.id, shown.x, shown.y);
				seen.resting = false;
				seen.shown = shown;
				seen.still_since = at;
			}
		}
	}
	BoxState* self = game::local_box(&world);
	trace.event(shared::now_us(), "end", "\"id\":%d,\"tick\":%d,\"x\":%.2f,\"y\":%.2f,\"seq\":%d,\"ack\":%d",
		world.self_id, last_snapshot_tick, self ? self.x : 0, self ? self.y : 0, prediction.sequence, connection.applied);
	io::printfn("bot %d finished: %d inputs, %d acknowledged", world.self_id, prediction.sequence, connection.applied);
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
