module lmp;

// Adaptive selection is implemented in milestone 5; until then it behaves like random selection.
fn void Discovery.select_adaptive(&self, ClientCore* core, long now)
{
	foreach (&c : self.candidates)
	{
		if (self.outgoing_in_use() >= self.config.outgoing_cap) return;
		if (!c.used || c.state != CandidateState.STANDBY || c.request || self.cooling(c.session, now)) continue;
		if (now - c.measured_at > self.config.stale_measurement || !self.link_to(c.session)) continue;
		self.ask_admission(core, c, now);
	}
}

fn bool Discovery.accept_incoming(&self, ClientCore* core, ulong publisher, long saving, long now) => true;
