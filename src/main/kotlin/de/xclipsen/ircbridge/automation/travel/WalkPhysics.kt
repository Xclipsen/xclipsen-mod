package de.xclipsen.ircbridge.automation.travel

import net.minecraft.resources.Identifier
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import java.util.Locale
import kotlin.math.floor

/**
 * The player's movement attributes the walk depends on, read live from the player ([read]) instead of vanilla's
 * constants: talismans change them on Hypixel (the Autostep talisman raises [stepHeight] to a full block, the Gravity
 * Talisman raises [gravity], so jumps go lower and shorter). The search ([WalkCells.move]), the steering
 * ([WalkFollower]) and the fall failsafe take what they need from here, so a change mid-run applies on the next plan
 * and the next tick. Pure values; [read] runs on the client thread.
 */
internal class WalkPhysics(
	/** `minecraft:step_height`: a rise up to this is walked without a jump (vanilla 0.6). */
	val stepHeight: Double = VANILLA_STEP_HEIGHT,
	/** `minecraft:gravity`: subtracted from the vertical speed every tick (vanilla 0.08). */
	val gravity: Double = VANILLA_GRAVITY,
	/** The vertical speed of a jump: `minecraft:jump_strength` (vanilla 0.42) and 0.1 per level of Jump Boost. */
	val jumpStrength: Double = VANILLA_JUMP_STRENGTH,
	/** `minecraft:safe_fall_distance`: a fall up to this does no damage (vanilla 3). */
	val safeFallDistance: Double = VANILLA_SAFE_FALL_DISTANCE,
	/** `minecraft:fall_damage_multiplier`: 0 takes no fall damage at all (vanilla 1). */
	val fallDamageMultiplier: Double = 1.0,
	/** `minecraft:movement_speed` without the sprint (vanilla 0.1; Hypixel's Speed 400 is 0.4). */
	val speed: Double = VANILLA_SPEED,
) {
	/** Apex of a standing jump ([jumpApex]): 1.25 blocks with vanilla values, about 0.93 with gravity 0.12. */
	val jumpHeight: Double = jumpApex(jumpStrength, gravity)

	/** Highest rise the search plans as a jump: the apex less [JUMP_MARGIN] (vanilla 1.2, as before). */
	val jumpReach: Double = jumpHeight - JUMP_MARGIN

	/**
	 * How many blocks below the feet the search looks for a landing ([WalkCells.move]): a fall of up to one block less,
	 * so well within the safe fall distance (2 blocks with vanilla's 3), at most [MAX_DROP_CAP].
	 */
	val maxDrop: Int = when {
		fallDamageMultiplier <= 0.0 -> MAX_DROP_CAP
		else -> floor(safeFallDistance + 1.0E-6).toInt().coerceIn(MIN_DROP, MAX_DROP_CAP)
	}

	/** A fall longer than this while walking is no planned drop: [WalkFalls] judges it (vanilla 4.5 blocks). */
	val maxFall: Double = maxDrop + UNPLANNED_FALL_MARGIN

	/** Blocks per tick of a steady sprint on normal ground: 2.81 per point of the attribute (1.12 with Speed 400). */
	val runSpeed: Double = speed * WalkSteering.SPRINT_FACTOR * GROUND_BLOCKS_PER_SPEED

	/** The search's moves differ from [other]'s: a path planned with one may need a jump, a step or a drop the other lacks. */
	fun movesDiffer(other: WalkPhysics): Boolean =
		stepHeight != other.stepHeight || jumpReach != other.jumpReach || maxDrop != other.maxDrop

	fun sameAs(other: WalkPhysics): Boolean =
		stepHeight == other.stepHeight && gravity == other.gravity && jumpStrength == other.jumpStrength &&
			safeFallDistance == other.safeFallDistance && fallDamageMultiplier == other.fallDamageMultiplier && speed == other.speed

	/** `step=0.60 gravity=0.080 jump=0.42 (1.25 high) safeFall=3.0 fallDamage=1.0 maxDrop=3 speed=100`. */
	fun statusText(): String = String.format(
		Locale.ROOT, "step=%.2f gravity=%.3f jump=%.2f (%.2f high) safeFall=%.1f fallDamage=%.1f maxDrop=%d speed=%.0f",
		stepHeight, gravity, jumpStrength, jumpHeight, safeFallDistance, fallDamageMultiplier, maxDrop, speed * 1000.0,
	)

	companion object {
		const val VANILLA_STEP_HEIGHT = 0.6
		const val VANILLA_GRAVITY = 0.08
		const val VANILLA_JUMP_STRENGTH = 0.42
		const val VANILLA_SAFE_FALL_DISTANCE = 3.0
		const val VANILLA_SPEED = 0.1

		/** Vertical speed of a jump per level of Jump Boost (vanilla), which also makes falls safe one block deeper. */
		private const val JUMP_BOOST_PER_LEVEL = 0.1
		/** The modifier of [Attributes.SAFE_FALL_DISTANCE] vanilla's Jump Boost brings (MobEffects). */
		private val JUMP_BOOST_MODIFIER = Identifier.withDefaultNamespace("effect.jump_boost")

		/** A jump is planned only onto a rise this far below its apex: the body lands on the edge, not on its corner. */
		const val JUMP_MARGIN = 0.05

		/** Drops stay short even with a high safe fall distance: a long fall lands less predictably. */
		const val MAX_DROP_CAP = 3
		const val MIN_DROP = 1
		const val UNPLANNED_FALL_MARGIN = 1.5

		/** Vertical drag vanilla applies after gravity every tick in the air. */
		private const val AIR_DRAG = 0.98
		private const val APEX_TICKS = 40
		/** Steady ground speed (blocks per tick) per point of the movement-speed attribute (vanilla walk 0.1 → 0.216). */
		private const val GROUND_BLOCKS_PER_SPEED = 2.16
		/** The speed is read in steps this fine: sprinting on and off is no change of it. */
		private const val SPEED_STEPS = 1.0E4

		val VANILLA = WalkPhysics()

		/**
		 * The player's live attributes (a missing one keeps vanilla's value) and Jump Boost, which is no part of them.
		 * [stepHeight]: the one to plan with when a sneak has the Autostep talisman off just now ([Autostep.Tracker.planned]).
		 */
		fun read(player: LivingEntity, stepHeight: Double = player.maxUpStep().toDouble()): WalkPhysics {
			val boost = player.jumpBoostPower.toDouble()
			val safeFall = player.getAttribute(Attributes.SAFE_FALL_DISTANCE)
			val sprint = if (player.isSprinting) WalkSteering.SPRINT_FACTOR else 1.0
			return WalkPhysics(
				stepHeight = stepHeight,
				gravity = player.getAttributeValue(Attributes.GRAVITY),
				jumpStrength = player.getAttributeValue(Attributes.JUMP_STRENGTH) + boost,
				safeFallDistance = safeFall(safeFall?.value ?: VANILLA_SAFE_FALL_DISTANCE, boost, safeFall?.hasModifier(JUMP_BOOST_MODIFIER) == true),
				fallDamageMultiplier = player.getAttributeValue(Attributes.FALL_DAMAGE_MULTIPLIER),
				speed = Math.round(player.getAttributeValue(Attributes.MOVEMENT_SPEED) / sprint * SPEED_STEPS) / SPEED_STEPS,
			)
		}

		/** The safe fall distance [attribute] with a [boost] of the jump: vanilla's server has it [included] in the attribute, another one may not. */
		fun safeFall(attribute: Double, boost: Double, included: Boolean): Double =
			if (included) attribute else attribute + Math.round(boost / JUMP_BOOST_PER_LEVEL)

		/**
		 * Highest the feet rise in a standing jump: vanilla moves by the vertical speed, then takes [gravity] off it and
		 * multiplies it by [AIR_DRAG], every tick ([jumpStrength] 0.42 and gravity 0.08 give 1.2522).
		 */
		fun jumpApex(jumpStrength: Double, gravity: Double): Double {
			var speed = jumpStrength
			var height = 0.0
			var best = 0.0
			for (tick in 0 until APEX_TICKS) {
				height += speed
				if (height > best) best = height
				speed = (speed - gravity) * AIR_DRAG
				if (speed <= 0.0) break
			}
			return best
		}
	}
}
