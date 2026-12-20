package de.xclipsen.testmod

import net.minecraft.core.Holder
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ai.attributes.Attribute
import net.minecraft.world.entity.ai.attributes.Attributes

/** Player helpers driven by [SimSettings]: auto kit, Cow Helmet auto-equip, god mode, the Hypixel Speed stat and talisman attributes. */
object SimPlayers {
	private const val HELMET_CHECK_INTERVAL = 10

	/** Hypixel Speed 100 ≙ the vanilla movement speed attribute 0.1. */
	private const val SPEED_PER_ATTRIBUTE = 1000.0

	/** Join flow: kit (when [SimSettings.AUTO_KIT] is on) and full mana. */
	fun onJoin(player: ServerPlayer) {
		if (SimSettings.AUTO_KIT.value) SkyblockItems.giveKit(player)
		AotvSimulation.setMana(player, AotvSimulation.MAX_MANA)
	}

	/** After a death the player respawns at the Galatea landing; re-kit them like a fresh join. */
	fun onRespawn(player: ServerPlayer, alive: Boolean) {
		if (!TestWorld.active || alive || !SimSettings.AUTO_KIT.value) return
		SkyblockItems.giveKit(player)
		AotvSimulation.setMana(player, AotvSimulation.MAX_MANA)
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

	/**
	 * The talisman attributes of [SimSettings] on every player, each tick (a change applies at once, as on Hypixel): step
	 * height ([SimSettings.STEP_HEIGHT], vanilla's while sneaking with [SimSettings.AUTOSTEP_SNEAK_OFF]), gravity and jump
	 * strength. The server syncs them to the client like Hypixel's.
	 */
	fun tickAttributes(server: MinecraftServer) {
		if (!TestWorld.active) return
		for (player in server.playerList.players) {
			val step = SimSettings.STEP_HEIGHT.value
			val sneakOff = SimSettings.AUTOSTEP_SNEAK_OFF.value && player.isShiftKeyDown && step > VANILLA_STEP_HEIGHT
			setBase(player, Attributes.STEP_HEIGHT, if (sneakOff) VANILLA_STEP_HEIGHT else step)
			setBase(player, Attributes.GRAVITY, SimSettings.GRAVITY.value)
			setBase(player, Attributes.JUMP_STRENGTH, SimSettings.JUMP_STRENGTH.value)
		}
	}

	private fun setBase(player: ServerPlayer, attribute: Holder<Attribute>, value: Double) {
		val instance = player.getAttribute(attribute) ?: return
		if (instance.baseValue != value) instance.baseValue = value
	}

	private const val VANILLA_STEP_HEIGHT = 0.6

	fun applySpeed(player: ServerPlayer) {
		player.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue = SimSettings.SPEED.value / SPEED_PER_ATTRIBUTE
	}
}
