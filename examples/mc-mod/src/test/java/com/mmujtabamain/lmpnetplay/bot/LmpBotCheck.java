package com.mmujtabamain.lmpnetplay.bot;

import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import com.mmujtabamain.lmpnetplay.lmp.LmpClient;

/**
 * The headless two-client check (examples/mc-mod README): two bots join a running server with
 * the mod, walk near each other, then one walks out of tracking range. Exits 0 when:
 * routes form both ways, each receives the other's actions directly and ahead of the server's
 * covering update, the previews decode to positions near the other bot, and the routes are
 * revoked once Minecraft stops tracking. Usage: LmpBotCheck [host] [port].
 */
public final class LmpBotCheck {
	public static void main(String[] args) throws Exception {
		net.minecraft.SharedConstants.tryDetectVersion();
		net.minecraft.server.Bootstrap.bootStrap();
		String host = args.length > 0 ? args[0] : "127.0.0.1";
		int port = args.length > 1 ? Integer.parseInt(args[1]) : 25565;
		LmpBot alice = new LmpBot("Alice"), bob = new LmpBot("Bob");
		alice.connect(host, port);
		Thread.sleep(500);
		bob.connect(host, port);
		int failures = 0;
		long start = System.nanoTime();
		double ax = 0, az = 0;
		boolean together = false;
		int ticks = 0;
		// Phase 1: up to 60 s close together, until both have routes and previews flowing.
		for (; ticks < 1200; ticks++) {
			tick(alice, bob, ticks, false);
			if (ticks % 20 == 0 && ticks > 0) report(ticks, alice, bob);
			if (alice.lmp.grants().size() >= 2 && bob.lmp.grants().size() >= 2 && alice.lmp.metrics.leadCount > 40 &&
				bob.lmp.metrics.leadCount > 40) {
				together = true;
				break;
			}
			if (alice.closed || bob.closed) break;
		}
		report(ticks, alice, bob);
		failures += check(together, "routes form both ways and previews flow (within 60 s)");
		failures += check(alice.lmp.metrics.previewsReceived > 0 && bob.lmp.metrics.previewsReceived > 0, "each bot received direct previews");
		failures += check(lead(alice) > 0 && lead(bob) > 0, "previews arrive before the server's covering update (lead "
			+ lead(alice) / 1000.0 + " / " + lead(bob) / 1000.0 + " ms)");
		failures += check(near(alice, bob) && near(bob, alice), "previews decode to positions near the other bot");
		failures += check(alice.lmp.metrics.unauthorized == 0 && bob.lmp.metrics.unauthorized == 0, "no unauthorized previews");
		int vanilla = alice.vanillaUpdates.values().stream().mapToInt(Integer::intValue).sum();
		failures += check(vanilla > 0, "vanilla entity updates still arrive alongside (" + vanilla + ")");
		// Both keep moving, so each confirmation must come with a new vanilla position (a few at the start may not).
		int early = alice.earlyCoverages + bob.earlyCoverages, coverages = alice.coverages + bob.coverages;
		failures += check(early * 20 <= coverages, "coverage follows the vanilla position it confirms (" + early + " early of " + coverages + ")");
		// Phase 1a: Alice punches 20 times, every other time again 2 ticks later: vanilla refuses that one.
		int shown = bob.punchesShown, accepted = bob.punchesAccepted, rejected = bob.punchesRejected, swings = bob.swings;
		int ahead = 0;
		for (int t = 0; t < 20 * 12; t++, ticks++) {
			if (t % 12 == 0) {
				int before = bob.punchesAccepted, seen = bob.punchesShown;
				alice.punch();
				for (int k = 0; k < 40 && bob.punchesShown == seen; k++) {
					Thread.sleep(1);
					bob.drain();
				}
				if (bob.punchesShown > seen && bob.punchesAccepted == before) ahead++;
			}
			if (t % 24 == 2) alice.punch();
			tick(alice, bob, ticks, false);
		}
		shown = bob.punchesShown - shown;
		accepted = bob.punchesAccepted - accepted;
		rejected = bob.punchesRejected - rejected;
		swings = bob.swings - swings;
		failures += check(shown == 30, "every punch is previewed once (" + shown + " of 30)");
		failures += check(ahead >= 15, "previews show before the server's answer (" + ahead + " of 20)");
		failures += check(accepted == 20 && rejected == 10, "the server accepts single punches and refuses the ones mid-swing (" + accepted + " / " + rejected + ")");
		failures += check(swings == accepted && bob.undecidedSwings == 0 && bob.punchesExpired == 0 && bob.lmp.operations().pending() == 0,
			"each accepted punch has one vanilla swing right after its decision, nothing is left pending (" + swings + ")");
		// Phase 1b: Alice switches to relay mode live (the protocol's relay-only mode): her
		// routes go, the server relays Bob's actions to her instead; then back to adaptive.
		alice.lmp.setMode(Lmp.MODE_RELAY | Lmp.MODE_OPERATIONS, alice.peerPort);
		long relayedBefore = alice.lmp.metrics.relayedReceived;
		boolean relayOk = false;
		for (int t = 0; t < 200 && !relayOk; t++, ticks++) {
			tick(alice, bob, ticks, false);
			relayOk = alice.lmp.grants().isEmpty() && alice.lmp.links().isEmpty() && bob.lmp.grants().isEmpty() &&
				alice.lmp.metrics.relayedReceived - relayedBefore > 20 && near(alice, bob);
		}
		report(ticks, alice, bob);
		failures += check(relayOk, "live switch to relay: routes and links close, Bob's actions arrive relayed (" +
			(alice.lmp.metrics.relayedReceived - relayedBefore) + ")");
		int relayedPunch = alice.punchesShown;
		bob.punch();
		for (int t = 0; t < 6; t++, ticks++) tick(alice, bob, ticks, false);
		failures += check(alice.punchesShown == relayedPunch + 1, "a punch reaches a player without a route through the relay");
		alice.lmp.setMode(Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, alice.peerPort);
		boolean back = false;
		for (int t = 0; t < 600 && !back; t++, ticks++) {
			tick(alice, bob, ticks, false);
			back = alice.lmp.grants().size() >= 2 && bob.lmp.grants().size() >= 2;
		}
		report(ticks, alice, bob);
		failures += check(back, "live switch back to adaptive: routes form again");
		// Phase 2: Bob walks 220 blocks away; tracking stops and the routes go.
		boolean revoked = false;
		for (int t = 0; t < 600; t++) {
			tick(alice, bob, ticks + t, true);
			if (t % 40 == 0) report(ticks + t, alice, bob);
			if (Math.abs(bob.x - alice.x) > 200 && alice.lmp.grants().isEmpty() && bob.lmp.grants().isEmpty()) {
				revoked = true;
				break;
			}
		}
		report(-1, alice, bob);
		failures += check(revoked, "routes are revoked once Minecraft stops tracking");
		failures += check(!alice.closed && !bob.closed, "both bots stayed connected" + (alice.closed || bob.closed ? " (" + alice.closeReason + bob.closeReason + ")" : ""));
		alice.close();
		bob.close();
		System.out.printf("LMP bot check: %s in %.1f s%n", failures == 0 ? "PASS" : failures + " FAILED", (System.nanoTime() - start) / 1e9);
		System.exit(failures == 0 ? 0 : 1);
	}

	static double cx = Double.NaN, cz;

	/** Alice circles a meeting point (her first position); Bob circles beside her, or walks east when apart. */
	static void tick(LmpBot alice, LmpBot bob, int t, boolean apart) throws InterruptedException {
		if (Double.isNaN(cx) && alice.positioned) {
			cx = alice.x;
			cz = alice.z;
		}
		double angle = t * 0.05, ox = Double.isNaN(cx) ? 0 : cx, oz = Double.isNaN(cx) ? 0 : cz;
		alice.tick(ox + Math.cos(angle) * 3, oz + Math.sin(angle) * 3, 0.25);
		if (apart) bob.tick(bob.x + 10, bob.z, 0.9);
		else {
			// Far away (a previous run left Bob elsewhere): walk over first, well under the server's speed check.
			double tx = ox + 4 + Math.cos(-angle) * 3, tz = oz + Math.sin(-angle) * 3;
			boolean far = Math.hypot(bob.x - tx, bob.z - tz) > 8;
			bob.tick(tx, tz, far ? 0.9 : 0.25);
		}
		for (int k = 0; k < 10; k++) {
			Thread.sleep(5);
			alice.drain();
			bob.drain();
		}
	}

	static long lead(LmpBot b) {
		return b.lmp.metrics.leadCount == 0 ? 0 : b.lmp.metrics.leadSum / b.lmp.metrics.leadCount;
	}

	static boolean near(LmpBot receiver, LmpBot other) {
		LmpClient.Publisher p = receiver.lmp.publisher(other.lmp.session);
		if (p == null) return false;
		// The newest element received, covered or not.
		Action a = Action.decode(p.elementAt(p.newest));
		return a != null && Math.abs(a.x() - other.x) < 3 && Math.abs(a.z() - other.z) < 3;
	}

	static int check(boolean ok, String what) {
		System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
		return ok ? 0 : 1;
	}

	static void report(int tick, LmpBot a, LmpBot b) {
		if (System.getenv("LMP_BOT_TRACE") != null) {
			for (LmpBot x : new LmpBot[] {a, b}) {
				var m = x.lmp.metrics;
				System.out.printf("  %s phase=%s pos=%.1f,%.1f,%.1f probesOk=%d probesFailed=%d hellosRejected=%d peerInvalid=%d unauthorized=%d%n",
					x.name, x.phase, x.x, x.y, x.z, m.probeSuccesses, m.probeFailures, m.hellosRejected, m.peerInvalid, m.unauthorized);
			}
		}
		System.out.printf("[%s] Alice routes=%d links=%d recv=%d lead=%.1fms | Bob routes=%d links=%d recv=%d lead=%.1fms dx=%.0f%n",
			tick < 0 ? "end" : "t" + tick, a.lmp.grants().size(), a.lmp.links().size(), a.lmp.metrics.previewsReceived, lead(a) / 1000.0,
			b.lmp.grants().size(), b.lmp.links().size(), b.lmp.metrics.previewsReceived, lead(b) / 1000.0, b.x - a.x);
	}
}
