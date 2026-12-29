package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.component.CustomData
import java.util.Locale
import kotlin.math.ceil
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
	/** Hypixel's Feather Falling level of the boots: [BOOTS_BLOCKS] deeper and [BOOTS_SHARE] less damage each (wiki). */
	val featherFalling: Int = 0,
	/** Little health left ([WEAK_HEALTH]): no planned drop may do any damage. */
	val weak: Boolean = false,
	/** Plans that want no deeper drops at all, whatever the body stands ([withDrops]). */
	private val dropLimit: Int = MAX_DROP_CAP,
) {
	/** Apex of a standing jump ([jumpApex]): 1.25 blocks with vanilla values, about 0.93 with gravity 0.12. */
	val jumpHeight: Double = jumpApex(jumpStrength, gravity)

	/** Highest rise the search plans as a jump: the apex less [JUMP_MARGIN] (vanilla 1.2, as before). */
	val jumpReach: Double = jumpHeight - JUMP_MARGIN

	/** A fall this deep does no damage: by the attribute, or by the boots where that is more (the attribute may not show them). */
	val freeFall: Double = maxOf(safeFallDistance, if (featherFalling > 0) VANILLA_SAFE_FALL_DISTANCE + BOOTS_BLOCKS * featherFalling else 0.0)

	/** What every block deeper than [freeFall] costs (half hearts). */
	private val damagePerBlock: Double = fallDamageMultiplier * (1.0 - BOOTS_SHARE * featherFalling).coerceAtLeast(0.0)

	/**
	 * The deepest drop planned ([WalkCells.move], in cells): one that costs at most [MAX_DROP_DAMAGE], none with little health
	 * ([weak]), and that lands within [FLIGHT_TICKS] (a body with hardly any gravity floats).
	 */
	val maxDrop: Int = when {
		damagePerBlock <= 0.0 -> dropLimit
		// Vanilla rounds the damage down: just short of one more half heart is still none.
		else -> (ceil(freeFall + ((if (weak) 0.0 else MAX_DROP_DAMAGE) + 1.0) / damagePerBlock - 1.0E-6).coerceAtMost(1.0E6).toInt() - 1).coerceAtMost(dropLimit)
	}.coerceAtMost(fallDepth(gravity).toInt()).coerceAtLeast(MIN_DROP)

	/** As deep as the steps out of a stall may go down ([WalkRescue]): nobody looked at what lies around there. */
	val rescueDrop: Int get() = minOf(maxDrop, RESCUE_DROP)

	/** Damage of a fall of [blocks] in half hearts of vanilla's ten. */
	fun fallDamage(blocks: Double): Double = floor((blocks + 1.0E-6 - freeFall) * damagePerBlock).coerceAtLeast(0.0)

	/** This body for plans with no drop deeper than [deepest]. */
	fun withDrops(deepest: Int): WalkPhysics =
		WalkPhysics(stepHeight, gravity, jumpStrength, safeFallDistance, fallDamageMultiplier, speed, featherFalling, weak, minOf(deepest, dropLimit))

	/** Blocks per tick of a steady sprint on normal ground: 2.81 per point of the attribute (1.12 with Speed 400). */
	val runSpeed: Double = speed * WalkSteering.SPRINT_FACTOR * GROUND_BLOCKS_PER_SPEED

	/** A row of [count] sprint jumps on level ground, each about [length] blocks far, that is worth it ([WalkPhysics.sprintJumps]). */
	class SprintJumps(val count: Int, val length: Double)

	/**
	 * The shortest row of sprint jumps, two at least, that gets [JUMP_GAIN] times as far as the sprint does meanwhile, flown with the body
	 * itself; null where none does. In the air the keys push the same at every Speed, so only a slow run gains: up to about Speed 120.
	 */
	val sprintJumps: SprintJumps? by lazy(LazyThreadSafetyMode.PUBLICATION) {
		val body = WalkMotion(LEVEL)
		body.speed = speed
		body.gravity = gravity
		body.jumpStrength = jumpStrength
		body.sprinting = true
		body.vz = runSpeed * GROUND_KEEP
		val push = TravelKeys.keyInputScale(1, 0, sneaking = false, 1.0)
		var jumps = 0
		for (tick in 0 until MOST_JUMPS * APEX_TICKS) {
			if (body.onGround) {
				if (jumps > 1 && body.z >= tick * runSpeed * JUMP_GAIN) return@lazy SprintJumps(jumps, body.z / jumps)
				if (jumps++ == MOST_JUMPS) break
			}
			body.tick(0.0, push, jump = body.onGround)
		}
		null
	}

	/** [dropTicks] by half blocks. */
	private val drops: DoubleArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
		val ticks = DoubleArray(2 * MAX_DROP_CAP + 2)
		var speed = runSpeed
		var fall = 0.0
		var across = 0.0
		var depth = 0.0
		var tick = 0
		for (at in 1 until ticks.size) {
			while (depth < at / 2.0 && tick < FLIGHT_TICKS) {
				tick++
				fall = (fall + gravity) * AIR_DRAG
				depth += fall
				across += speed
				// The first tick off the edge still has the ground's friction.
				speed = speed * (if (tick == 1) GROUND_KEEP else AIR_KEEP) + AIR_PUSH
			}
			ticks[at] = (tick - across / runSpeed).coerceAtLeast(0.0)
		}
		ticks
	}

	/**
	 * Ticks a run off an edge [depth] blocks deep takes longer than running on: the fall itself, less what the body flies on
	 * across meanwhile (vanilla's air friction and the push of the held keys), but no less than as many steps of stairs take
	 * ([STEP_DOWN_TICKS]) up to [SHORT_DROP]: a ledge is no short cut from them. Damage counts [DAMAGE_TICKS] a half heart.
	 */
	fun dropTicks(depth: Double): Double =
		maxOf(drops[ceil(depth * 2.0 - 1.0E-6).toInt().coerceIn(0, drops.size - 1)], minOf(depth, SHORT_DROP.toDouble()) * STEP_DOWN_TICKS) + fallDamage(depth) * DAMAGE_TICKS

	/**
	 * A way planned with the body [planned] is to be planned again: other steps and jumps, or a drop on it ([deepest]) this body
	 * does not take. That it could take a deeper one now is no reason.
	 */
	fun movesDiffer(planned: WalkPhysics, deepest: Int = planned.maxDrop): Boolean =
		stepHeight != planned.stepHeight || jumpReach != planned.jumpReach || maxDrop < deepest

	fun sameAs(other: WalkPhysics): Boolean =
		stepHeight == other.stepHeight && gravity == other.gravity && jumpStrength == other.jumpStrength &&
			safeFallDistance == other.safeFallDistance && fallDamageMultiplier == other.fallDamageMultiplier && speed == other.speed &&
			featherFalling == other.featherFalling && weak == other.weak

	/** `step=0.60 gravity=0.080 jump=0.42 (1.25 high) safeFall=3.0 fallDamage=1.0 feather=0 maxDrop=5 speed=100`. */
	fun statusText(): String = String.format(
		Locale.ROOT, "step=%.2f gravity=%.3f jump=%.2f (%.2f high) safeFall=%.1f fallDamage=%.1f feather=%d maxDrop=%d speed=%.0f%s",
		stepHeight, gravity, jumpStrength, jumpHeight, safeFallDistance, fallDamageMultiplier, featherFalling, maxDrop, speed * 1000.0, if (weak) " weak" else "",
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

		/** No planned drop is deeper than what la's Feather Falling X takes without damage. */
		const val MAX_DROP_CAP = 53
		const val MIN_DROP = 1
		/** Up to this deep a drop needs no look at what lies around its landing, and a macro's own plans take it too ([withDrops]). */
		const val SHORT_DROP = 2
		private const val RESCUE_DROP = 3
		/** A fall longer than this that does not end on the way is no planned one: [WalkFalls] judges it. */
		const val MAX_FALL = 4.5

		/** A planned drop may cost one heart of ten; with less than [WEAK_HEALTH] of the health left none at all. */
		private const val MAX_DROP_DAMAGE = 2.0
		private const val WEAK_HEALTH = 0.5
		private const val DAMAGE_TICKS = 15.0
		/** Ticks a step down takes longer than level ground, per block of it. */
		const val STEP_DOWN_TICKS = 1.5
		private const val BOOTS_BLOCKS = 5.0
		private const val BOOTS_SHARE = 0.05

		/** Vertical drag vanilla applies after gravity every tick in the air, and what stays of the run across in that tick. */
		private const val AIR_DRAG = 0.98
		private const val AIR_KEEP = 0.91
		private const val GROUND_KEEP = AIR_KEEP * WalkFollower.NORMAL_FRICTION
		private const val AIR_PUSH = 0.0255
		private const val APEX_TICKS = 40
		/** Sprint jumps have to be so many times as fast as the sprint ([sprintJumps]), in a row of at most [MOST_JUMPS]: a longer way that straight is rare. */
		const val JUMP_GAIN = 1.05
		private const val MOST_JUMPS = 4
		private val LEVEL = WarpCells { _, y, _ -> if (y < 0) WarpBlocks.UNKNOWN_INFO else WarpBlocks.AIR_INFO }
		/** The longest flight of a planned drop: with the slide behind it the walker sees its end ([WalkEdges.slide]). Vanilla's 53 blocks take 42. */
		private const val FLIGHT_TICKS = 55
		/** Steady ground speed (blocks per tick) per point of the movement-speed attribute (vanilla walk 0.1 → 0.216). */
		private const val GROUND_BLOCKS_PER_SPEED = 2.16
		/** The speed is read in steps this fine: sprinting on and off is no change of it. */
		private const val SPEED_STEPS = 1.0E4
		/** The highest there is (Spring Boots). */
		private const val MAX_FEATHER_FALLING = 20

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
				featherFalling = featherFalling(player) ?: 0,
				weak = player.health < player.maxHealth * WEAK_HEALTH,
			)
		}

		/** The item data of the boots last read, and the level in it: read every tick, it changes with the boots. */
		private var bootsData: CustomData? = null
		private var bootsLevel = 0

		/** Hypixel's Feather Falling level in the item data of the [player]'s boots; null without such data. */
		fun featherFalling(player: LivingEntity): Int? {
			val data = player.getItemBySlot(EquipmentSlot.FEET).get(DataComponents.CUSTOM_DATA) ?: return null
			if (data !== bootsData) {
				bootsLevel = data.copyTag().getCompoundOrEmpty("enchantments").getIntOr("feather_falling", 0).coerceIn(0, MAX_FEATHER_FALLING)
				bootsData = data
			}
			return bootsLevel
		}

		/** The safe fall distance [attribute] with a [boost] of the jump: vanilla's server has it [included] in the attribute, another one may not. */
		fun safeFall(attribute: Double, boost: Double, included: Boolean): Double =
			if (included) attribute else attribute + Math.round(boost / JUMP_BOOST_PER_LEVEL)

		/** How deep a body falls in [FLIGHT_TICKS], negative where [gravity] is. */
		private fun fallDepth(gravity: Double): Double {
			var fall = 0.0
			var depth = 0.0
			repeat(FLIGHT_TICKS) {
				fall = (fall + gravity) * AIR_DRAG
				depth += fall
			}
			return depth
		}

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
