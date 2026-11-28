module gpui::runtime;

import gpui::abi;
import gpui::protocol;
import std::core::mem;

const int MAX_LIST_RENDERERS = 16;

struct ListRenderer
{
	ulong token;
	ListItemFn render;
	char[128] key;
	int key_length;
}

ListRenderer[MAX_LIST_RENDERERS] g_list_renderers;
ulong g_next_list_token  = 1;
ulong g_next_artifact_id = 1;

fn bool list_key_matches(ListRenderer* entry, String key)
{
	if (entry.key_length != (int)key.len) return false;
	for (int i = 0; i < (int)key.len; i++)
	{
		if (entry.key[i] != key[i]) return false;
	}
	return true;
}

fn ulong register_list_renderer(String key, ListItemFn render)
{
	if (key.len == 0 || key.len > 127 || !render) return 0;

	for (int i = 0; i < MAX_LIST_RENDERERS; i++)
	{
		if (g_list_renderers[i].key_length == 0) continue;
		if (list_key_matches(&g_list_renderers[i], key))
		{
			g_list_renderers[i].render = render;
			return g_list_renderers[i].token;
		}
	}

	for (int i = 0; i < MAX_LIST_RENDERERS; i++)
	{
		if (g_list_renderers[i].key_length != 0) continue;
		g_list_renderers[i].token = g_next_list_token++;
		g_list_renderers[i].render = render;
		g_list_renderers[i].key_length = (int)key.len;
		mem::copy(&g_list_renderers[i].key, key.ptr, key.len);
		return g_list_renderers[i].token;
	}
	return 0;
}

fn ListRenderer* find_list_renderer(ulong token)
{
	for (int i = 0; i < MAX_LIST_RENDERERS; i++)
	{
		if (g_list_renderers[i].key_length != 0 && g_list_renderers[i].token == token) return &g_list_renderers[i];
	}
	return null;
}

fn int render_list_range(
	ulong renderer_token,
	uint start,
	uint count,
	abi::RenderArena* arena,
	uint* root,
	ulong* artifact_id
)
{
	ListRenderer* renderer = find_list_renderer(renderer_token);
	if (!renderer || !arena || !root || !artifact_id) return -1;

	protocol::begin();
	Element batch_root = gpui::div();
	for (uint i = 0; i < count; i++)
	{
		batch_root.child(renderer.render(start + i));
	}

	ulong revision;
	protocol::finalize(arena, &revision);
	*root = batch_root.id;
	*artifact_id = g_next_artifact_id++;
	if (g_next_artifact_id == 0) g_next_artifact_id = 1;
	return 0;
}

fn void lists_dispose()
{
	for (int i = 0; i < MAX_LIST_RENDERERS; i++)
	{
		g_list_renderers[i].key_length = 0;
	}
	g_next_list_token = 1;
	g_next_artifact_id = 1;
}