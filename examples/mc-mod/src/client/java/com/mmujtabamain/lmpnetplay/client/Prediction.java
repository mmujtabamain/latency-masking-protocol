package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.Trace;
import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.lmp.CoreClient;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Vanilla still advances its delta codec. Only defer its visual targets while LMP leads. Previews
 * use the same entity interpolation as vanilla updates, so movement looks alike with LMP on and off.
 */
public final class Prediction {
	private static final WeakHashMap<RemotePlayer, Prediction> active = new WeakHashMap<>();
	private static final Map<Long, Long> teleported = new HashMap<>();
	private final long publisherSession;
	private long sequence;
	private Action shown;
	private Vec3 position;
	private float yaw, pitch, head;
	private boolean sneak, sprint, swim;

	private Prediction(RemotePlayer player, long publisherSession) {
		this.publisherSession = publisherSession;
		var target = player.isInterpolating() ? player.getInterpolation().target() : null;
		position = player.getPositionCodec().getBase();
		yaw = target != null ? target.yRot() : player.getYRot();
		pitch = target != null ? target.xRot() : player.getXRot();
		head = player.getYHeadRot();
		readFlags(player);
	}

	private void readFlags(RemotePlayer player) {
		sneak = player.isShiftKeyDown();
		sprint = player.isSprinting();
		swim = player.isSwimming();
	}

	static void show(RemotePlayer player, CoreClient.Publisher publisher, Action action) {
		if (publisher.newest <= teleported.getOrDefault(publisher.session, 0L)) return;
		Prediction state = active.computeIfAbsent(player, p -> new Prediction(p, publisher.session));
		if (state.sequence >= publisher.newest) return;
		state.sequence = publisher.newest;
		Trace.log("client-apply", "state", publisher.session, publisher.newest);
		Action previous = state.shown;
		state.shown = action;
		if (previous == null || !previous.matches(action.x(), action.y(), action.z(), action.yRot(), action.xRot(), 0, 0))
			player.moveOrInterpolateTo(new Vec3(action.x(), action.y(), action.z()), action.yRot(), action.xRot());
		if (previous == null || previous.headYRot() != action.headYRot()) player.lerpHeadTo(action.headYRot());
		state.showFlags(player);
	}

	private void showFlags(RemotePlayer player) {
		player.setShiftKeyDown(shown.has(Action.SNEAKING));
		player.setSprinting(shown.has(Action.SPRINTING));
		player.setSwimming(shown.has(Action.SWIMMING));
	}

	public static void flags(Entity entity) {
		Prediction state = active.get(entity);
		if (state != null && entity instanceof RemotePlayer player) {
			state.readFlags(player);
			state.showFlags(player);
		}
	}

	public static boolean defer(Entity entity, Vec3 position, Float yaw, Float pitch, Float head) {
		Prediction state = active.get(entity);
		if (state == null) return false;
		if (position != null) state.position = position;
		if (yaw != null) state.yaw = yaw;
		if (pitch != null) state.pitch = pitch;
		if (head != null) state.head = head;
		return true;
	}

	static void reconcile(CoreClient core, long now) {
		active.entrySet().removeIf(entry -> {
			Prediction state = entry.getValue();
			RemotePlayer player = entry.getKey();
			CoreClient.Publisher current = core == null ? null : core.publisher(state.publisherSession);
			if (current != null && current.latest(now, core.config.expiry) != null && !player.isRemoved()) return false;
			if (!player.isRemoved()) state.restore(player);
			return true;
		});
	}

	private void restore(RemotePlayer player) {
		// Vanilla quantizes relative positions and angles.
		if (!shown.matches(position.x, position.y, position.z, yaw, pitch, 1.0 / 4096, 360f / 256))
			player.moveOrInterpolateTo(position, yaw, pitch);
		if (!Action.sameAngle(shown.headYRot(), head, 360f / 256)) player.lerpHeadTo(head);
		if (player.isShiftKeyDown() != sneak) player.setShiftKeyDown(sneak);
		if (player.isSprinting() != sprint) player.setSprinting(sprint);
		if (player.isSwimming() != swim) player.setSwimming(swim);
	}

	public static void teleport(Entity entity) {
		Prediction state = active.remove(entity);
		if (state != null && entity instanceof RemotePlayer player) {
			teleported.put(state.publisherSession, state.sequence);
			state.restore(player);
		}
	}
}
