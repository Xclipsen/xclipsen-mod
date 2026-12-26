package de.xclipsen.ircbridge.automation.travel

import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes

/**
 * How fast a player gets through water and what that costs a walk (pure): vanilla's `LivingEntity.travelInWater`, for the
 * attributes the player has now. SkyBlock's Speed does nothing in water without Depth Strider.
 */
internal class LiquidPhysics(
	/** `minecraft:movement_speed` without the sprint (0.4 at Speed 400). */
	speed: Double,
	/** `minecraft:water_movement_efficiency`: a third per level of Depth Strider. */
	waterEfficiency: Double = 0.0,
	dolphinsGrace: Boolean = false,
) {
	/** Blocks per tick on the bottom, at the surface with the jump key held, and sprint swimming. */
	val wade: Double
	val float: Double
	val swim: Double
	/** So many times its speed a body slides on through water after the keys are up. */
	val coast: Double = 1.0 / (1.0 - WATER_KEEP - (GROUND_KEEP - WATER_KEEP) * waterEfficiency)

	init {
		fun steady(speed: Double, drag: Double, share: Double, inAir: Double): Double {
			val push = LIQUID_PUSH + (speed - LIQUID_PUSH) * share
			val keep = if (dolphinsGrace) DOLPHIN_KEEP else drag + (GROUND_KEEP - drag) * share
			return KEY * ((1.0 - inAir) * push + inAir * LIQUID_PUSH) / (1.0 - (1.0 - inAir) * keep - inAir * AIR_KEEP)
		}
		wade = steady(speed, WATER_KEEP, waterEfficiency, 0.0)
		float = steady(speed, WATER_KEEP, waterEfficiency * OFF_GROUND, FLOAT_IN_AIR)
		swim = steady(speed * WalkSteering.SPRINT_FACTOR, SWIM_KEEP, waterEfficiency * OFF_GROUND, 0.0)
	}

	/** Whether a stretch of deep water of so many blocks is swum: getting under water first has to pay off. */
	fun swims(stretch: Double): Boolean = SWIM_START + stretch / swim < stretch / float

	/**
	 * Ticks for [length] blocks through water cells of [kind] ([LiquidCells.WADE], [LiquidCells.FLOAT]) after [before] blocks of
	 * water: a long stretch gets cheaper as it goes on.
	 */
	fun ticks(kind: Int, length: Double, before: Double = 0.0, flowing: Boolean = false): Double {
		val ticks = if (kind == LiquidCells.WADE) length / wade else deep(before + length) - deep(before)
		return if (flowing) FLOWING * ticks else ticks
	}

	private fun deep(stretch: Double): Double = minOf(stretch / float, SWIM_START + stretch / swim)

	companion object {
		/** Climbing out of water onto a bank, and a warp over it (besides its length at the price of land). */
		const val OUT_TICKS = 10.0
		const val WARP_TICKS = 8.0

		/** What a swim takes longer than its length: the body sinks until the eyes are under water, and comes up at the end. */
		private const val SWIM_START = 36.0

		/** A current helps on one way and costs three times that on the other. */
		private const val FLOWING = 2.0

		/** For the player as they are now; [speed] as [WalkPhysics.speed] has it. */
		fun read(player: LivingEntity, speed: Double): LiquidPhysics =
			LiquidPhysics(speed, player.getAttributeValue(Attributes.WATER_MOVEMENT_EFFICIENCY), player.hasEffect(MobEffects.DOLPHINS_GRACE))

		private const val KEY = 0.98
		private const val LIQUID_PUSH = 0.02
		private const val WATER_KEEP = 0.8
		private const val SWIM_KEEP = 0.9
		private const val GROUND_KEEP = 0.546
		private const val AIR_KEEP = 0.91
		private const val DOLPHIN_KEEP = 0.96
		private const val OFF_GROUND = 0.5
		/** Share of the ticks a floating body's feet are out of the water as it bobs. */
		private const val FLOAT_IN_AIR = 0.28
	}
}
