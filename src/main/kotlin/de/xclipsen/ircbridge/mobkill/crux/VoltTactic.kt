package de.xclipsen.ircbridge.mobkill.crux

/**
 * The Volt stands still and cannot be hurt from the hit on that takes it to [HEALTH]: lightning strikes three times in 12 s, 60 s each. The head it wears tells. Before
 * every strike an emerald block shows up 2 to 6 blocks from it, and who stands on that is safe: all players of the videos did so. Walking away
 * is what the guides tell, and it works from 10 blocks on (la). So the feet go to the emerald when they can be there in time, else out of the
 * circle. Out there the bot goes on with other mobs; with none around it comes back for the next emerald.
 *
 * Until the emerald shows the hits go on: one player skipped the whole phase that way. A Volt somebody else hit (not [isOurs]) only has its circle.
 */
internal class VoltTactic(private val isOurs: Boolean = true) : PhaseTactic(HEALTH, LIMIT_TICKS) {
	override val watch = if (isOurs) BlockWatch(CruxBlock.EMERALD, radius = 8, below = 4, above = 3, natural = 12) else null

	private var radius = RADIUS + RESERVE
	private var struck = 0

	/** When the head was first seen to strike, or -1. */
	private var lightning = -1L
	private var startHealth = Double.MAX_VALUE

	/** When each emerald was first seen. */
	private val spots = HashMap<Long, Long>()
	private var spotTick = -1L

	/** Whether the feet can be on it in time, found out once for each. */
	private val inTime = HashMap<Long, Boolean>()
	private var hasSheltered = false
	private var isOut = false

	/** Out of the circle, and with other mobs to fight there when the last emerald showed. */
	private var isBusy = false

	override fun shows(view: MobView): Boolean {
		if (!isStriking(view.texture)) {
			lightning = -1L
			return false
		}
		if (lightning < 0) lightning = view.tick
		return isWarned(view, view.tick - lightning)
	}

	/** Only when the head cannot be read. */
	override fun starts(view: MobView, ago: Long): Boolean = view.texture == null && isWarned(view, ago)

	private fun isWarned(view: MobView, ago: Long): Boolean = !isOurs || view.blocks.isNotEmpty() || ago >= EMERALD_TICKS

	override fun begin(view: MobView) {
		struck = view.losses
		startHealth = Double.MAX_VALUE
		spots.clear()
		inTime.clear()
		spotTick = view.tick
		hasSheltered = false
		isOut = false
		isBusy = false
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		// The tag may tell the last hit a little late.
		if (elapsed <= TAG_TICKS) startHealth = minOf(startHealth, view.health ?: Double.MAX_VALUE)
		else if (view.health != null && startHealth < Double.MAX_VALUE && view.health < startHealth) {
			lightning = view.tick
			return true
		}
		val whole = view.tick - if (lightning in 0..since) lightning else since
		if (whole >= OPEN_TICKS && view.openTick >= view.tick - whole + OPEN_TICKS) return true
		return if (view.texture != null) whole >= PHASE_TICKS && !isStriking(view.texture) else whole >= PHASE_TICKS + UNSEEN_TICKS
	}

	override fun dodge(view: MobView, elapsed: Long): MobOrder {
		val distance = Bearings.distance(view.x, view.z, view.mobX, view.mobZ)
		if (view.losses > struck) {
			struck = view.losses
			// Struck at the rim or outside it: the circle is wider than SkyHanni has it.
			if (distance >= RADIUS) radius = (maxOf(radius, distance) + RESERVE).coerceAtMost(MOST_RADIUS)
		}
		if (distance >= radius) isOut = true
		if (isOurs) shelter(view)?.let { return it }
		return MobOrder.KeepAway(view.mobX, view.mobZ, radius)
	}

	/** To the emerald that came last, or waiting for the next one; null when the way out is the better one. */
	private fun shelter(view: MobView): MobOrder? {
		spots.keys.retainAll(view.blocks.toSet())
		for (block in view.blocks) if (spots.putIfAbsent(block, view.tick) == null) {
			inTime -= block
			spotTick = view.tick
			isBusy = isOut && !view.isIdle
		}
		if (isBusy) return null
		if (spots.isEmpty()) {
			// Between two strikes; the next emerald comes soon after the last one is gone.
			return if (!isOut && hasSheltered && view.tick - spotTick < NEXT_SPOT_TICKS) MobOrder.Gaze(view.mobX, view.mobY + 1.0, view.mobZ, moving = false) else null
		}
		val newest = spots.values.max()
		val open = spots.filterValues { it == newest }.keys
		val unknown = open.filter { view.way(it) == null }
		if (unknown.isNotEmpty() && view.tick - newest < SEEK_TICKS) return MobOrder.Seek(unknown)
		val best = open.minByOrNull { view.way(it) ?: Double.POSITIVE_INFINITY } ?: return null
		val way = view.way(best) ?: Double.POSITIVE_INFINITY
		if (way == Double.POSITIVE_INFINITY || !inTime.getOrPut(best) { way <= (newest + REACH_TICKS - TURN_TICKS - view.tick) * view.pace }) return null
		hasSheltered = true
		isOut = false
		return MobOrder.Shelter(best)
	}

	companion object {
		/** One forum post and a line in a video; on the others it was over at 55 and less, and not yet at 74 and more. */
		const val HEALTH = 69.0

		/** SkyHanni's danger circle. The beams of the videos came down 3 to 8 blocks around the player. */
		const val RADIUS = 7.0

		/** On top of it, a guess. */
		const val RESERVE = 3.0
		private const val MOST_RADIUS = 16.0

		/** The emerald is there 9 to 13 ticks after the hit (videos); by then it can still walk out: the first strike comes after 63. */
		const val EMERALD_TICKS = 16L

		/** From its emerald to a strike it takes 52 to 56 ticks (videos, and la's log): on it so many ticks after it showed, the turn included. */
		const val REACH_TICKS = 48L
		const val TURN_TICKS = 6L
		private const val SEEK_TICKS = 10L

		/** Strikes are 72 to 82 ticks apart (videos), so the next emerald shows 70 to 84 after the last one. Later than this there is just time to walk out. */
		const val NEXT_SPOT_TICKS = 90L
		private const val TAG_TICKS = 10L

		/** SkyHanni's length of the phase, 12 s; the same on the videos. */
		const val PHASE_TICKS = 240L

		/** Longer when the head cannot be read. */
		private const val UNSEEN_TICKS = 10L

		/** After the last strike, at 205 to 212 ticks; the glyphs were back at 231 to 236 (la). */
		private const val OPEN_TICKS = 215L
		private const val LIMIT_TICKS = 400L

		private const val LIGHTNING = "e1b1bfb536b6416b26a283d2d8ad4b1771bbe5b76896e2727d5e833bc894982d"

		/** Its friendly and its hostile head (SkyHanni). */
		private val OTHERS = listOf("7aea6251", "8f9ede97")

		fun isStriking(texture: String?): Boolean = texture == LIGHTNING

		/** One of its three heads. */
		fun isHead(texture: String): Boolean = texture == LIGHTNING || OTHERS.any(texture::startsWith)
	}
}
