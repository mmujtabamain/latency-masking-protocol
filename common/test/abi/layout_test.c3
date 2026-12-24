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
fn void incompatible_api_values_are_rejected() @test
{
	abi::GpuiDotnetApiV3 api;

	api = { };
	assert(abi::validate_api(&api) == -2);

	api.struct_size = (uint)abi::GpuiDotnetApiV3::size;
	api.abi_version = abi::ABI_VERSION + 1;
	api.schema_hash = abi::SCHEMA_HASH;
	assert(abi::validate_api(&api) == -3);

	api.abi_version = abi::ABI_VERSION;
	api.schema_hash = 0;
	assert(abi::validate_api(&api) == -4);

	api.schema_hash = abi::SCHEMA_HASH;
	assert(abi::validate_api(&api) == -5);
}