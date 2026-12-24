package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.speculative.SpeculativeServer;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keeps this client's hidden server: started in the background when LMP is on in a world whose
 * server has the mod, stopped when either ends. Without it (still starting, or it cannot run
 * here) other players' block actions simply arrive with the real server's updates.
 */
final class SpeculativeHost {
	private static final AtomicReference<SpeculativeServer> server = new AtomicReference<>();
	private static volatile int wanted; // the current start; 0: none
	private static int starts;

	private SpeculativeHost() {}

	static SpeculativeServer get() {
		SpeculativeServer s = server.get();
		return s != null && s.alive() ? s : null;
	}

	static void want(boolean on) {
		if (on == (wanted != 0)) return;
		if (!on) {
			wanted = 0;
			SpeculativeServer s = server.getAndSet(null);
			if (s != null) s.close();
			return;
		}
		int mine = wanted = ++starts;
		Thread t = new Thread(() -> start(mine), "LMP speculative server start");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		t.start();
	}

	private static void start(int mine) {
		long begin = System.nanoTime();
		try {
			SpeculativeServer s = SpeculativeServer.start();
			if (wanted == mine) server.set(s);
			if (wanted != mine) { // left meanwhile
				server.compareAndSet(s, null);
				s.close();
				return;
			}
			LmpNetplay.LOGGER.info("LMP: this client's speculative server is ready after {} ms", (System.nanoTime() - begin) / 1_000_000);
		} catch (Throwable t) {
			LmpNetplay.LOGGER.warn("LMP: the speculative server could not start; other players' block actions wait for the server", t);
		}
	}
}
