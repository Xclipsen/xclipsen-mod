package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.ShulkerTracerRenderer
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.entity.projectile.ShulkerBullet

/**
 * The Hideonleaf's own damage for the bot's [BotFailsafe]: a new hit is the shulker's when its source entity is a
 * shulker or bullet, a bullet was within [BULLET_RADIUS] in the last [GRACE_TICKS] ticks, or levitation just started
 * (Hypixel and the sim send bullet hits as generic damage).
 */
internal object HideonleafShulkerDamage : BotFailsafe.ExpectedDamage {
	override val label = "the Hideonleaf"

	private var bulletNearTick = Long.MIN_VALUE / 2
	private var levitationTick = Long.MIN_VALUE / 2
	private var hadLevitation = false

	override fun reset(player: LocalPlayer) {
		hadLevitation = player.hasEffect(MobEffects.LEVITATION)
	}

	override fun observe(player: LocalPlayer, tick: Long) {
		val center = player.boundingBox.center
		for (bullet in ShulkerTracerRenderer.bullets()) {
			if (!bullet.isRemoved && bullet.boundingBox.center.distanceTo(center) <= BULLET_RADIUS) {
				bulletNearTick = tick
				break
			}
		}
		val levitating = player.hasEffect(MobEffects.LEVITATION)
		if (levitating && !hadLevitation) levitationTick = tick
		hadLevitation = levitating
	}

	override fun isExpected(player: LocalPlayer, source: DamageSource, tick: Long): Boolean {
		val direct = source.directEntity
		val cause = source.entity
		return direct is ShulkerBullet || direct is Shulker || cause is Shulker || cause is ShulkerBullet ||
			tick - bulletNearTick <= GRACE_TICKS || tick - levitationTick <= GRACE_TICKS
	}

	private const val BULLET_RADIUS = 5.0
	private const val GRACE_TICKS = 8L
}
