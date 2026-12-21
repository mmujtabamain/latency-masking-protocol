module lmp;

// Discovery and admission are implemented in milestone 3; these hooks keep the server core whole.
fn void ServerCore.on_discovery_message(&self, int slot, Msg* m, long now)
{
	self.metrics.invalid++;
}

fn void ServerCore.service_discovery(&self, long now)
{
}

fn void ServerCore.on_grant_removed(&self, GrantRec* g)
{
}

// Client-side discovery, probing and selection (milestones 3 and 5).
struct Discovery
{
	Config config;
}

fn void Discovery.init(&self, Config config)
{
	self.config = config;
}

fn void Discovery.free(&self)
{
}

fn void Discovery.on_peer_lost(&self, ClientCore* core, ulong session)
{
}

fn void Discovery.on_membership(&self, ClientCore* core)
{
}

fn void Discovery.on_upstream(&self, ClientCore* core, Msg* m, long now)
{
	core.metrics.upstream_invalid++;
}

fn void Discovery.on_grant(&self, ClientCore* core, ClientGrant* g, long now)
{
}

fn void Discovery.on_preview_arrival(&self, ClientCore* core, int conn, OpId id, long now)
{
}

fn void Discovery.on_peer(&self, ClientCore* core, int conn, Msg* m, long now)
{
	core.metrics.peer_invalid++;
}

fn void Discovery.service(&self, ClientCore* core, long now)
{
}

// A physical connection the adapter should open (to ipv4:port, host byte order).
struct Dial
{
	ulong pair;
	ulong partner;
	uint ipv4;
	ushort port;
}

fn Dial* Discovery.next_dial(&self) => null;

fn void Discovery.dialed(&self, ClientCore* core, Dial* dial, int conn, long now)
{
}

// A peer connection the adapter should close, or 0.
fn int Discovery.next_hangup(&self) => 0;

// An inbound or outbound peer connection completed; returns false to refuse it.
fn bool Discovery.on_peer_connected(&self, ClientCore* core, int conn, uint data, uint ipv4, ushort port, long now)
{
	return false;
}

fn int Discovery.candidate_count(&self) => 0;
fn long Discovery.best_rtt_ms(&self) => -1;
fn long Discovery.mean_lead_ms(&self) => -1;
