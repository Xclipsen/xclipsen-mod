package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.AotvMana
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import kotlin.math.sqrt

/**
 * The Wither Impacts of a run ([ImpactAim] says where they go): what one costs and whether there is the mana for it, and whether the
 * last one's teleport is still to come. Without the Minecraft client, so it can be tested.
 */
internal class MobImpacts {
	private class Shot(val tick: Long, val ms: Long, val cost: Int, val fromX: Double, val fromY: Double, val fromZ: Double, val cast: ImpactAim.Cast)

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

	/** A click left that comes to [cast]. */
	fun fired(cast: ImpactAim.Cast, cost: Int, x: Double, y: Double, z: Double, tick: Long, ms: Long = System.currentTimeMillis()) {
		val shot = Shot(tick, ms, cost, x, y, z, cast)
		shots.addLast(shot)
		while (shots.size > MAX_SHOTS) shots.removeFirst()
		flying = shot
		count++
	}

	/** The server says that there is not enough mana: the mobs the last click did not hit after all. */
	fun onNoMana(tick: Long): List<Int> {
		val shot = shots.lastOrNull()?.takeIf { tick - it.tick <= FLIGHT_TICKS } ?: return emptyList()
		shots.removeLast()
		flying = null
		count--
		emptyUntil = tick + REFILL_TICKS
		return shot.cast.ids
	}

	/** Once a tick with the feet: whether the last click's teleport is still to come. */
	fun isFlying(x: Double, y: Double, z: Double, tick: Long): Boolean {
		val jump = distance(x - lastX, y - lastY, z - lastZ)
		lastX = x
		lastY = y
		lastZ = z
		val shot = flying ?: return false
		val age = tick - shot.tick
		val there = distance(x - shot.cast.x, y - shot.cast.y, z - shot.cast.z) <= THERE
		if (age > 0 && jump >= JUMP || there && age >= STAY_TICKS || age > FLIGHT_TICKS) flying = null
		return flying != null
	}

	/** The feet at ([x], [y], [z]) at [tick] are where a click of ours may have led. */
	fun explains(x: Double, y: Double, z: Double, tick: Long): Boolean =
		shots.any { tick - it.tick in 0..OWN_TICKS && distance(x - it.fromX, y - it.fromY, z - it.fromZ) <= ImpactAim.RANGE + SLACK }

	private fun distance(dx: Double, dy: Double, dz: Double): Double = sqrt(dx * dx + dy * dy + dz * dz)

	companion object {
		private const val ABILITY = "Ability: Wither Impact"

		/** What the text of [stack] says a Wither Impact costs: only a blade with all three Wither Scrolls has it. */
		fun costOf(stack: ItemStack): Int? = stack.get(DataComponents.LORE)?.lines()?.asSequence()?.map { it.string }?.dropWhile { ABILITY !in it }?.firstNotNullOfOrNull(MobHealer::manaIn)

		private const val MAX_SHOTS = 8

		/** The teleport comes within this, or not at all. */
		private const val FLIGHT_TICKS = 25L
		private const val OWN_TICKS = 40L

		/** A click that leads hardly anywhere needs no wait for a teleport, only for the server to have it. */
		private const val STAY_TICKS = 5L
		private const val THERE = 1.5
		private const val JUMP = 2.0
		private const val SLACK = 3.0
		private const val REFILL_TICKS = 40L
	}
}
