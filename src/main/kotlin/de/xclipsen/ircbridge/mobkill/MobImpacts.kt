package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.AotvMana
import net.minecraft.ChatFormatting
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import kotlin.math.sqrt

/**
 * The Wither Impacts of a run ([ImpactAim] says where they go): what one costs and whether there is the mana for it, and whether the
 * last one's teleport is still to come. Without the Minecraft client, so it can be tested.
 */
internal class MobImpacts {
	private class Shot(val tick: Long, val click: Long, val ms: Long, val cost: Int, val fromX: Double, val fromY: Double, val fromZ: Double, val cast: ImpactAim.Cast) {
		/** The tick its teleport was seen in, or -1, and where it led; until then where it should. */
		var landed = -1L

		/** It moved the feet: the server took it. */
		var moved = false
		var x = cast.x
		var y = cast.y
		var z = cast.z

		/** It leads hardly anywhere: maybe no teleport comes at all. */
		val stays = sqrt((cast.x - fromX) * (cast.x - fromX) + (cast.y - fromY) * (cast.y - fromY) + (cast.z - fromZ) * (cast.z - fromZ)) <= THERE
	}

	private val shots = ArrayDeque<Shot>()
	private var flying: Shot? = null
	private var emptyUntil = 0L
	private var lastX = 0.0
	private var lastY = 0.0
	private var lastZ = 0.0

	/** What the stacks of the hotbar cost, read once each; -1 for one without the ability. */
	private val known = arrayOfNulls<ItemStack>(9)
	private val knownCosts = IntArray(9)

	var count = 0
		private set

	fun clear() {
		shots.clear()
		flying = null
		emptyUntil = 0L
		known.fill(null)
		count = 0
	}

	/** The mana a Wither Impact with [stack] in hotbar slot [slot] (0..8) takes, or null when it has none. */
	fun cost(slot: Int, stack: ItemStack): Int? {
		if (stack !== known[slot]) {
			known[slot] = stack
			knownCosts[slot] = costOf(stack) ?: -1
		}
		return knownCosts[slot].takeIf { it >= 0 }
	}

	/** Whether there is the mana for one more and [reserve] besides, those counted that the action bar does not show yet. */
	fun affords(cost: Int, reserve: Int, tick: Long): Boolean =
		tick >= emptyUntil && AotvMana.affords(cost, reserve + shots.filter { AotvMana.isBehind(it.ms) }.sumOf { it.cost })

	/** A click left that comes to [cast]; [click] names it among all use clicks ([onNoMana]). */
	fun fired(cast: ImpactAim.Cast, cost: Int, x: Double, y: Double, z: Double, tick: Long, click: Long, ms: Long = System.currentTimeMillis()) {
		val shot = Shot(tick, click, ms, cost, x, y, z, cast)
		shots.addLast(shot)
		while (shots.size > MAX_SHOTS) shots.removeFirst()
		flying = shot
		count++
	}

	/**
	 * The server says that there is not enough mana: the mobs the last click did not hit after all. It says so more than once, and of
	 * other items as well: only the first time counts, and only when no use click came after ours ([lastClick]).
	 */
	fun onNoMana(tick: Long, lastClick: Long): List<Int> {
		if (tick < emptyUntil) return emptyList()
		val shot = shots.lastOrNull()?.takeIf { it.click == lastClick && !it.moved && tick - it.tick <= FLIGHT_TICKS } ?: return emptyList()
		shots.removeLast()
		flying = null
		count--
		emptyUntil = tick + REFILL_TICKS
		return shot.cast.ids
	}

	/** Once a tick with the feet, before [explains] is asked: sees the teleports arrive. [window]: ticks until the server's answer to a click is here. */
	fun track(x: Double, y: Double, z: Double, tick: Long, window: Long) {
		val jumped = distance(x - lastX, y - lastY, z - lastZ) >= JUMP
		lastX = x
		lastY = y
		lastZ = z
		if (shots.isEmpty()) return
		fun off(shot: Shot) = distance(x - shot.cast.x, y - shot.cast.y, z - shot.cast.z)
		val open = shots.filter { it.landed < 0 && tick - it.tick in 1..OWN_TICKS }
		val shot = if (jumped) open.minByOrNull(::off) else null
		if (shot != null) {
			// The server takes the clicks in order: none from before it is still to come.
			for (other in open) if (other.tick <= shot.tick) other.landed = tick
			shot.moved = true
			shot.x = x
			shot.y = y
			shot.z = z
		}
		// The feet run on: they may be where it leads before its teleport is, and are not where one that stays would leave them. Either way
		// there is nothing to wait for, but a teleport that comes later is still ours.
		flying?.let { if (it.landed >= 0 || (it.stays || off(it) <= THERE) && tick - it.tick >= STAY_TICKS || tick - it.tick > window.coerceAtMost(FLIGHT_TICKS)) flying = null }
	}

	/** Where the last click leads, while its teleport is still to come. */
	val flight: ImpactAim.Cast? get() = flying?.cast

	/** The feet at ([x], [y], [z]) at [tick] are where a click of ours may have led: until its teleport was there, and a moment longer. */
	fun explains(x: Double, y: Double, z: Double, tick: Long): Boolean = shots.any {
		tick - it.tick in 0..OWN_TICKS && (it.landed < 0 || tick - it.landed <= LANDED_TICKS) && distance(x - it.fromX, y - it.fromY, z - it.fromZ) <= ImpactAim.RANGE + SLACK
	}

	/** A mob at ([x], [y], [z]) may have been hurt by a click of ours, also one that was not counted on. */
	fun covers(x: Double, y: Double, z: Double, tick: Long): Boolean =
		shots.any { tick - it.tick in 0..HIT_TICKS && distance(x - it.x, y - it.y, z - it.z) <= ImpactAim.SPARE_RADIUS }

	private fun distance(dx: Double, dy: Double, dz: Double): Double = sqrt(dx * dx + dy * dy + dz * dz)

	companion object {
		private const val ABILITY = "Ability: Wither Impact"

		/** What the text of [stack] says a Wither Impact costs: only a blade with all three Wither Scrolls has it. */
		fun costOf(stack: ItemStack): Int? = stack.get(DataComponents.LORE)?.lines()?.asSequence()?.map { ChatFormatting.stripFormatting(it.string).orEmpty() }?.dropWhile { ABILITY !in it }?.firstNotNullOfOrNull(MobHealer::manaIn)

		private const val MAX_SHOTS = 8

		/** The teleport comes within this, or not at all. */
		private const val FLIGHT_TICKS = 25L
		private const val OWN_TICKS = 40L

		/** The turn of the camera that comes with a teleport is there with it. */
		private const val LANDED_TICKS = 3L

		/** So long after a click a mob may flash from it. */
		private const val HIT_TICKS = 20L

		/** A click that leads hardly anywhere needs no wait for a teleport, only for the server to have it. */
		private const val STAY_TICKS = 5L
		private const val THERE = 1.5
		private const val JUMP = 2.0
		private const val SLACK = 3.0
		private const val REFILL_TICKS = 40L
	}
}
