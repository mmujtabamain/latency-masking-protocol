package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.lmp.CoreClient;
import com.mmujtabamain.lmpnetplay.speculative.Actor;
import com.mmujtabamain.lmpnetplay.speculative.Speculation;
import com.mmujtabamain.lmpnetplay.speculative.SpeculativeServer;
import com.mojang.serialization.JavaOps;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** The running Minecraft client, as {@link Speculation} sees it. Client thread only. */
public final class ClientGame implements Speculation.Game {
	private static final double NEAR = 48; // blocks: whose actions the hidden server is kept ready for
	private final CoreClient core;
	private final Minecraft mc = Minecraft.getInstance();
	private static boolean dispatching;
	private static boolean swung;

	ClientGame(CoreClient core) {
		this.core = core;
	}

	@Override
	public void execute(Runnable task) {
		mc.execute(task);
	}

	@Override
	public ResourceKey<Level> dimension() {
		return mc.level.dimension();
	}

	@Override
	public Actor viewer() {
		return mc.level == null || mc.player == null ? null : actor(mc.player, null, false);
	}

	private RemotePlayer remote(long publisher) {
		Integer id = core.playerOf(publisher);
		return id != null && mc.level != null && mc.level.getEntity(id) instanceof RemotePlayer p ? p : null;
	}

	@Override
	public Actor player(long publisher) {
		RemotePlayer p = remote(publisher);
		if (p == null) return null;
		CoreClient.Publisher known = core.publisher(publisher);
		Action newest = known == null ? null : Action.decode(known.elementAt(known.newest));
		// Their own newest place and look, as long as it is near where the real server has them.
		if (newest != null && p.getPositionCodec().getBase().distanceToSqr(newest.x(), newest.y(), newest.z()) > 16 * 16) newest = null;
		return actor(p, newest, true);
	}

	@Override
	public Collection<Actor> others() {
		List<Actor> all = new ArrayList<>();
		for (CoreClient.Publisher known : core.publishers()) {
			RemotePlayer p = remote(known.session);
			if (p != null && p.distanceToSqr(mc.player) < NEAR * NEAR) all.add(actor(p, Action.decode(known.elementAt(known.newest)), false));
		}
		return all;
	}

	private Actor actor(Player p, Action pose, boolean hands) {
		PlayerInfo info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(p.getUUID());
		if (pose == null) pose = new Action(p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(), p.getYHeadRot(),
			(p.onGround() ? Action.ON_GROUND : 0) | (p.isShiftKeyDown() ? Action.SNEAKING : 0));
		return new Actor(p.getId(), p.getGameProfile().name(), p.getUUID(), info == null ? GameType.SURVIVAL : info.getGameMode(), pose,
			hands ? translate(p.getMainHandItem()) : ItemStack.EMPTY, hands ? translate(p.getOffhandItem()) : ItemStack.EMPTY);
	}

	/** An item for the hidden server: enchantments and such are looked up there by name, not shared. */
	private ItemStack translate(ItemStack stack) {
		SpeculativeServer server = SpeculativeHost.get();
		if (stack.isEmpty() || server == null || stack.getComponentsPatch().isEmpty()) return stack.copy();
		return ItemStack.CODEC.encodeStart(mc.level.registryAccess().createSerializationContext(JavaOps.INSTANCE), stack)
			.flatMap(o -> ItemStack.CODEC.parse(server.registryAccess().createSerializationContext(JavaOps.INSTANCE), o))
			.result().orElseGet(() -> new ItemStack(stack.getItem(), stack.getCount()));
	}

	@Override
	public BlockState blockAt(BlockPos pos) {
		return mc.level != null && mc.level.hasChunkAt(pos) && !mc.level.isOutsideBuildHeight(pos) ? mc.level.getBlockState(pos) : null;
	}

	@Override
	public boolean mayShow(BlockPos pos) {
		return !BlockGuesses.local(pos);
	}

	@Override
	public void show(BlockPos pos, BlockState state) {
		if (blockAt(pos) != null) BlockGuesses.show(mc.level, pos.immutable(), state);
	}

	@Override
	@SuppressWarnings("unchecked")
	public Runnable play(Packet<?> event) {
		if (mc.getConnection() == null || mc.level == null) return null;
		ClientLevel level = mc.level;
		Map<BlockPos, BlockState> before = event instanceof ClientboundBlockEventPacket ? new LinkedHashMap<>() : null;
		dispatching = true;
		swung = false;
		BlockGuesses.record = before;
		try {
			((Packet<ClientGamePacketListener>) event).handle(mc.getConnection());
		} finally {
			dispatching = false;
			BlockGuesses.record = null;
		}
		// Mid-swing vanilla ignores another one: then the server's own must still be played.
		if (event instanceof ClientboundSwingAnimationPacket && !swung) return null;
		if (before == null || before.isEmpty()) return Speculation.NOTHING;
		// A piston moves blocks on every client by itself: put them back if the server's never moved.
		return () -> {
			if (mc.level == level) before.forEach(this::show);
		};
	}

	/** Vanilla started (or, mid-swing, refused) a swing on a remote player. */
	public static void swung(boolean started) {
		if (dispatching) swung |= started;
	}

	@Override
	public Packet<?> swing(long publisher) {
		RemotePlayer p = remote(publisher);
		return new ClientboundSwingAnimationPacket(p, InteractionHand.MAIN_HAND, p.getItemInHand(InteractionHand.MAIN_HAND).getAttackAnimation());
	}
}
