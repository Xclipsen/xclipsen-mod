package de.xclipsen.ircbridge.mobkill.crux

/**
 * The Puffs of the Mountaintop: they appear over a player who runs, hang there, and vanish after 100 s. One that is killed takes the next one within
 * [CHAIN_BLOCKS] along, half a second each, and each of a chain drops its crux more likely, from the tenth on for sure. So the feet run laps until enough of them hang
 * together, or the oldest will be gone soon; then one is killed, with the blowgun when it can be seen, else with the sword when it hangs low enough; the
 * chain does the rest. Pure; one tick is one [order].
 */
internal class PuffFarm {
	class Puff(val id: Int, val x: Double, val y: Double, val z: Double, val health: Double?)

	class View(
		val tick: Long,
		/** The own eyes. */
		val x: Double, val y: Double, val z: Double,
		val puffs: List<Puff>,
		/** The blowgun is there, and mana for a shot and the reserve. */
		val canShoot: Boolean,
		val sees: (Puff) -> Boolean = { true },
	)

	sealed interface Order {
		/** Run on. */
		data object Laps : Order

		class Shoot(val id: Int) : Order

		/** Kill any of these like any other mob; never none. */
		class Sword(val ids: Set<Int>) : Order

		/** The chain runs. */
		data object Wait : Order
	}

	private enum class Step { COLLECT, START, CHAIN }

	private var step = Step.COLLECT
	private var stepTick = 0L
	private val firstSeen = HashMap<Int, Long>()

	/** Those that hang together, when the first of them was to be killed. */
	private val batch = HashMap<Int, Puff>()
	private var lastGone = 0L

	/** Those of them that went since the last [order]: the shot or the chain took them. */
	var gone: List<Puff> = emptyList()
		private set

	/** Shots on each since its health last fell. */
	private val shots = HashMap<Int, Int>()
	private val health = HashMap<Int, Double>()
	private var target: Int? = null
	private var notBefore = 0L

	/** How many hang there, how many of them together. */
	var count = 0
		private set
	var together = 0
		private set

	fun clear() {
		step = Step.COLLECT
		stepTick = 0L
		firstSeen.clear()
		batch.clear()
		gone = emptyList()
		shots.clear()
		health.clear()
		target = null
		notBefore = 0L
		count = 0
		together = 0
	}

	/** A shot at [id] went out. */
	fun shot(id: Int) {
		shots.merge(id, 1, Int::plus)
	}

	fun order(view: View): Order {
		val ids = view.puffs.mapTo(HashSet()) { it.id }
		firstSeen.keys.retainAll(ids)
		for (puff in view.puffs) {
			firstSeen.putIfAbsent(puff.id, view.tick)
			if (puff.health == null) continue
			val before = health.put(puff.id, puff.health)
			if (before != null && puff.health < before) shots.remove(puff.id)
		}
		val group = largestGroup(view.puffs)
		count = ids.size
		together = group.size
		gone = emptyList()
		when (step) {
			Step.COLLECT -> {
				val oldest = group.maxOfOrNull { view.tick - firstSeen.getValue(it.id) } ?: 0L
				if (view.tick < notBefore || !(group.size >= BATCH || (group.size >= LEAST && oldest >= OLD_TICKS))) return Order.Laps
				enter(Step.START, view.tick)
				batch.clear()
				group.associateByTo(batch) { it.id }
				shots.clear()
				target = null
			}
			Step.START, Step.CHAIN -> {
				gone = batch.values.filter { it.id !in ids }
				if (gone.isNotEmpty()) {
					gone.forEach { batch.remove(it.id) }
					lastGone = view.tick
					if (step == Step.START) enter(Step.CHAIN, view.tick)
				}
			}
		}
		if (step == Step.CHAIN) {
			if (batch.isNotEmpty() && view.tick - lastGone < CHAIN_QUIET_TICKS && view.tick - stepTick < CHAIN_LIMIT_TICKS) return Order.Wait
			enter(Step.COLLECT, view.tick)
			return Order.Laps
		}
		if (view.tick - stepTick >= START_LIMIT_TICKS) {
			// None to be seen or reached: a little later.
			enter(Step.COLLECT, view.tick)
			notBefore = view.tick + AGAIN_TICKS
			return Order.Laps
		}
		return start(view)
	}

	private fun start(view: View): Order {
		val hanging = view.puffs.filter { it.id in batch }
		if (view.canShoot) {
			fun isOpen(puff: Puff) = (shots[puff.id] ?: 0) < VAIN_SHOTS && distance(view, puff) <= SHOT_BLOCKS && view.sees(puff)
			val next = hanging.firstOrNull { it.id == target && isOpen(it) } ?: hanging.filter(::isOpen).minByOrNull { distance(view, it) }
			target = next?.id
			if (next != null) return Order.Shoot(next.id)
		}
		val low = hanging.filter { kotlin.math.abs(it.y - view.y) <= SWORD_HEIGHT }
		// From somewhere else one may be seen or reached.
		return if (low.isEmpty()) Order.Laps else Order.Sword(low.mapTo(HashSet()) { it.id })
	}

	private fun enter(step: Step, tick: Long) {
		this.step = step
		stepTick = tick
	}

	/** The most that are linked by steps of [CHAIN_BLOCKS] at most. */
	private fun largestGroup(puffs: List<Puff>): List<Puff> {
		val open = puffs.toMutableList()
		var best = emptyList<Puff>()
		while (open.size > best.size) {
			val group = arrayListOf(open.removeLast())
			var index = 0
			while (index < group.size) {
				val from = group[index++]
				val near = open.filter { distance(it.x - from.x, it.y - from.y, it.z - from.z) <= CHAIN_BLOCKS }
				open.removeAll(near)
				group += near
			}
			if (group.size > best.size) best = group
		}
		return best
	}

	private fun distance(view: View, puff: Puff) = distance(puff.x - view.x, puff.y - view.y, puff.z - view.z)

	private fun distance(dx: Double, dy: Double, dz: Double): Double = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)

	fun describe(): String = "$step, $count puffs, $together together"

	companion object {
		/** The wiki's reach of the chain. */
		const val CHAIN_BLOCKS = 10.0

		/** One player of 2025 collects 13 in 40 s of laps and all of them go (video); from the tenth on the crux is sure. */
		const val BATCH = 13

		/** They vanish after 100 s (wiki): with a reserve for the shots and the chain. */
		const val OLD_TICKS = 1_600L
		private const val LEAST = 2

		/** One goes every half a second (video): none for so long, and the chain is over. */
		const val CHAIN_QUIET_TICKS = 40L
		private const val CHAIN_LIMIT_TICKS = 400L

		/** Four shots of 25, or five hits of 23 with the way there. */
		const val START_LIMIT_TICKS = 300L
		private const val AGAIN_TICKS = 100L

		/** How far the blowgun shoots straight is not known. */
		const val SHOT_BLOCKS = 24.0

		/** So many without any effect: another one. */
		const val VAIN_SHOTS = 6

		/** The body of a Puff this much over or under the eyes at most is in reach of a sword from somewhere. */
		const val SWORD_HEIGHT = 3.0
	}
}
