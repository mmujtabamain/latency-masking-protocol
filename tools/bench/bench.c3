module bench;

import gpui;
import gpui::abi;
import gpui::protocol;
import std::io;
import std::time::clock;

const int RUNS = 5;

fn void benchmark(int count)
{
	ulong best_construct  = ulong::max;
	ulong best_validate   = ulong::max;
	ulong total_construct = 0;
	ulong total_validate  = 0;

	for (int run = 0; run < RUNS; run++)
	{
		Clock start = clock::now();
		protocol::begin();
		Element root = gpui::div().size_full().flex().flex_col();
		for (int i = 0; i < count; i++)
		{
			root.child(gpui::div().size(10, 10).bg(0x202020FF));
		}
		abi::RenderArena arena;
		ulong revision;
		protocol::finalize(&arena, &revision);
		ulong construct = (ulong)(clock::now() - start);

		Clock validate_start = clock::now();
		int status           = abi::g_api.validate_render(&arena, root.id);
		ulong validate       = (ulong)(clock::now() - validate_start);
		assert(status == 0);

		if (construct < best_construct) best_construct = construct;
		if (validate < best_validate) best_validate = validate;
		total_construct += construct;
		total_validate += validate;
	}

	io::printfn(
		"elements=%d nodes=%d ops=%d children=%d construct_best_us=%.1f validate_best_us=%.1f construct_avg_us=%.1f validate_avg_us=%.1f",
		count,
		count + 1,
		count * 3,
		count,
		(double)best_construct / 1000.0,
		(double)best_validate / 1000.0,
		(double)total_construct / (double)(RUNS * 1000),
		(double)total_validate / (double)(RUNS * 1000)
	);
}

fn void main()
{
	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	if (!api)
	{
		io::eprintn("bench: could not load the native host");
		return;
	}
	abi::g_api = api;

	io::printfn("runs=%d (construction + validate_render only)", RUNS);
	benchmark(100);
	benchmark(1000);
	benchmark(10000);
}