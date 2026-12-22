module gpui::abi;

macro assert_offset($Type, $name, $offset)
{
	$foreach $field : $Type::members:
		$if $field.name == $name:
			$assert($field.offset == $offset);
		$endif
	$endforeach
}

// Layout checks for the pinned native contract. These are evaluated at compile
// time, so a mismatch fails the build before the application can run.
fn void check_layout()
{
	$assert(NodeRecord::size == 12);
	$assert(OpRecord::size == 24);
	$assert(ChildRecord::size == 8);

	$assert(RenderArena::size == 88);
	$assert(NativeClickEvent::size == 16);
	$assert(NativeResourceCommand::size == 56);
	$assert(NativeExtensionCommand::size == 96);
	$assert(NativeControlEvent::size == 32);
	$assert(NativeApplicationCommand::size == 48);
	$assert(NativeWindowPlacement::size == 24);
	$assert(NativeMenuCommand::size == 32);
	$assert(NativeMenuRecord::size == 32);

	$assert(GpuiDotnetApiV3::size == 88);
	$assert(ManagedCallbacks::size == 16 * 8);

	assert_offset(NodeRecord, "component", 0);
	assert_offset(NodeRecord, "flags", 2);
	assert_offset(NodeRecord, "data_offset", 4);
	assert_offset(NodeRecord, "data_length", 8);

	assert_offset(OpRecord, "node", 0);
	assert_offset(OpRecord, "code", 4);
	assert_offset(OpRecord, "value_kind", 6);
	assert_offset(OpRecord, "a", 8);
	assert_offset(OpRecord, "b", 16);

	assert_offset(RenderArena, "nodes", 0);
	assert_offset(RenderArena, "node_length", 8);
	assert_offset(RenderArena, "node_capacity", 12);
	assert_offset(RenderArena, "ops", 16);
	assert_offset(RenderArena, "op_length", 24);
	assert_offset(RenderArena, "op_capacity", 28);
	assert_offset(RenderArena, "children", 32);
	assert_offset(RenderArena, "child_length", 40);
	assert_offset(RenderArena, "child_capacity", 44);
	assert_offset(RenderArena, "utf8", 48);
	assert_offset(RenderArena, "utf8_length", 56);
	assert_offset(RenderArena, "utf8_capacity", 60);
	assert_offset(RenderArena, "generation", 64);
	assert_offset(RenderArena, "flags", 68);

	assert_offset(ManagedCallbacks, "struct_size", 0);
	assert_offset(ManagedCallbacks, "render", 8);
	assert_offset(ManagedCallbacks, "application_ready", 120);

	assert_offset(GpuiDotnetApiV3, "struct_size", 0);
	assert_offset(GpuiDotnetApiV3, "abi_version", 4);
	assert_offset(GpuiDotnetApiV3, "schema_hash", 8);
	assert_offset(GpuiDotnetApiV3, "validate_render", 16);
	assert_offset(GpuiDotnetApiV3, "invalidate_artifacts", 80);

	assert_offset(NativeApplicationCommand, "window_id", 0);
	assert_offset(NativeApplicationCommand, "command", 8);
	assert_offset(NativeApplicationCommand, "flags", 10);
	assert_offset(NativeApplicationCommand, "reserved", 12);
	assert_offset(NativeApplicationCommand, "title", 16);
	assert_offset(NativeApplicationCommand, "title_length", 24);
	assert_offset(NativeApplicationCommand, "reserved2", 28);
	assert_offset(NativeApplicationCommand, "left", 32);
	assert_offset(NativeApplicationCommand, "top", 36);
	assert_offset(NativeApplicationCommand, "width", 40);
	assert_offset(NativeApplicationCommand, "height", 44);

	assert_offset(NativeControlEvent, "kind", 0);
	assert_offset(NativeControlEvent, "flags", 2);
	assert_offset(NativeControlEvent, "reserved", 4);
	assert_offset(NativeControlEvent, "revision", 8);
	assert_offset(NativeControlEvent, "data", 16);
	assert_offset(NativeControlEvent, "data_length", 24);
	assert_offset(NativeControlEvent, "reserved2", 28);

	assert_offset(NativeResourceCommand, "owner_view", 0);
	assert_offset(NativeResourceCommand, "resource_kind", 4);
	assert_offset(NativeResourceCommand, "command", 6);
	assert_offset(NativeResourceCommand, "key", 8);
	assert_offset(NativeResourceCommand, "key_length", 16);
	assert_offset(NativeResourceCommand, "data", 24);
	assert_offset(NativeResourceCommand, "data_length", 32);
	assert_offset(NativeResourceCommand, "reserved", 36);
	assert_offset(NativeResourceCommand, "a", 40);
	assert_offset(NativeResourceCommand, "b", 48);
}