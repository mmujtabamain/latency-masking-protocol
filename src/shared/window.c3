module shared;

import std::math;

struct WindowGeometry
{
	bool set;
	float left;
	float top;
	float width;
	float height;
}

fn bool parse_real(String text, float* result)
{
	if (try value = text.to_float())
	{
		*result = value;
		return true;
	}
	return false;
}

// Parses the four values following a `--window` argument at args[start].
// Leaves the destination untouched unless all values are valid.
fn bool parse_window_geometry(String[] args, int start, WindowGeometry* geometry)
{
	if (start < 0 || start + 4 >= (int)args.len) return false;
	float left;
	float top;
	float width;
	float height;
	if (!parse_real(args[start + 1], &left) || !parse_real(args[start + 2], &top) ||
		!parse_real(args[start + 3], &width) || !parse_real(args[start + 4], &height)) return false;
	if (!math::is_finite(left) || !math::is_finite(top) ||
		!math::is_finite(width) || !math::is_finite(height)) return false;
	if (!(width > 0.0f) || !(height > 0.0f)) return false;
	*geometry = { true, left, top, width, height };
	return true;
}
