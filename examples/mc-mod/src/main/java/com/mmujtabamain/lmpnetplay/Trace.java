package com.mmujtabamain.lmpnetplay;

/**
 * Opt-in trace of an operation's path (start the game or server with {@code -Dlmp.trace=true}):
 * one log line per point, with the local monotonic time. Metadata only, never packet contents.
 * Times are only comparable within one process.
 */
public final class Trace {
	public static final boolean ON = Boolean.getBoolean("lmp.trace");

	private Trace() {}

	/**
	 * @param point where: client-send, server-handle, server-broadcast, server-coverage, server-decide,
	 *              peer-receive, client-apply, client-settle, client-echo
	 * @param who   the publisher (entity or session id), {@code op} the sequence, 0 when there is none
	 */
	public static void log(String point, String type, long who, long op) {
		if (ON) LmpNetplay.LOGGER.info("LMP-TRACE t={} point={} type={} who={} op={}", System.nanoTime() / 1_000, point, type, who, op);
	}
}
