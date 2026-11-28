module test_abi;

import gpui::abi;

fn void records_match_native_layout() @test
{
	assert(abi::NodeRecord::size == 12);
	assert(abi::OpRecord::size == 24);
	assert(abi::ChildRecord::size == 8);
	assert(abi::RenderArena::size == 88);
	assert(abi::ManagedCallbacks::size == 16 * 8);
}

fn void native_host_is_compatible() @test
{
	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);
	assert(abi::validate_api(api) == 0);
	assert(api.abi_version == abi::ABI_VERSION);
	assert(api.schema_hash == abi::SCHEMA_HASH);
}