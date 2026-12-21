module test_shared_window;

import shared;

fn void parses_window_geometry_and_leaves_other_arguments_alone() @test
{
	String[] args = { "client", "127.0.0.1", "8080", "--window", "-12.5", "40", "556", "475.5", "--connect" };
	shared::WindowGeometry geometry;
	assert(shared::parse_window_geometry(args, 3, &geometry));
	assert(geometry.set);
	assert(geometry.left == -12.5f);
	assert(geometry.top == 40.0f);
	assert(geometry.width == 556.0f);
	assert(geometry.height == 475.5f);
}

fn void rejects_invalid_window_geometry_without_partial_updates() @test
{
	String[] missing = { "client", "--window", "10", "20", "300" };
	String[] bad_number = { "client", "--window", "10", "nope", "300", "200" };
	String[] zero_width = { "client", "--window", "10", "20", "0", "200" };
	String[] negative_height = { "client", "--window", "10", "20", "300", "-1" };
	String[] not_finite = { "client", "--window", "nan", "20", "300", "200" };
	shared::WindowGeometry geometry = { true, 1, 2, 3, 4 };
	assert(!shared::parse_window_geometry(missing, 1, &geometry));
	assert(!shared::parse_window_geometry(bad_number, 1, &geometry));
	assert(!shared::parse_window_geometry(zero_width, 1, &geometry));
	assert(!shared::parse_window_geometry(negative_height, 1, &geometry));
	assert(!shared::parse_window_geometry(not_finite, 1, &geometry));
	assert(geometry.set && geometry.left == 1 && geometry.top == 2 && geometry.width == 3 && geometry.height == 4);
}
