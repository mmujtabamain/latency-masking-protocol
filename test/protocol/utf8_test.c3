module test_utf8;

import gpui;
import gpui::abi;
import gpui::protocol;

fn void text_payloads_are_utf8_and_contiguous() @test
{
	defer protocol::dispose();

	protocol::begin();
	Element first  = gpui::text("héllo");
	Element second = gpui::text("世界");
	Element root   = gpui::div().child(first).child(second);
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);

	assert(arena.utf8_length == 12);
	assert(arena.nodes[first.id].data_offset == 0);
	assert(arena.nodes[first.id].data_length == 6);
	assert(arena.nodes[second.id].data_offset == 6);
	assert(arena.nodes[second.id].data_length == 6);

	assert(arena.utf8[0] == 'h');
	assert(arena.utf8[1] == (char)0xC3);
	assert(arena.utf8[2] == (char)0xA9);
	assert(arena.utf8[6] == (char)0xE4);
	assert(arena.utf8[7] == (char)0xB8);
	assert(arena.utf8[8] == (char)0x96);
}