package de.xclipsen.testmod

import com.mojang.authlib.GameProfile
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.MiningSearchCore
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.testmod.mixin.PlayerInfoUpdatePacketAccessor
import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LevelEvent
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import java.util.EnumSet
import java.util.Locale
import java.util.UUID
import kotlin.random.Random

/**
 * Server side of the fake Dwarven Mines (the `dwarven_test` world): Hypixel-style mining. The client has permanent
 * Mining Fatigue and never breaks a block itself; the server follows each player's dig actions (start, abort, stop,
 * delayed by [InputLatency]), shows the crack progress and breaks the block after `HypixelOres.miningTicks` ticks at the
 * configured Mining Speed ([MiningDig] holds the per-player state and the high-ping rules). A mined ore becomes bedrock,
 * Glacite and gemstones air ([MiningOreRules.leftover]), and regenerates later (mined Mithril sometimes turns into Titanium
 * at once instead), Mining Spread takes neighbours, and the Mithril Gourmand and the mineshaft portal send their chat
 * lines. Server thread only; every entry point is a no-op in other worlds.
 */
object MiningSimulation {
	private val LOGGER = TestWorld.LOGGER

	/** Hypixel-like server name for the location override. */
	const val SERVER_NAME = "mini77D"

	/** Hypixel gives no fatigue icon; the amplifier makes the client's own progress negligible (×0.00081). */
	private const val FATIGUE_AMPLIFIER = 3
	private const val FATIGUE_CHECK_INTERVAL = 20
	private const val LOCATION_INTERVAL = 10
	private const val MAX_COLD = 100.0
	private const val TICKS_PER_MINUTE = 1200.0
	/** Hypixel's Dwarven Base Camp warp point (smooth stone floor at y 127 in the Bobby copy). */
	private val CAMP_WARP_POINT = net.minecraft.world.phys.Vec3(0.5, 128.0, 200.5)
	private const val TAB_INTERVAL = 20

	/** Crack ids of the server's dig display: never a real entity id, so the digging player sees them too. */
	private const val DESTRUCTION_ID_BASE = -1_000_000

	/** Neighbour and particle updates only: no shape updates, so the cached terrain never changes around a break. */
	private const val SET_FLAGS = Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE

	private val TAB_SPEED_ID: UUID = UUID.nameUUIDFromBytes("xclipsen-testmod-mining-speed".toByteArray())
	private const val TAB_SPEED_NAME = "!xsim-speed"

	private class Digger(val dig: MiningDig = MiningDig()) {
		/** The block the crack display is on, and its stage (-1 = none). */
		var shownPos: Long? = null
		var shownStage = -1
	}

	/** A mined-out block a player stands in is looked at again this much later. */
	internal const val OCCUPIED_RETRY_TICKS = 20

	/** What a mined block comes back as. */
	private class PendingOre(val state: BlockState, val brokenAt: Int)

	/** The vein line counts the Mithril spots this far around the player on each axis (reach plus a little). */
	private const val VEIN_RADIUS = 5

	private val diggers = HashMap<UUID, Digger>()
	private val regen = MiningRegen<PendingOre>()

	/** Mined Mithril that turned into Titanium: it returns to this Mithril when the Titanium is mined. */
	private val titaniumOrigins = HashMap<Long, BlockState>()
	private val gourmand = MithrilGourmand()
	val stats = MiningStats()
	private var random = Random(TestWorld.SEED)
	private var lastLocation: LocationBridge.Location? = null
	/** The first player's Cold ([SimSettings.COLD_PER_MINUTE]); a camp warp or the Base Camp resets it. */
	private var cold = 0.0
	private var lastTabSpeed = -1

	val active: Boolean get() = TestWorld.isDwarven

	// ── Lifecycle ───────────────────────────────────────────────────────

	fun onServerStarted(server: MinecraftServer) {
		if (!active) return
		random = Random(TestWorld.SEED)
		stats.reset(server.tickCount)
		applySettings(server)
		LOGGER.info("[MiningSim] Dwarven Mines mining active: {}", settingsLine())
	}

	/** Before the world saves: every mined ore comes back, so neither the world nor the run template keeps holes. */
	fun onServerStopping(server: MinecraftServer) {
		if (!active) return
		SimPortal.close()
		val restored = restoreAll(server.overworld())
		LOGGER.info("[MiningSim] Restored {} mined ores before the world saves", restored)
	}

	fun onServerStopped() {
		diggers.clear()
		regen.drainAll()
		titaniumOrigins.clear()
		gourmand.reset()
		SimCommissions.reset()
		lastLocation = null
		cold = 0.0
		lastTabSpeed = -1
		MiningBridge.active = false
	}

	fun onPlayerJoin(player: ServerPlayer) {
		if (!active) return
		SimPlayers.onJoin(player)
		applyFatigue(player)
		AotvSimulation.teleport(player, TestWorld.landing)
		lastLocation = null
		lastTabSpeed = -1
		LOGGER.info("[MiningSim] {} joined the Dwarven Mines on {}", player.plainTextName, SERVER_NAME)
	}

	fun onPlayerLeave(player: ServerPlayer) {
		diggers.remove(player.uuid)
	}

	/** Pushes the settings to the client (pingless prediction) and the tab list. */
	fun applySettings(server: MinecraftServer) {
		if (!active) return
		MiningBridge.miningSpeed = SimSettings.MINING_SPEED.value
		MiningBridge.pingless = SimSettings.PINGLESS.value
		MiningBridge.active = true
		lastTabSpeed = -1
		lastLocation = null
	}

	fun tick(server: MinecraftServer) {
		if (!active) return
		val level = server.overworld()
		val now = server.tickCount
		// Delayed dig actions act like packets: before this tick's digging.
		InputLatency.tick(server)
		AotvSimulation.tick(server)
		gourmand.tick(now).forEach { broadcast(server, gourmandLine(it)) }
		regenerate(level, now)
		var counted = false
		for (player in server.playerList.players) {
			if (player.level() !== level) continue
			if (now % FATIGUE_CHECK_INTERVAL == 0) applyFatigue(player)
			val digger = diggers.getOrPut(player.uuid) { Digger() }
			val dig = digger.dig
			val target = dig.target
			val required = target?.let { requiredTicks(player, level, BlockPos.of(it)) }
			if (dig.tick(required)) {
				breakTarget(server, level, player, digger, BlockPos.of(target!!), required!!, now)
			} else {
				showCracks(level, player, digger, target, required)
			}
			// The statistics follow one player: the first one (the bot).
			if (!counted) {
				stats.tick(dig.use(required))
				counted = true
			}
		}
		server.playerList.players.firstOrNull()?.let { player ->
			tickCold(server, player)
			if (now % LOCATION_INTERVAL == 0) publishLocation(player)
			if (now % TAB_INTERVAL == 0) sendTabLines(server, player)
		}
		SimCommissions.tick(server, now, TAB_INTERVAL)
		SimPortal.tick(now)
	}

	// ── Dig actions (from the mixin, server thread) ─────────────────────

	/** True when the sim took the action and vanilla must not handle it. */
	fun onBlockBreakAction(player: ServerPlayer, pos: BlockPos, action: ServerboundPlayerActionPacket.Action): Boolean {
		if (!active || player.isSpectator || player.abilities.instabuild) return false
		val key = pos.asLong()
		when (action) {
			ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK ->
				InputLatency.submit(player, "dig start", trace = false) { target, _ -> onStart(target, key) }
			ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK ->
				InputLatency.submit(player, "dig abort", trace = false) { target, _ -> onAbort(target, key) }
			// Only sent when the client thinks it broke the block itself; it never does with the fatigue.
			ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK ->
				InputLatency.submit(player, "dig stop", trace = false) { target, _ ->
					onAbort(target, key)
					target.connection.send(ClientboundBlockUpdatePacket(target.level(), pos))
				}
			else -> return false
		}
		return true
	}

	private fun onStart(player: ServerPlayer, key: Long) {
		val server = player.level().server
		val level = server.overworld()
		if (player.level() !== level) return
		val now = server.tickCount
		val digger = diggers.getOrPut(player.uuid) { Digger() }
		digger.dig.start(key, now, rules())
		if (!SimSettings.PINGLESS.value) return
		// Pingless: a block that breaks at once breaks as the start arrives (the client already removed it).
		val pos = BlockPos.of(key)
		val required = requiredTicks(player, level, pos)
		if (required != null && digger.dig.breaksOnStart(required) && digger.dig.tick(required)) {
			breakTarget(server, level, player, digger, pos, required, now)
		} else {
			// The client may have predicted a break the server does not agree with.
			player.connection.send(ClientboundBlockUpdatePacket(level, pos))
		}
	}

	private fun onAbort(player: ServerPlayer, key: Long) {
		val server = player.level().server
		val digger = diggers[player.uuid] ?: return
		digger.dig.abort(key, server.tickCount, rules())
		if (digger.dig.target == null) clearCracks(server.overworld(), player, digger)
	}

	// ── Breaking ────────────────────────────────────────────────────────

	/** Ticks the player needs for [pos] right now, or null when it cannot be mined (no ore, mined out, reach, tool). */
	private fun requiredTicks(player: ServerPlayer, level: ServerLevel, pos: BlockPos): Int? {
		if (!player.isWithinBlockInteractionRange(pos, 1.0)) return null
		val block = level.getBlockState(pos).block
		return MiningOreRules.miningTicks(block, pos.z, HypixelOres.toolBreakingPower(player.mainHandItem), SimSettings.MINING_SPEED.value)
	}

	private fun breakTarget(server: MinecraftServer, level: ServerLevel, player: ServerPlayer, digger: Digger, pos: BlockPos, required: Int, now: Int) {
		val dig = digger.dig
		val state = level.getBlockState(pos)
		val family = MiningOreRules.mineableFamily(state.block, pos.z) ?: return
		val observed = dig.elapsed
		val carried = dig.carried
		val resumed = dig.resumed
		clearCracks(level, player, digger)
		breakBlock(server, level, player, pos, state, family, MiningStats.Source.MINED, now)
		stats.onSample(MiningStats.BreakSample(family, required, observed, carried, resumed))
		val spread = spreadBlocks(level, player, pos, family, now)
		if (SimSettings.MINING_TRACE.value) {
			LOGGER.info(
				"[MiningSim] BREAK {} {} at {} required={}t observed={}t carried={} resumed={} spread={}",
				family, blockName(state), pos.toShortString(), required, observed, carried, resumed, spread,
			)
		}
	}

	/**
	 * Breaks one ore: particles and sound, then Titanium at once (Titanium Insanium, mined Mithril only) or its leftover
	 * (bedrock or air) and its regeneration (mined Titanium that was Mithril comes back as that Mithril), statistics and the
	 * event drops.
	 */
	private fun breakBlock(server: MinecraftServer, level: ServerLevel, player: ServerPlayer, pos: BlockPos, state: BlockState, family: String, source: MiningStats.Source, now: Int) {
		val key = pos.asLong()
		level.levelEvent(null, LevelEvent.PARTICLES_DESTROY_BLOCK, pos, Block.getId(state))
		val base = titaniumOrigins.remove(key) ?: state
		if (family == MiningOreRules.MITHRIL && random.nextDouble() < SimSettings.TITANIUM_CHANCE.value) {
			titaniumOrigins[key] = base
			level.setBlock(pos, Blocks.POLISHED_DIORITE.defaultBlockState(), SET_FLAGS)
			stats.onTitaniumSpawn()
			if (SimSettings.MINING_TRACE.value) LOGGER.info("[MiningSim] TITANIUM at {} from {}", pos.toShortString(), blockName(base))
		} else {
			level.setBlock(pos, MiningOreRules.leftover(family).defaultBlockState(), SET_FLAGS)
			regen.schedule(key, now + regenDelay(family), PendingOre(base, now))
		}
		diggers.values.forEach { it.dig.onBroken(key) }
		stats.onBreak(family, MiningOreRules.mithrilTier(state.block), source)
		SimCommissions.onBreak(server, family, pos)
		val tasty = source != MiningStats.Source.PICKOBULUS || SimSettings.PICKOBULUS_TASTY.value
		if (family == MiningOreRules.MITHRIL && gourmand.active && tasty && random.nextDouble() < SimSettings.TASTY_MITHRIL_CHANCE.value) {
			giveTastyMithril(player)
		}
		if (MiningOreRules.isGlacite(pos.z) && SimSettings.PORTAL_CHANCE.value > 0.0 && random.nextDouble() < SimSettings.PORTAL_CHANCE.value) {
			sendPortalLine(server, player)
		}
	}

	/** Ticks until a mined block of [family] grows back. */
	internal fun regenDelay(family: String): Int = when (MiningOreRules.regrowth(family)) {
		MiningOreRules.Regrowth.MITHRIL -> SimSettings.ORE_REGEN_DELAY.value
		MiningOreRules.Regrowth.UMBER_TUNGSTEN -> SimSettings.UMBER_TUNGSTEN_REGEN_DELAY.value
		MiningOreRules.Regrowth.GLACITE_GEMS -> SimSettings.GLACITE_REGEN_DELAY.value
	}

	/** A player stands in the mined-out [pos] (Glacite and gemstones leave air): the ore must not grow back into them. */
	internal fun isOccupied(level: ServerLevel, pos: BlockPos): Boolean {
		val box = AABB(pos)
		return level.players().any { !it.isSpectator && it.boundingBox.intersects(box) }
	}

	/**
	 * Mining Spread, for gemstones Gemstone Spread: same-family neighbours by the rule the mod learned ([MiningSpreadRule]);
	 * returns how many it took.
	 */
	private fun spreadBlocks(level: ServerLevel, player: ServerPlayer, mined: BlockPos, family: String, now: Int): Int {
		val stat = if (HypixelOres.isGemstone(family)) SimSettings.GEMSTONE_SPREAD.value else SimSettings.MINING_SPREAD.value.toDouble()
		val count = MiningSpreadRule.extraBlocks(stat, random)
		if (count == 0) return 0
		val server = level.server
		val playerY = player.y
		val offsets = MiningSpreadRule.pick(count, MiningSpreadFeature.MAX_SPREAD_RING, random) { dx, dy, dz ->
			val pos = mined.offset(dx, dy, dz)
			MiningSearchCore.isEligible(dy, mined.y, playerY) &&
				MiningOreRules.mineableFamily(level.getBlockState(pos).block, pos.z) == family &&
				touchesAir(level, pos)
		}
		for (offset in offsets) {
			val pos = mined.offset(offset[0], offset[1], offset[2])
			breakBlock(server, level, player, pos, level.getBlockState(pos), family, MiningStats.Source.SPREAD, now)
		}
		return offsets.size
	}

	/** A block [player]'s Pickobulus breaks ([SimPickobulus]): like a mined one, counted apart; its family, or null when it does not break. */
	fun breakByPickobulus(server: MinecraftServer, player: ServerPlayer, pos: BlockPos): String? {
		val level = server.overworld()
		val state = level.getBlockState(pos)
		val family = MiningOreRules.mineableFamily(state.block, pos.z) ?: return null
		breakBlock(server, level, player, pos, state, family, MiningStats.Source.PICKOBULUS, server.tickCount)
		return family
	}

	private fun touchesAir(level: ServerLevel, pos: BlockPos): Boolean =
		Direction.entries.any { level.getBlockState(pos.relative(it)).isAir }

	private fun regenerate(level: ServerLevel, now: Int) {
		for ((key, pending) in regen.due(now)) {
			val pos = BlockPos.of(key)
			if (!MiningOreRules.isMinedOut(level.getBlockState(pos).block, pending.state.block, pos.z)) {
				titaniumOrigins.remove(key)
				continue
			}
			if (isOccupied(level, pos)) {
				regen.schedule(key, now + OCCUPIED_RETRY_TICKS, pending)
				continue
			}
			level.setBlock(pos, pending.state, SET_FLAGS)
			diggers.values.forEach { it.dig.forget(key) }
			stats.onRegen()
			if (SimSettings.MINING_TRACE.value) {
				LOGGER.info("[MiningSim] REGEN {} at {} after={}t", blockName(pending.state), pos.toShortString(), now - pending.brokenAt)
			}
		}
	}

	/**
	 * Puts every waiting ore back now, and every Titanium that came back in place of Mithril back to its Mithril, so the
	 * cached terrain never drifts; returns how many blocks changed.
	 */
	fun restoreAll(level: ServerLevel): Int {
		var restored = 0
		for ((key, pending) in regen.drainAll()) {
			val pos = BlockPos.of(key)
			if (!MiningOreRules.isMinedOut(level.getBlockState(pos).block, pending.state.block, pos.z)) continue
			level.setBlock(pos, titaniumOrigins.remove(key) ?: pending.state, SET_FLAGS)
			restored++
		}
		for ((key, mithril) in titaniumOrigins) {
			val pos = BlockPos.of(key)
			if (!level.getBlockState(pos).`is`(Blocks.POLISHED_DIORITE)) continue
			level.setBlock(pos, mithril, SET_FLAGS)
			restored++
		}
		titaniumOrigins.clear()
		return restored
	}

	// ── Display ─────────────────────────────────────────────────────────

	private fun showCracks(level: ServerLevel, player: ServerPlayer, digger: Digger, target: Long?, required: Int?) {
		if (target == null || required == null) {
			clearCracks(level, player, digger)
			return
		}
		if (digger.shownPos != null && digger.shownPos != target) clearCracks(level, player, digger)
		val stage = (digger.dig.progress * 10 / required).coerceIn(0, 9)
		if (digger.shownPos == target && digger.shownStage == stage) return
		digger.shownPos = target
		digger.shownStage = stage
		sendCracks(level, player, BlockPos.of(target), stage)
	}

	private fun clearCracks(level: ServerLevel, player: ServerPlayer, digger: Digger) {
		val shown = digger.shownPos ?: return
		sendCracks(level, player, BlockPos.of(shown), -1)
		digger.shownPos = null
		digger.shownStage = -1
	}

	private fun sendCracks(level: ServerLevel, player: ServerPlayer, pos: BlockPos, stage: Int) {
		val packet = ClientboundBlockDestructionPacket(DESTRUCTION_ID_BASE - player.id, pos, stage)
		level.players().forEach { it.connection.send(packet) }
	}

	/** Location override: Dwarven Mines, the tab area, the sidebar zone of the player's position and the Cold. */
	private fun publishLocation(player: ServerPlayer) {
		val z = player.blockPosition().z
		val location = LocationBridge.Location(
			LocationBridge.Island.DWARVEN_MINES,
			SERVER_NAME,
			MiningOreRules.areaAt(z, SimSettings.GLACITE_AREA_IN_TAB.value),
			MiningOreRules.zoneAt(z),
			cold.toInt(),
		)
		if (location == lastLocation) return
		val logged = location.copy(cold = 0) != lastLocation?.copy(cold = 0) || location.cold / 10 != (lastLocation?.cold ?: 0) / 10
		lastLocation = location
		LocationBridge.publish(location)
		if (logged) LOGGER.info("[MiningSim] Location -> area '{}', zone '{}', cold {}", location.area, location.zone, location.cold)
	}

	/**
	 * Hypixel's Cold, sped up by [SimSettings.COLD_PER_MINUTE]: it rises in the Glacite Tunnels, the Base Camp's campfire
	 * resets it, and at 100 the player freezes to death and lands at the camp warp point.
	 */
	private fun tickCold(server: MinecraftServer, player: ServerPlayer) {
		val rate = SimSettings.COLD_PER_MINUTE.value
		if (rate <= 0.0) {
			cold = 0.0
			return
		}
		val z = player.blockPosition().z
		when {
			MiningOreRules.zoneAt(z) == MiningOreRules.ZONE_BASE_CAMP && cold > 0.0 -> {
				cold = 0.0
				player.sendSystemMessage(Component.literal("§6The warmth of the campfire reduced your §r§b❄ Cold §r§6to §r§a0§r§6!"))
				LOGGER.info("[MiningSim] COLD reset at the Base Camp")
			}
			MiningOreRules.isGlacite(z) -> cold = minOf(MAX_COLD, cold + rate / TICKS_PER_MINUTE)
		}
		if (cold < MAX_COLD) return
		cold = 0.0
		player.sendSystemMessage(Component.literal("§c ☠ §r§7You froze to death§r§7."))
		AotvSimulation.teleport(player, CAMP_WARP_POINT)
		LOGGER.info("[MiningSim] COLD froze {} to death: back at the Base Camp", player.plainTextName)
	}

	/** `/warp camp`: "Warping..." and the Base Camp's warp point, as on Hypixel; the camp's campfire resets the Cold. */
	fun warpCamp(player: ServerPlayer) {
		player.sendSystemMessage(Component.literal("§7Warping..."))
		AotvSimulation.teleport(player, CAMP_WARP_POINT)
		LOGGER.info("[MiningSim] WARP {} to the Base Camp (cold {})", player.plainTextName, cold.toInt())
	}

	/**
	 * The tab list: a " Mining Speed: ⸕N" line as Hypixel's stats widget shows it (MiningSpeedTracker reads it), and the
	 * player's own latency, set to the simulated round trip ([InputLatency]; the integrated server reports 0).
	 */
	private fun sendTabLines(server: MinecraftServer, player: ServerPlayer) {
		val speed = SimSettings.MINING_SPEED.value
		if (speed != lastTabSpeed) {
			lastTabSpeed = speed
			val text = Component.literal(" Mining Speed: ").append(Component.literal("⸕" + String.format(Locale.ROOT, "%,d", speed)).withStyle(ChatFormatting.GOLD))
			val entry = ClientboundPlayerInfoUpdatePacket.Entry(
				TAB_SPEED_ID, GameProfile(TAB_SPEED_ID, TAB_SPEED_NAME), true, 0, GameType.SURVIVAL, text, false, 0, null,
			)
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
		// Vanilla refreshes every latency each 30 s; this one is resent every second so it stays.
		val latency = (SimSettings.INPUT_LATENCY.value * 2 + SimSettings.INPUT_JITTER.value) * 25
		val entry = ClientboundPlayerInfoUpdatePacket.Entry(
			player.uuid, player.gameProfile, true, latency, player.gameMode(), player.tabListDisplayName, true, player.tabListOrder, null,
		)
		val packet = ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY), emptyList())
		(packet as Any as PlayerInfoUpdatePacketAccessor).xclipsenSimSetEntries(listOf(entry))
		player.connection.send(packet)
	}

	fun removeTabLines(server: MinecraftServer) {
		server.playerList.broadcastAll(ClientboundPlayerInfoRemovePacket(listOf(TAB_SPEED_ID)))
		lastTabSpeed = -1
		SimCommissions.removeTabLines(server)
	}

	private fun applyFatigue(player: ServerPlayer) {
		if (player.abilities.instabuild) return
		val current = player.getEffect(MobEffects.MINING_FATIGUE)
		if (current != null && current.amplifier == FATIGUE_AMPLIFIER && current.isInfiniteDuration) return
		player.addEffect(MobEffectInstance(MobEffects.MINING_FATIGUE, MobEffectInstance.INFINITE_DURATION, FATIGUE_AMPLIFIER, false, false, false))
	}

	// ── Events ──────────────────────────────────────────────────────────

	fun startGourmand(server: MinecraftServer): String {
		gourmand.start(server.tickCount, SimSettings.GOURMAND_DURATION.value)
		gourmand.tick(server.tickCount).forEach { broadcast(server, gourmandLine(it)) }
		LOGGER.info("[MiningSim] Mithril Gourmand started for {} ticks", SimSettings.GOURMAND_DURATION.value)
		return "§aMithril Gourmand started for ${SimSettings.GOURMAND_DURATION.value / 20} s."
	}

	fun endGourmand(server: MinecraftServer): String {
		if (!gourmand.active) return "§7No Mithril Gourmand is running."
		gourmand.end()
		gourmand.tick(server.tickCount).forEach { broadcast(server, gourmandLine(it)) }
		LOGGER.info("[MiningSim] Mithril Gourmand ended by command")
		return "§aMithril Gourmand ended."
	}

	fun sendPortalLine(server: MinecraftServer, player: ServerPlayer) {
		stats.onPortal()
		val line = Component.literal("§5§lWOW! §r§aYou found a §bGlacite Mineshaft §aportal!")
		player.sendSystemMessage(line)
		LOGGER.info("[MiningSim] CHAT {}", line.string)
		SimPortal.open(server, player)
	}

	/** Hypixel centres event headlines with spaces; the exact colours are a guess. */
	private fun gourmandLine(line: MithrilGourmand.Line): Component = when (line) {
		MithrilGourmand.Line.STARTED, MithrilGourmand.Line.ENDED -> Component.literal("                       §6§l${line.text}")
		MithrilGourmand.Line.LEAVING -> Component.literal("§e${line.text}")
	}

	private fun giveTastyMithril(player: ServerPlayer) {
		stats.onTastyMithril()
		if (!player.inventory.add(SkyblockItems.tastyMithril())) {
			player.sendSystemMessage(Component.literal("§cYour inventory is full!"))
		}
	}

	private fun broadcast(server: MinecraftServer, line: Component) {
		server.playerList.broadcastSystemMessage(line, false)
		LOGGER.info("[MiningSim] CHAT {}", line.string.trim())
	}

	// ── Status ──────────────────────────────────────────────────────────

	fun logSummary(server: MinecraftServer, reason: String) {
		LOGGER.info("[MiningSim] RUN summary ({})", reason)
		stats.summaryLines().forEach { LOGGER.info("[MiningSim] RUN {}", it) }
		server.playerList.players.firstOrNull()?.let { LOGGER.info("[MiningSim] RUN {}", veinLine(server.overworld(), it)) }
	}

	fun resetStats(server: MinecraftServer) {
		stats.reset(server.tickCount)
		LOGGER.info("[MiningSim] Statistics reset")
		server.playerList.players.firstOrNull()?.let { LOGGER.info("[MiningSim] START {}", veinLine(server.overworld(), it)) }
	}

	/**
	 * The Mithril spots within [VEIN_RADIUS] of [player] now: standing Mithril, Mithril regrowing (mined out), Titanium that
	 * took a Mithril spot (Titanium Insanium) and other Titanium, with the share of the Mithril spots Titanium holds.
	 */
	private fun veinLine(level: ServerLevel, player: ServerPlayer): String {
		var mithril = 0
		var regrowing = 0
		var fromMithril = 0
		var natural = 0
		val center = player.blockPosition()
		for (pos in BlockPos.betweenClosed(center.offset(-VEIN_RADIUS, -VEIN_RADIUS, -VEIN_RADIUS), center.offset(VEIN_RADIUS, VEIN_RADIUS, VEIN_RADIUS))) {
			val key = pos.asLong()
			val state = level.getBlockState(pos)
			val pending = regen.pendingState(key)?.state?.block
			if (pending != null && MiningOreRules.isMinedOut(state.block, pending, pos.z)) {
				if (MiningOreRules.mineableFamily(pending, pos.z) == MiningOreRules.MITHRIL) regrowing++
				continue
			}
			when (MiningOreRules.mineableFamily(state.block, pos.z)) {
				MiningOreRules.MITHRIL -> mithril++
				MiningOreRules.TITANIUM -> if (key in titaniumOrigins) fromMithril++ else natural++
			}
		}
		val spots = mithril + regrowing + fromMithril
		val share = if (spots == 0) 0.0 else fromMithril * 100.0 / spots
		return String.format(
			java.util.Locale.ROOT, "vein r=%d at %s: mithril=%d regrowing=%d titaniumFromMithril=%d titaniumOther=%d titaniumShare=%.1f%%",
			VEIN_RADIUS, center.toShortString(), mithril, regrowing, fromMithril, natural, share,
		)
	}

	fun statusLines(server: MinecraftServer, player: ServerPlayer?): List<String> {
		val lines = ArrayList<String>()
		lines += "§6Mining sim §7on §f$SERVER_NAME§7: ${settingsLine()}"
		lines += "§7Waiting ores ${regen.size}, Gourmand ${if (gourmand.active) "§a${gourmand.ticksLeft(server.tickCount) / 20} s left" else "§7off"}§7, delayed inputs ${InputLatency.pendingCount()}"
		val dig = player?.let { diggers[it.uuid]?.dig }
		if (player != null && dig != null) {
			val target = dig.target?.let { BlockPos.of(it) }
			val required = target?.let { requiredTicks(player, player.level(), it) }
			lines += "§7Dig: ${target?.toShortString() ?: "none"} progress ${dig.progress}${required?.let { "/$it" } ?: ""}, carried ${dig.carried}, resumed ${dig.resumed}"
		}
		lines += "§7Zone here: '${player?.let { MiningOreRules.zoneAt(it.blockPosition().z) } ?: ""}'"
		stats.summaryLines().forEach { lines += "§8$it" }
		return lines
	}

	private fun settingsLine(): String =
		"speed=${SimSettings.MINING_SPEED.value} " +
			"regen=${SimSettings.ORE_REGEN_DELAY.value}/${SimSettings.UMBER_TUNGSTEN_REGEN_DELAY.value}/${SimSettings.GLACITE_REGEN_DELAY.value}t " +
			"titanium=${SimSettings.TITANIUM_CHANCE.value} spread=${SimSettings.MINING_SPREAD.value} gemstoneSpread=${SimSettings.GEMSTONE_SPREAD.value} keepProgress=${SimSettings.KEEP_PROGRESS.value} " +
			"carryOver=${SimSettings.CARRY_OVER.value}(cap ${SimSettings.CARRY_OVER_CAP.value}) pingless=${SimSettings.PINGLESS.value} " +
			"latency=${SimSettings.INPUT_LATENCY.value}+${SimSettings.INPUT_JITTER.value}t"

	private fun rules() = MiningDig.Rules(SimSettings.KEEP_PROGRESS.value, SimSettings.CARRY_OVER.value, SimSettings.CARRY_OVER_CAP.value)

	private fun blockName(state: BlockState): String = BuiltInRegistries.BLOCK.getKey(state.block).path
}
