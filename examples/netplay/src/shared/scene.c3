module shared;

import gpui;
import std::math;

const uint FIELD_BACKGROUND = 0x101012FF;
const uint GRID_COLOR       = 0x28282DFF;
const int GRID_STEP         = 50;

fn gpui::Element grid(float width, float height, float origin_x, float origin_y, float spacing)
{
	gpui::Element field = gpui::div().absolute().size(width, height).left(0).top(0).bg(FIELD_BACKGROUND);
	float first_x = origin_x - math::floor(origin_x / spacing) * spacing;
	float first_y = origin_y - math::floor(origin_y / spacing) * spacing;
	for (float x = first_x; x < width; x += spacing)
	{
		field = field.child(gpui::div().absolute().left(x).top(0).size(1, height).bg(GRID_COLOR));
	}
	for (float y = first_y; y < height; y += spacing)
	{
		field = field.child(gpui::div().absolute().left(0).top(y).size(width, 1).bg(GRID_COLOR));
	}
	return field;
}

fn gpui::Element player_square(BoxState* box, float x, float y, float size, bool local_player)
{
	gpui::Element square = gpui::div().absolute().left(x - size / 2).top(y - size / 2)
		.size(size, size).rounded(5).bg(box.color).center()
		.child(gpui::textf("%d", box.id).text_size(11).text_color(0x111113FF));
	if (local_player) square = square.border(2).border_color(0xFFFFFFFF);
	return square;
}

fn gpui::Element player_ghost(uint color, float x, float y, float size)
{
	float outline_size = size + 6;
	uint outline = (color & 0xFFFFFF00) | 0xB3;
	return gpui::div().absolute().left(x - outline_size / 2).top(y - outline_size / 2)
		.size(outline_size, outline_size).rounded(6).border(1.5).border_color(outline);
}
