module gpui::abi;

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
}