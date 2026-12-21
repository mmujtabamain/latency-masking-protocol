module test_shared_impair;

import shared;

fn void impairment_specs_parse_hosts_ports_starts_and_values() @test
{
	Impairments list;
	assert(list.add("upstream=80"));
	assert(list.add("peer:41000@6500=150/10/5"));
	assert(list.add("server@1000=0/0/100"));
	assert(list.count == 3);
	ImpairStep a = list.steps[0];
	assert(a.host == ImpairHost.UPSTREAM && a.port == 0 && a.start_us == 0 && a.delay_us == 80_000 && !a.jitter_us && !a.loss_ppm);
	ImpairStep b = list.steps[1];
	assert(b.host == ImpairHost.PEER && b.port == 41000 && b.start_us == 6_500_000);
	assert(b.delay_us == 150_000 && b.jitter_us == 10_000 && b.loss_ppm == 50_000);
	ImpairStep c = list.steps[2];
	assert(c.host == ImpairHost.SERVER && c.start_us == 1_000_000 && c.loss_ppm == 1_000_000);
}

fn void malformed_impairment_specs_are_rejected() @test
{
	Impairments list;
	assert(!list.add("upstream"));
	assert(!list.add("sideways=10"));
	assert(!list.add("peer:70000=10"));
	assert(!list.add("peer=-5"));
	assert(!list.add("peer=10/1/101"));
	assert(!list.add("peer=10/1/1/1"));
	assert(!list.add("peer@x=10"));
	assert(!list.add("peer="));
	assert(list.count == 0);
}
