package de.xclipsen.testmod

import net.minecraft.core.Holder
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ai.attributes.Attribute
import net.minecraft.world.entity.ai.attributes.Attributes
import java.util.UUID

/** Player helpers driven by [SimSettings]: auto kit, Cow Helmet auto-equip, god mode, the Hypixel Speed stat and talisman attributes. */
object SimPlayers {
	private const val HELMET_CHECK_INTERVAL = 10

	/** Hypixel Speed 100 ≙ the vanilla movement speed attribute 0.1. */
	private const val SPEED_PER_ATTRIBUTE = 1000.0

	/** Join flow: kit (when [SimSettings.AUTO_KIT] is on) and full mana. */
	fun onJoin(player: ServerPlayer) {
		if (SimSettings.AUTO_KIT.value) SkyblockItems.giveKit(player)
		AotvSimulation.setMana(player, SimSettings.MAX_MANA.value)
	}

	/** After a death the player respawns at the Galatea landing; re-kit them like a fresh join. */
	fun onRespawn(player: ServerPlayer, alive: Boolean) {
		if (!TestWorld.active || alive || !SimSettings.AUTO_KIT.value) return
		SkyblockItems.giveKit(player)
		AotvSimulation.setMana(player, SimSettings.MAX_MANA.value)
		TestWorld.LOGGER.info("[HideonleafSim] {} respawned; kit and mana restored", player.plainTextName)
	}

	fun tick(server: MinecraftServer) {
		if (!SimSettings.AUTO_HELMET.value || server.tickCount % HELMET_CHECK_INTERVAL != 0) return
		for (player in server.playerList.players) {
			if (player.isSpectator || SkyblockItems.hasCowHelmet(player)) continue
			SkyblockItems.setHelmet(player, true)
			TestWorld.LOGGER.info("[HideonleafSim] Cow Helmet auto-equipped on {}", player.plainTextName)
		}
	}

	/**
	 * Fabric `ALLOW_DAMAGE`: false cancels the damage. The sim moves its bullets itself and applies their hit (damage
	 * without knockback, levitation); a vanilla shulker-bullet hit would add 4 damage, knockback and 10 s levitation,
	 * which Hypixel does not have, so it is always cancelled.
	 */
	fun allowDamage(entity: Entity, source: DamageSource): Boolean {
		if (!TestWorld.active) return true
		if (source.directEntity?.let { HideonleafSimulation.BULLET_TAG in it.entityTags() } == true) return false
		return !(SimSettings.GOD_MODE.value && entity is ServerPlayer)
	}

	fun applySettings(server: MinecraftServer) {
		server.playerList.players.forEach(::applySpeed)
	}

	/** Per player: the tick the vanilla step height of a sneak ends. */
	private val stepBackAt = HashMap<UUID, Int>()
	private val jumpBoosted = HashSet<UUID>()

	/**
	 * The talisman attributes of [SimSettings] on every player, each tick (a change applies at once, as on Hypixel): step
	 * height ([SimSettings.STEP_HEIGHT], vanilla's while sneaking with [SimSettings.AUTOSTEP_SNEAK_OFF] and
	 * [SimSettings.AUTOSTEP_RETURN_DELAY] after it), gravity, jump strength, safe fall distance and the Jump Boost effect.
	 * The server syncs them to the client like Hypixel's. On the travel trips the food bar stays full: SkyBlock has no
	 * hunger, and an empty one ends every sprint after some minutes.
	 */
	fun tickAttributes(server: MinecraftServer) {
		if (!TestWorld.active) return
		val now = server.tickCount
		for (player in server.playerList.players) {
			val step = SimSettings.STEP_HEIGHT.value
			if (player.isShiftKeyDown) {
				val delay = SimSettings.AUTOSTEP_RETURN_DELAY.value
				stepBackAt[player.uuid] = now + if (delay > 0) delay + TravelSimulation.jitter(2) else 0
			}
			val sneakOff = SimSettings.AUTOSTEP_SNEAK_OFF.value && step > VANILLA_STEP_HEIGHT && now <= (stepBackAt[player.uuid] ?: -1)
			setBase(player, Attributes.STEP_HEIGHT, if (sneakOff) VANILLA_STEP_HEIGHT else step)
			setBase(player, Attributes.GRAVITY, SimSettings.GRAVITY.value)
			setBase(player, Attributes.JUMP_STRENGTH, SimSettings.JUMP_STRENGTH.value)
			setBase(player, Attributes.SAFE_FALL_DISTANCE, SimSettings.SAFE_FALL.value)
			tickJumpBoost(player)
			if (TestWorld.travels) player.foodData.foodLevel = FULL_FOOD
		}
	}

	fun reset() {
		stepBackAt.clear()
		jumpBoosted.clear()
	}

	private fun tickJumpBoost(player: ServerPlayer) {
		val level = SimSettings.JUMP_BOOST.value
		if (level == 0) {
			// Only what the setting gave: an effect by command stays.
			if (jumpBoosted.remove(player.uuid)) player.removeEffect(MobEffects.JUMP_BOOST)
		} else if (player.getEffect(MobEffects.JUMP_BOOST)?.amplifier != level - 1) {
			jumpBoosted += player.uuid
			player.removeEffect(MobEffects.JUMP_BOOST)
			player.addEffect(MobEffectInstance(MobEffects.JUMP_BOOST, MobEffectInstance.INFINITE_DURATION, level - 1, false, false))
		}
	}

	private fun setBase(player: ServerPlayer, attribute: Holder<Attribute>, value: Double) {
		val instance = player.getAttribute(attribute) ?: return
		if (instance.baseValue != value) instance.baseValue = value
	}

	private const val VANILLA_STEP_HEIGHT = 0.6
	private const val FULL_FOOD = 20

	fun applySpeed(player: ServerPlayer) {
		player.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue = SimSettings.SPEED.value / SPEED_PER_ATTRIBUTE
	}
}
