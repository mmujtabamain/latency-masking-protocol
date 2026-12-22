package com.mmujtabamain.lmpnetplay.lmp;

/** Budgets and timers of the direct-preview profile, in microseconds (spec section 8). */
public final class LmpConfig {
	public int outgoingCap = 4;
	public int incomingCap = 4;
	public int physicalCap = 8;
	public int probeBudget = 2;
	public long enterSaving = 10 * Lmp.MS;
	public long probeTimeout = 3 * Lmp.SEC;
	public long probeSpacing = 100 * Lmp.MS;
	public long staleMeasurement = 30 * Lmp.SEC;
	public long lease = 30 * Lmp.SEC;
	public long leaseRenew = 10 * Lmp.SEC;
	public long idleDemote = 30 * Lmp.SEC;
	public long expiry = 1 * Lmp.SEC;      // a preview not covered within this is dropped

	/** A shown operation is remembered this long for its decision, so a slow server's result is not played again. */
	public long operationExpiry = 5 * Lmp.SEC;

	/** HELLO's client tag: outgoing cap, incoming cap, physical cap, one byte each. */
	public long packedCaps() {
		return ((long) outgoingCap << 16) | ((long) incomingCap << 8) | physicalCap;
	}
}
