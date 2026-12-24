package com.mmujtabamain.lmpnetplay.speculative;

import com.mmujtabamain.lmpnetplay.Trace;
import com.mmujtabamain.lmpnetplay.action.Results;
import com.mmujtabamain.lmpnetplay.lmp.CoreClient;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Other players' actions on this client: each arrives as the packet its player sent, runs on the
 * hidden server, and what that gives off is shown at once. When the real server's results come,
 * those already shown are skipped and its blocks stand. Everything here is on the client thread.
 */
public final class Speculation implements CoreClient.OperationsHandler {
	/** This client's game, as far as an action needs it. */
	public interface Game {
		/** Runs on the client thread, soon. */
		void execute(Runnable task);

		ResourceKey<Level> dimension();

		Actor viewer();

		/** The player behind an LMP session as this client knows them, or null when not visible here. */
		Actor player(long publisher);

		/** Every player near the viewer whose actions could arrive. */
		Collection<Actor> others();

		/** The block shown now, or null outside loaded chunks. */
		BlockState blockAt(BlockPos pos);

		/** Whether another player's block may be shown early here (not where this player is building). */
		boolean mayShow(BlockPos pos);

		void show(BlockPos pos, BlockState state);

		/**
		 * Plays an event through vanilla's handler. Null when it had no visible effect, else what
		 * takes it back if the real server never sends it ({@link #NOTHING} for a sound).
		 */
		Runnable play(Packet<?> event);

		/** The swing of an ordinary punch, for a client whose hidden server is not running. */
		Packet<?> swing(long publisher);
	}

	public static final Runnable NOTHING = () -> {};
	private static final int WAITING = 256;

	private record Op(long publisher, long sequence) {}

	private record Action(Op op, Packet<ServerGamePacketListener> packet) {}

	private final Game game;
	private final Supplier<SpeculativeServer> server;
	private final Results<Op, BlockPos, BlockState> results = new Results<>();
	/** Previewed and not decided: only these may still be shown. */
	private final Set<Op> undecided = new HashSet<>();
	private final Map<Op, Map<String, Runnable>> undo = new HashMap<>();
	private final ArrayDeque<Action> queue = new ArrayDeque<>();
	private boolean running;
	private int epoch;
	/** Actions shown early, too late (the real server was faster), and that this client could not tell. */
	public long shown, late, unknown;

	public Speculation(Game game, Supplier<SpeculativeServer> server) {
		this.game = game;
		this.server = server;
	}

	public long matched() {
		return results.matched;
	}

	public long corrected() {
		return results.corrected;
	}

	/** Once per client tick: the hidden server keeps the places around these players ready. */
	public void tick() {
		SpeculativeServer s = server.get();
		if (s == null && running) { // it stopped in the middle of an action: that one gets no answer
			running = false;
			epoch++;
			next();
		}
		Actor viewer = game.viewer();
		if (s != null && viewer != null) s.follow(game.dimension(), viewer, game.others());
	}

	// ----------------------------------------------------------------------------------------
	// LMP's side.

	@Override
	public void preview(long publisher, long sequence, byte[] payload) {
		Trace.log("peer-receive", "operation-" + payload[0], publisher, sequence);
		Packet<ServerGamePacketListener> packet = Carried.decode(payload);
		if (packet == null || queue.size() >= WAITING) return;
		Op op = new Op(publisher, sequence);
		undecided.add(op);
		queue.add(new Action(op, packet));
		next();
	}

	/** One action at a time: the next one starts from the blocks the last one left. */
	private void next() {
		while (!running && !queue.isEmpty()) run(queue.poll());
	}

	private void run(Action a) {
		SpeculativeServer s = server.get();
		Actor actor = game.player(a.op.publisher), viewer = game.viewer();
		if (actor == null || viewer == null) return;
		boolean punch = a.packet instanceof ServerboundPunchPacket;
		if (s == null) {
			if (punch && undecided.contains(a.op)) show(a.op, List.of(game.swing(a.op.publisher)));
			return;
		}
		BlockPos center = Carried.target(a.packet);
		if (center == null) center = BlockPos.containing(actor.pose().x(), actor.pose().y(), actor.pose().z());
		BlockBox box = punch ? null : BlockBox.around(center, game::blockAt);
		if (!punch && box == null) return;
		running = true;
		int started = epoch;
		// Also when it was decided meanwhile: digging spans several packets, so it must not miss one.
		s.perform(game.dimension(), actor, viewer, box, a.packet, events -> game.execute(() -> {
			if (started != epoch) return;
			running = false;
			if (events == null) unknown++;
			else if (undecided.contains(a.op)) show(a.op, events);
			else late++;
			next();
		}));
	}

	private void show(Op op, List<Packet<?>> events) {
		boolean any = false;
		for (Packet<?> p : events) {
			if (p instanceof ClientboundBlockUpdatePacket b) {
				BlockState now = game.blockAt(b.getPos());
				if (now == null || now == b.getBlockState() || !game.mayShow(b.getPos())) continue;
				results.place(op, b.getPos(), now, b.getBlockState());
				game.show(b.getPos(), b.getBlockState());
			} else {
				Runnable back = game.play(p);
				if (back == null) {
					// Vanilla sends some swings twice and ignores the second: the server's second one
					// comes later, when it would start another swing, so it counts as shown too.
					if (!results.unmatched(op).contains(Events.key(p))) continue;
					back = NOTHING;
				}
				results.event(op, Events.key(p));
				if (back != NOTHING) undo.computeIfAbsent(op, k -> new HashMap<>()).put(Events.key(p), back);
			}
			any = true;
		}
		if (any) shown++;
		Trace.log(any ? "client-apply" : "client-skip", "operation", op.publisher, op.sequence);
	}

	@Override
	public void settle(long publisher, long sequence, CoreClient.OperationOutcome outcome) {
		Trace.log("client-settle", outcome.toString(), publisher, sequence);
		Op op = new Op(publisher, sequence);
		undecided.remove(op);
		if (outcome == CoreClient.OperationOutcome.ACCEPTED) results.arriving(op);
		else finish(op);
	}

	@Override
	public void complete(long publisher, long sequence) {
		finish(new Op(publisher, sequence));
	}

	private void finish(Op op) {
		Map<String, Runnable> back = undo.remove(op);
		if (back != null) for (String key : results.unmatched(op)) back.getOrDefault(key, NOTHING).run();
		results.finish(op).forEach((pos, state) -> {
			BlockState now = game.blockAt(pos);
			if (now != null && now != state) {
				Trace.log("client-correct", state.toString(), op.publisher, op.sequence);
				game.show(pos, state);
			}
		});
	}

	// ----------------------------------------------------------------------------------------
	// The real server's side.

	/** Whether this packet of the real server repeats an event already shown: it must not be handled again. */
	public boolean seen(Packet<?> packet) {
		return results.waiting() && results.seen(Events.key(packet));
	}

	/** The real server's block at a place. Returns what to show: that, or a newer action it has not answered. */
	public BlockState truth(BlockPos pos, BlockState state) {
		BlockState shown = results.truth(pos, state);
		return shown == null ? state : shown;
	}

	/** This player acts here: their own prediction starts from the server's block. Null when nothing was guessed. */
	public BlockState release(BlockPos pos) {
		return results.release(pos);
	}

	/** The chunk was replaced or unloaded. */
	public void forget(java.util.function.Predicate<BlockPos> gone) {
		results.forget(gone);
	}

	/** Another world, or LMP switched off: puts back every block still waiting, when {@code restore}. */
	public void reset(boolean restore) {
		if (restore) results.truths().forEach(game::show);
		results.clear();
		undecided.clear();
		undo.clear();
		queue.clear();
		running = false;
		epoch++;
	}

	public boolean idle() {
		return !running && queue.isEmpty() && undecided.isEmpty() && results.isEmpty();
	}
}
