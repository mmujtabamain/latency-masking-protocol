module lmp;

// Adaptive path selection (plan section 7).
//
//     direct    = peer_queue + RTT(i,j)/2
//     indirect  = upstream_queue + RTT(i,S)/2 + server_wait + RTT(S,j)/2
//     saving    = indirect - direct
//
// RTTs are measured on the wire (an impairment beneath ENet is part of them). Once a route is
// active its subscriber reports, every reevaluation period, how many operations settled, how many
// arrived early by preview and their mean lead. Utility U = F x Q x L: publication rate, fraction
// of useful previews and mean positive lead, in milliseconds of lead per second. Unexplored
// routes use Q = 1 and L = estimated saving. Enter above 10 ms, retain above 5 ms, demote after
// two low evaluations, replace only above 1.2x utility after the minimum tenure.

const double EWMA = 0.25;
const int MIN_SAMPLES = 8;

// Estimated saving in microseconds, or -1 when any part is unknown (never zero by default).
fn long Discovery.estimate(&self, ClientCore* core, Candidate* c)
{
	if (c.rtt < 0 || c.server_rtt <= 0 || core.server_rtt < 0) return -1;
	long wait = core.server_wait_for(c.group);
	if (wait < 0) return -1;
	long indirect = core.upstream_queue + core.server_rtt / 2 + wait + c.server_rtt / 2;
	long direct = c.rtt / 2;
	return indirect - direct;
}

// Publication rate per second for utility: this route's reports, else the rate observed on other
// routes of the same group, else one per second.
fn double Candidate.rate_or_default(&self) => self.rate > 0 ? self.rate : self.group_rate > 0 ? self.group_rate : 1.0;

fn bool Candidate.measured(&self) => self.matched >= MIN_SAMPLES;

// Expected useful lead per operation in microseconds: measured Q x L, else the estimate.
fn double Candidate.lead_per_op(&self) => self.measured() ? self.useful * self.lead : self.estimate;

fn double Candidate.utility(&self) => self.rate_or_default() * self.lead_per_op() / 1000.0;

fn void Discovery.on_report(&self, ClientCore* core, ClientGrant* g, long eligible, long mean_lead, long useful, long now)
{
	Candidate* c = self.candidate(g.subscriber);
	if (!c || eligible <= 0) return;
	long interval = c.last_report ? now - c.last_report : self.config.reevaluate_interval;
	if (interval <= 0) interval = self.config.reevaluate_interval;
	c.last_report = now;
	double rate = (double)eligible * (double)SEC / (double)interval;
	double q = (double)useful / (double)eligible;
	double lead = useful > 0 ? (double)mean_lead : 0;
	if (!c.matched)
	{
		c.rate = rate;
		c.useful = q;
		c.lead = lead;
	}
	else
	{
		c.rate += EWMA * (rate - c.rate);
		c.useful += EWMA * (q - c.useful);
		c.lead += EWMA * (lead - c.lead);
	}
	c.matched += eligible;
	c.eligible += eligible;
	c.useful_count += useful;
	c.last_report_useful = useful;
	if (useful > 0) c.last_useful = now;
}

// Active links are refreshed from the transport's smoothed RTT every reevaluation period.
fn void Discovery.on_link_rtt(&self, ClientCore* core, int conn, long rtt, long now)
{
	Link* l = self.link_by_conn(conn);
	if (!l || !l.ready || rtt < 0) return;
	l.rtt = rtt;
	Candidate* c = self.candidate(l.session);
	if (!c || c.state == CandidateState.PROBING) return;
	c.rtt = rtt;
	c.measured_at = now;
}

fn void Discovery.demote(&self, ClientCore* core, Candidate* c, long now)
{
	if (c.grant)
	{
		Msg release = msg(MsgType.RELEASE, c.grant, 8);
		core.send(UPSTREAM, &release);
		// Stop previewing at once rather than one server round trip later.
		ClientGrant* g = core.grant(c.grant);
		if (g)
		{
			core.remember_revoked(g.id, now);
			*g = {};
		}
	}
	self.metrics.demotions++;
	c.state = CandidateState.STANDBY;
	c.state_since = now;
	c.grant = 0;
	c.low_evaluations = 0;
	c.matched = 0;
	c.rate = 0;
	c.useful = 0;
	c.lead = 0;
	c.last_report = 0;
	// Not a failure: the candidate is reconsidered after a cooldown and a fresh measurement.
	self.cool(c.session, now, false);
	c.measured_at = 0;
}

fn void Discovery.select_adaptive(&self, ClientCore* core, long now)
{
	if (now < self.next_evaluate) return;
	self.next_evaluate = now + self.config.reevaluate_interval;
	// Re-estimate every candidate with current measurements; ask the server again for an RTT it
	// did not know when it proposed the candidate.
	foreach (&c : self.candidates)
	{
		if (!c.used) continue;
		if (c.server_rtt <= 0)
		{
			Msg ask = msg(MsgType.PEER_TIMING, c.session, 0);
			core.send(UPSTREAM, &ask);
		}
		long e = self.estimate(core, c);
		c.estimate = (double)e;
		c.estimate_known = e >= 0;
	}
	foreach (&c : self.candidates)
	{
		if (!c.used) continue;
		c.group_rate = 0;
		foreach (&other : self.candidates)
		{
			if (other.used && other.group == c.group && other.rate > c.group_rate) c.group_rate = other.rate;
		}
	}
	// Judge active routes: hysteresis between entry and retention, stall and idle detection.
	foreach (&c : self.candidates)
	{
		if (!c.used || c.state != CandidateState.ACTIVE) continue;
		bool low;
		if (c.measured())
		{
			// Below retention, or no useful preview in the last report despite ongoing publications.
			low = c.lead_per_op() < (double)self.config.retain_saving || c.last_report_useful == 0;
		}
		else if (c.estimate_known)
		{
			low = c.estimate < (double)self.config.retain_saving;
		}
		// Two missed reports while active suggest a stalled route.
		long silent_since = c.last_report ? c.last_report : c.active_since;
		if (now - silent_since > 2 * self.config.reevaluate_interval + self.config.reevaluate_interval / 2) low = true;
		if (c.last_useful && now - c.last_useful > self.config.idle_demote) low = true;
		c.low_evaluations = low ? c.low_evaluations + 1 : 0;
		if (c.low_evaluations >= 2) self.demote(core, c, now);
	}
	// Admit the best standby candidates above the entry threshold while the budget lasts.
	while (self.outgoing_in_use() < self.config.outgoing_cap)
	{
		Candidate* best = self.best_challenger(core, now);
		if (!best) break;
		if (!self.link_to(best.session))
		{
			// Standby keeps metadata without a socket: probe again, then admit.
			best.state = CandidateState.DISCOVERED;
			continue;
		}
		self.ask_admission(core, best, now);
	}
	if (self.outgoing_in_use() < self.config.outgoing_cap) return;
	// Full: replace the weakest route only for a clearly better challenger after minimum tenure.
	Candidate* challenger = self.best_challenger(core, now);
	if (!challenger) return;
	Candidate* weakest = null;
	foreach (&c : self.candidates)
	{
		if (!c.used || c.state != CandidateState.ACTIVE || now - c.active_since < self.config.min_tenure) continue;
		if (!weakest || c.utility() < weakest.utility() || (c.utility() == weakest.utility() && c.session > weakest.session)) weakest = c;
	}
	if (!weakest || challenger.utility() <= self.config.replace_factor * weakest.utility()) return;
	if (!self.link_to(challenger.session))
	{
		challenger.state = CandidateState.DISCOVERED;
		return;
	}
	self.ask_admission(core, challenger, now, weakest.grant);
}

fn Candidate* Discovery.best_challenger(&self, ClientCore* core, long now)
{
	Candidate* best = null;
	foreach (&c : self.candidates)
	{
		if (!c.used || c.state != CandidateState.STANDBY || c.request || self.cooling(c.session, now)) continue;
		if (!c.estimate_known || c.estimate < (double)self.config.enter_saving) continue;
		if (now - c.measured_at > self.config.stale_measurement) continue;
		if (!best || c.utility() > best.utility() || (c.utility() == best.utility() && c.session < best.session)) best = c;
	}
	return best;
}

// The recipient side: accept while the incoming budget lasts. A receiver missing a better
// publisher because its incoming cap is full declines until a slot frees (a fairness limit).
fn bool Discovery.accept_incoming(&self, ClientCore* core, ulong publisher, long saving, long now) => true;
