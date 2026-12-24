module gpui::abi;

import std::os;
import std::os::env;

// Native entry point exported by the pinned gpui-dotnet default host.
extern fn GpuiDotnetApiV3* gpui_dotnet_get_api(uint requested_version);

const uint ABI_VERSION = 11;

const ushort VALUE_NONE     = 0;
const ushort VALUE_F32      = 1;
const ushort VALUE_U32      = 2;
const ushort VALUE_CALLBACK = 3;
const ushort VALUE_U64      = 4;
const ushort VALUE_F32X2    = 5;
const ushort VALUE_DATA     = 6;

alias GetApiFn = fn GpuiDotnetApiV3*(uint requested_version);

// The host is loaded dynamically so the C3 application never links against a
// machine-specific install name and can ship the library beside its executable.
GpuiDotnetApiV3* g_api;
os::DylibHandle g_library;

fn int validate_api(GpuiDotnetApiV3* api)
{
	if (!api) return -1;
	if (api.struct_size < GpuiDotnetApiV3::size) return -2;
	if (api.abi_version != ABI_VERSION) return -3;
	if (api.schema_hash != SCHEMA_HASH) return -4;
	if (!api.validate_render || !api.run_application || !api.notify_view || !api.dispatch_command
		|| !api.dispatch_application_command
		|| !api.dispatch_application_menu
		|| !api.supports_extension
		|| !api.dispatch_extension_command
		|| !api.invalidate_artifacts)
	{
		return -5;
	}
	return 0;
}

fn GpuiDotnetApiV3* load_host(String path)
{
	os::DylibHandle library = os::dlopen(path.zstr_tcopy(), { .safe_search = true });
	if (!library) return null;

	void* symbol = os::dlsym(library, "gpui_dotnet_get_api");
	if (!symbol) return null;

	GetApiFn get_api     = (GetApiFn)symbol;
	GpuiDotnetApiV3* api = get_api(ABI_VERSION);
	if (!api) return null;

	g_library = library;
	g_api = api;
	return api;
}

fn GpuiDotnetApiV3* load_host_default()
{
	String? override = env::tget_var("GPUI_DOTNET_LIB");
	if (try path = override) return load_host(path);

	$switch:
		$case env::WIN32:
			String[] candidates = { "gpui_dotnet.dll" };
		$case env::LINUX:
			String[] candidates = {
				"./libgpui_dotnet.so",
				"libgpui_dotnet.so",
				"common/native/prebuilt/linux-x86_64/libgpui_dotnet.so",
				"native/prebuilt/linux-x86_64/libgpui_dotnet.so",
				"common/vendor/gpui-dotnet/crates/gpui-dotnet/target/release/libgpui_dotnet.so",
				"../../common/native/prebuilt/linux-x86_64/libgpui_dotnet.so",
				"../../common/vendor/gpui-dotnet/crates/gpui-dotnet/target/release/libgpui_dotnet.so",
			};
		$default:
			String[] candidates = {
				"./libgpui_dotnet.dylib",
				"libgpui_dotnet.dylib",
				"common/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib",
				"native/prebuilt/macos-aarch64/libgpui_dotnet.dylib",
				"common/vendor/gpui-dotnet/crates/gpui-dotnet/target/release/libgpui_dotnet.dylib",
				"../../common/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib",
				"../../common/vendor/gpui-dotnet/crates/gpui-dotnet/target/release/libgpui_dotnet.dylib",
			};
	$endswitch
	foreach (candidate : candidates)
	{
		GpuiDotnetApiV3* api = load_host(candidate);
		if (api) return api;
	}
	return null;
}