package de.xclipsen.testmod

import net.minecraft.core.Holder
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.effect.MobEffect
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ai.attributes.Attributes

/** Player helpers driven by [SimSettings]: auto kit, Cow Helmet auto-equip, god mode, the Hypixel Speed stat and the tree effects. */
object SimPlayers {
	private const val HELMET_CHECK_INTERVAL = 10

	/** Hypixel Speed 100 ≙ the vanilla movement speed attribute 0.1. */
	private const val SPEED_PER_ATTRIBUTE = 1000.0

	/** Hypixel: Mining Fatigue 255 and Haste 0, infinite and hidden, so trees only break through the sim. */
	private const val MINING_FATIGUE_AMPLIFIER = 255

	/** Join flow: kit (when [SimSettings.AUTO_KIT] is on), the settings star, full mana, speed and effects. */
	fun onJoin(player: ServerPlayer) {
		if (SimSettings.AUTO_KIT.value) SkyblockItems.giveKit(player)
		SkyblockItems.ensureSimMenuStar(player)
		AotvSimulation.setMana(player, AotvSimulation.MAX_MANA)
		applySpeed(player)
		applyTreeEffects(player)
		applyTestHelpers(player)
	}

	/** After a death the player respawns at the Galatea landing; re-kit them like a fresh join. */
	fun onRespawn(player: ServerPlayer, alive: Boolean) {
		if (!TestWorld.active) return
		// A death makes a new player entity (vanilla speed, no effects, no abilities); restore them regardless of the kit setting.
		applySpeed(player)
		applyTreeEffects(player)
		applyTestHelpers(player)
		SkyblockItems.ensureSimMenuStar(player)
		if (alive || !SimSettings.AUTO_KIT.value) return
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
		server.playerList.players.forEach {
			applySpeed(it)
			applyTreeEffects(it)
			applyTestHelpers(it)
		}
	}

	/** [SimSettings.JUMP_BOOST], [SimSettings.NIGHT_VISION] and [SimSettings.FLIGHT]; only infinite (sim) effects are removed. */
	fun applyTestHelpers(player: ServerPlayer) {
		setInfiniteEffect(player, MobEffects.JUMP_BOOST, SimSettings.JUMP_BOOST.value - 1)
		setInfiniteEffect(player, MobEffects.NIGHT_VISION, if (SimSettings.NIGHT_VISION.value) 0 else -1)
		val abilities = player.abilities
		val mayFly = SimSettings.FLIGHT.value || player.isCreative || player.isSpectator
		if (abilities.mayfly == mayFly) return
		abilities.mayfly = mayFly
		if (!mayFly) abilities.flying = false
		player.onUpdateAbilities()
	}

	/** Hidden infinite [effect] with [amplifier]; a negative amplifier removes an infinite one. */
	private fun setInfiniteEffect(player: ServerPlayer, effect: Holder<MobEffect>, amplifier: Int) {
		val current = player.getEffect(effect)
		if (amplifier < 0) {
			if (current?.isInfiniteDuration == true) player.removeEffect(effect)
			return
		}
		if (current?.isInfiniteDuration == true && current.amplifier == amplifier) return
		player.addEffect(MobEffectInstance(effect, MobEffectInstance.INFINITE_DURATION, amplifier, false, false, false))
	}

	/** Adds the tree effects with [SimSettings.TREE_MINING_FATIGUE], otherwise removes only infinite ones (the sim's). */
	fun applyTreeEffects(player: ServerPlayer) {
		if (SimSettings.TREE_MINING_FATIGUE.value) {
			val infinite = MobEffectInstance.INFINITE_DURATION
			player.addEffect(MobEffectInstance(MobEffects.MINING_FATIGUE, infinite, MINING_FATIGUE_AMPLIFIER, false, false, false))
			player.addEffect(MobEffectInstance(MobEffects.HASTE, infinite, 0, false, false, false))
			return
		}
		for (effect in listOf(MobEffects.MINING_FATIGUE, MobEffects.HASTE)) {
			if (player.getEffect(effect)?.isInfiniteDuration == true) player.removeEffect(effect)
		}
	}

	fun applySpeed(player: ServerPlayer) {
		player.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue = SimSettings.SPEED.value / SPEED_PER_ATTRIBUTE
	}
}
