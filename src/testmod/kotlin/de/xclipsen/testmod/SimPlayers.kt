package de.xclipsen.testmod

import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ai.attributes.Attributes
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Player helpers driven by [SimSettings]: auto kit, Cow Helmet auto-equip, god mode and the Hypixel Speed stat, and the
 * per-player counts the AutoTest scenarios read ([counters]).
 */
object SimPlayers {
	private const val HELMET_CHECK_INTERVAL = 10

	/** Hypixel Speed 100 ≙ the vanilla movement speed attribute 0.1. */
	private const val SPEED_PER_ATTRIBUTE = 1000.0

	/** A landing after falling at least this far counts as a fall (fall damage starts above 3 blocks). */
	private const val FALL_COUNT_DISTANCE = 4.0

	/** Step heights of [SimSettings.AUTOSTEP]: vanilla's and the talisman's full block. */
	private const val VANILLA_STEP_HEIGHT = 0.6
	private const val AUTOSTEP_HEIGHT = 1.0

	/** Server ticks after a sneak ends until the talisman's step height is back (the attribute's round trip on Hypixel). */
	const val AUTOSTEP_RESTORE_TICKS = 3

	/**
	 * Counts the client's AutoTest reads from its own thread, hence atomic: AOTV teleports the server performed
	 * ([AotvSimulation]) and falls ([FALL_COUNT_DISTANCE]). They only grow during a session.
	 */
	class Counters {
		val teleports = AtomicInteger()
		val falls = AtomicInteger()
	}

	private val counters = ConcurrentHashMap<UUID, Counters>()

	/** Server thread: the highest fall distance of each airborne player since they last stood or teleported. */
	private val airbornePeak = HashMap<UUID, Double>()

	/** Server thread: ticks each player has been unsneaked ([applyStepHeights]). */
	private val unsneakedTicks = HashMap<UUID, Int>()

	/** Any thread. */
	fun counters(playerId: UUID): Counters = counters.computeIfAbsent(playerId) { Counters() }

	/** Join flow: kit (when [SimSettings.AUTO_KIT] is on) and full mana. */
	fun onJoin(player: ServerPlayer) {
		if (SimSettings.AUTO_KIT.value) SkyblockItems.giveWorldKit(player)
		AotvSimulation.setMana(player, AotvSimulation.MAX_MANA)
	}

	/** After a death the player respawns at the world's landing; re-kit them like a fresh join. */
	fun onRespawn(player: ServerPlayer, alive: Boolean) {
		if (!TestWorld.active || alive || !SimSettings.AUTO_KIT.value) return
		SkyblockItems.giveWorldKit(player)
		AotvSimulation.setMana(player, AotvSimulation.MAX_MANA)
		TestWorld.LOGGER.info("[HideonleafSim] {} respawned; kit and mana restored", player.plainTextName)
	}

	fun tick(server: MinecraftServer) {
		trackFalls(server)
		applyStepHeights(server)
		if (!SimSettings.AUTO_HELMET.value || server.tickCount % HELMET_CHECK_INTERVAL != 0) return
		for (player in server.playerList.players) {
			if (player.isSpectator || SkyblockItems.hasCowHelmet(player)) continue
			SkyblockItems.setHelmet(player, true)
			TestWorld.LOGGER.info("[HideonleafSim] Cow Helmet auto-equipped on {}", player.plainTextName)
		}
	}

	/** An AOTV teleport the server performed for [player]. */
	fun countTeleport(player: ServerPlayer) {
		counters(player.uuid).teleports.incrementAndGet()
	}

	/** Any server-side teleport ends a fall without counting it (the fall distance is reset with it). */
	fun onTeleported(player: ServerPlayer) {
		airbornePeak.remove(player.uuid)
	}

	private fun trackFalls(server: MinecraftServer) {
		for (player in server.playerList.players) {
			if (player.isSpectator) continue
			val id = player.uuid
			if (!player.onGround()) {
				if (player.fallDistance > (airbornePeak[id] ?: 0.0)) airbornePeak[id] = player.fallDistance
				continue
			}
			val peak = airbornePeak.remove(id) ?: continue
			if (peak < FALL_COUNT_DISTANCE) continue
			counters(id).falls.incrementAndGet()
			// Galatea runs keep their log as it was; the hub world's runs report falls per travel leg.
			if (TestWorld.isHub) {
				TestWorld.LOGGER.info("[HubSim] {} fell {} blocks, landing at {}", player.plainTextName, "%.1f".format(peak), player.blockPosition().toShortString())
			}
		}
	}

	/**
	 * Fabric `ALLOW_DAMAGE`: false cancels the damage. The sim moves its bullets itself and applies their hit (damage
	 * without knockback, levitation); a vanilla shulker-bullet hit would add 4 damage, knockback and 10 s levitation,
	 * which Hypixel does not have, so it is always cancelled. The hub's ghouls follow [MobSimulation.allowDamage].
	 */
	fun allowDamage(entity: Entity, source: DamageSource): Boolean {
		if (!TestWorld.active) return true
		if (source.directEntity?.let { HideonleafSimulation.BULLET_TAG in it.entityTags() } == true) return false
		if (!MobSimulation.allowDamage(entity, source) || !SlayerSimulation.allowDamage(entity, source)) return false
		return !(SimSettings.GOD_MODE.value && entity is ServerPlayer)
	}

	fun applySettings(server: MinecraftServer) {
		server.playerList.players.forEach(::applySpeed)
	}

	fun applySpeed(player: ServerPlayer) {
		player.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue = SimSettings.SPEED.value / SPEED_PER_ATTRIBUTE
	}

	/**
	 * The Autostep Talisman ([SimSettings.AUTOSTEP]): the step height the server gives each player, synced to the client
	 * like Hypixel's. A sneak drops it at once; it comes back [AUTOSTEP_RESTORE_TICKS] after the sneak ends.
	 */
	private fun applyStepHeights(server: MinecraftServer) {
		for (player in server.playerList.players) {
			val attribute = player.getAttribute(Attributes.STEP_HEIGHT) ?: continue
			val id = player.uuid
			val unsneaked = if (player.isShiftKeyDown) 0 else (unsneakedTicks[id] ?: AUTOSTEP_RESTORE_TICKS) + 1
			unsneakedTicks[id] = unsneaked
			val wanted = if (SimSettings.AUTOSTEP.value && unsneaked >= AUTOSTEP_RESTORE_TICKS) AUTOSTEP_HEIGHT else VANILLA_STEP_HEIGHT
			if (attribute.baseValue != wanted) attribute.baseValue = wanted
		}
	}

	fun reset() {
		counters.clear()
		airbornePeak.clear()
		unsneakedTicks.clear()
	}
}
