module gpui;

alias RenderFn = fn Element();

struct AppOptions
{
	String title;
	float width;
	float height;
	RenderFn render;
}

fn int run(AppOptions options)
{
	return runtime::run(options);
}

fn int notify()
{
	return runtime::notify();
}