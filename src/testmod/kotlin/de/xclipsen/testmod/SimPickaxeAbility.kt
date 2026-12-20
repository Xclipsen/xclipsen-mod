package de.xclipsen.testmod

import com.mojang.authlib.GameProfile
import de.xclipsen.testmod.mixin.PlayerInfoUpdatePacketAccessor
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import java.util.EnumSet
import java.util.Locale
import java.util.UUID

/**
 * The kit drill's Pickobulus as Hypixel runs it, for the Auto Miner's sim runs ([SimSettings.PICKOBULUS_ABILITY]): the
 * tab list's "Pickobulus: Available" / "Pickobulus: 12s" line (refreshed each second), a right click with the drill while
 * it is ready throws it ("You used your Pickobulus Pickaxe Ability!", the blast of [SimPickobulus] where the throw from
 * above the eye hits), a click during the cooldown answers "This ability is on cooldown for Ns.", and "Pickobulus is now
 * available!" ends it. The blast is the Pickobulus Helper's fixed rule (exposed ores -3..+2 around the impact), computed
 * here on the server. Server thread only.
 */
object SimPickaxeAbility {
	private val LOGGER = TestWorld.LOGGER

	private var readyAtTick = 0
	private var lastUseTick = Int.MIN_VALUE / 2
	private var shownText: String? = null
	private var shown = false
	private var uses = 0

	fun reset() {
		readyAtTick = 0
		lastUseTick = Int.MIN_VALUE / 2
		shownText = null
		shown = false
		uses = 0
	}

	/** A right click of [player]; true when the drill's ability took it (also the second packet of the same click). */
	fun onUse(player: ServerPlayer): Boolean {
		if (!SimSettings.PICKOBULUS_ABILITY.value || !MiningSimulation.active) return false
		if (SkyblockItems.skyblockId(player.mainHandItem) != SkyblockItems.MINING_DRILL) return false
		val server = player.level().server
		val now = server.tickCount
		if (now - lastUseTick <= SAME_CLICK_TICKS) return true
		lastUseTick = now
		if (now < readyAtTick) {
			val seconds = (readyAtTick - now) / TICKS_PER_SECOND.toDouble()
			player.sendSystemMessage(Component.literal(String.format(Locale.ROOT, "§cThis ability is on cooldown for %.0fs.", kotlin.math.ceil(seconds))))
			return true
		}
		val level = player.level()
		val start = player.eyePosition.add(0.0, THROW_HEIGHT, 0.0)
		val end = start.add(player.lookAngle.scale(THROW_REACH))
		val hit = level.clip(ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
		val impact = (hit as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }?.blockPos
		readyAtTick = now + SimSettings.PICKOBULUS_COOLDOWN.value * TICKS_PER_SECOND
		uses++
		val line = Component.literal("§aYou used your §6Pickobulus §aPickaxe Ability!")
		player.sendSystemMessage(line)
		val broken = if (impact != null) SimPickobulus.blast(server, impact, blast(level, impact), player) else emptyMap()
		val destroyed = broken.values.sum()
		if (destroyed > 0) {
			// Hypixel's count of the blast (PickobulusLearning and the Auto Miner's Gourmand trace read it).
			val count = Component.literal("§7Your §6Pickobulus §7destroyed §e$destroyed §7block${if (destroyed == 1) "" else "s"}!")
			player.sendSystemMessage(count)
			LOGGER.info("[MiningSim] CHAT {}", count.string)
		}
		LOGGER.info(
			"[MiningSim] ABILITY Pickobulus #{} at {} broke {} ({}), ready again in {} s",
			uses, impact?.toShortString() ?: "nothing", broken.values.sum(), broken.entries.joinToString(",") { "${it.key}=${it.value}" },
			SimSettings.PICKOBULUS_COOLDOWN.value,
		)
		showTab(server)
		return true
	}

	fun tick(server: MinecraftServer) {
		if (!SimSettings.PICKOBULUS_ABILITY.value || !MiningSimulation.active) {
			if (shown) removeTab(server)
			return
		}
		val now = server.tickCount
		if (readyAtTick > 0 && now == readyAtTick) {
			val line = Component.literal("§6Pickobulus §ais now available!")
			server.playerList.broadcastSystemMessage(line, false)
			LOGGER.info("[MiningSim] CHAT {}", line.string)
			showTab(server)
		}
		if (now % TICKS_PER_SECOND == 0) showTab(server)
	}

	/** The fixed rule: every mineable ore offset -3 to +2 from [impact] on each axis with a face touching air. */
	private fun blast(level: ServerLevel, impact: BlockPos): List<BlockPos> {
		val result = ArrayList<BlockPos>()
		for (dx in BLAST_LOW..BLAST_HIGH) for (dy in BLAST_LOW..BLAST_HIGH) for (dz in BLAST_LOW..BLAST_HIGH) {
			val pos = impact.offset(dx, dy, dz)
			val state = level.getBlockState(pos)
			if (state.isAir || state.`is`(Blocks.BEDROCK) || MiningOreRules.mineableFamily(state.block, pos.z) == null) continue
			if (Direction.entries.any { level.getBlockState(pos.relative(it)).isAir }) result += pos
		}
		return result
	}

	private fun showTab(server: MinecraftServer) {
		val now = server.tickCount
		val text = if (now >= readyAtTick) "Available" else "${(readyAtTick - now + TICKS_PER_SECOND - 1) / TICKS_PER_SECOND}s"
		if (shown && text == shownText) return
		shownText = text
		shown = true
		val line = Component.literal(" §r§fPickobulus: §a$text")
		val entry = ClientboundPlayerInfoUpdatePacket.Entry(ENTRY_ID, GameProfile(ENTRY_ID, ENTRY_NAME), true, 0, GameType.SURVIVAL, line, false, 0, null)
		val packet = ClientboundPlayerInfoUpdatePacket(
			EnumSet.of(
				ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
				ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
				ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME,
			),
			emptyList(),
		)
		(packet as Any as PlayerInfoUpdatePacketAccessor).xclipsenSimSetEntries(listOf(entry))
		server.playerList.broadcastAll(packet)
	}

	private fun removeTab(server: MinecraftServer) {
		server.playerList.broadcastAll(ClientboundPlayerInfoRemovePacket(listOf(ENTRY_ID)))
		shown = false
		shownText = null
	}

	private const val TICKS_PER_SECOND = 20
	/** The use on the block and the use of the item of one right click arrive in the same tick or the next. */
	private const val SAME_CLICK_TICKS = 2
	/** The throw starts this far above the eye and reaches this far (PickobulusHelperFeature's raycast). */
	private const val THROW_HEIGHT = 0.53625
	private const val THROW_REACH = 20.0
	private const val BLAST_LOW = -3
	private const val BLAST_HIGH = 2
	private const val ENTRY_NAME = "!xsim-ability"
	private val ENTRY_ID: UUID = UUID.nameUUIDFromBytes("xclipsen-testmod-pickaxe-ability".toByteArray())
}
