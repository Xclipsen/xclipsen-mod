package de.xclipsen.ircbridge.hideonleaf

/**
 * Deflect and hit counter of the Hideonleaf fight (pure, unit-tested). The chat line "Hideonleaf throws the bullet
 * back!" follows every return of the bullet to the shulker, also the one after a hit on the player (Hypixel sends the
 * bullet home either way and reuses it), so it counts rallies, not deflects. This counts by the bullet itself: a
 * bullet that approached the eyes, was clicked during that approach and then turns back to the shulker for
 * [REVERSE_TICKS] ticks is a clean deflect, unless the player took a hit from it ([observeTick]: a health drop or the
 * start of levitation with that bullet within [HIT_NEAR] of the eyes in the last [HIT_WINDOW] ticks, or at the closest
 * point of a turn not yet confirmed) within [HIT_BEFORE_TICKS] before the turn or [CONFIRM_TICKS] after it (then it is
 * a return after a hit).
 *
 * Per tick: [observe] for every tracked bullet, [onClick] for a bot click on one, then [observeTick] once, which
 * returns the events of the tick (a reused list, valid until the next call).
 */
internal class HideonleafDeflects {
	enum class Kind {
		/** Turned back after our click with no hit: a clean deflect (counted in [deflects]). */
		DEFLECT,
		/** Turned back after it hit the player (the hit itself is counted as [HIT]). */
		HIT_RETURN,
		/** Turned back without a click of ours during its approach (another player's deflect, or a stray turn). */
		UNCLICKED,
		/** The player took a hit from a bullet (counted in [hits]). */
		HIT,
	}

	/**
	 * [eyeFrom]/[eyeTo]: eye distance just before and on the first tick of the turn ([HIT]: the nearest bullet's distance
	 * both); [closest]: nearest approach; [healthFrom]/[healthTo] and [levitation] describe a [HIT].
	 */
	data class Event(
		val kind: Kind,
		val bulletId: Int,
		val tick: Long,
		val eyeFrom: Double,
		val eyeTo: Double,
		val closest: Double,
		val healthFrom: Float = Float.NaN,
		val healthTo: Float = Float.NaN,
		val levitation: Boolean = false,
	)

	private class Track(var lastEye: Double) {
		var seenTick = 0L
		var approaching = false
		var clicked = false
		var minEye = Double.MAX_VALUE
		var backTicks = 0
		var turnFrom = 0.0
		var turnTo = 0.0
	}

	private class Turn(val id: Int, val tick: Long, val eyeFrom: Double, val eyeTo: Double, val closest: Double, val clicked: Boolean) {
		var hit = false
	}

	private val tracks = HashMap<Int, Track>()
	private val turns = ArrayList<Turn>()
	private val events = ArrayList<Event>()
	private val nearTick = LongArray(HIT_WINDOW) { Long.MIN_VALUE }
	private val nearEye = DoubleArray(HIT_WINDOW)
	private val nearId = IntArray(HIT_WINDOW)
	private var lastHealth = Float.NaN
	private var lastLevitating = false
	private var lastHitTick = Long.MIN_VALUE
	private var lastHitBullet = -1

	/** Clean deflects of the running fight. */
	var deflects = 0
		private set

	/** Bullet hits on the player in the running fight. */
	var hits = 0
		private set

	/** A new engagement (fight start or re-entry): bullets and the health baseline start over, the counts stay. */
	fun resetTracks() {
		tracks.clear()
		turns.clear()
		nearTick.fill(Long.MIN_VALUE)
		lastHealth = Float.NaN
		lastLevitating = false
		lastHitTick = Long.MIN_VALUE
		lastHitBullet = -1
	}

	/** A new fight: also the counts start over. */
	fun resetFight() {
		resetTracks()
		deflects = 0
		hits = 0
	}

	/**
	 * Bullet [id] at [eye] blocks from the eyes in [tick]; [back]: its motion flies back to the shulker
	 * ([HideonleafIntercept.returning]).
	 */
	fun observe(tick: Long, id: Int, eye: Double, back: Boolean) {
		val slot = (tick % HIT_WINDOW).toInt()
		if (nearTick[slot] != tick) {
			nearTick[slot] = tick
			nearEye[slot] = Double.MAX_VALUE
			nearId[slot] = -1
		}
		if (eye < nearEye[slot]) {
			nearEye[slot] = eye
			nearId[slot] = id
		}
		val track = tracks[id]
		if (track == null) {
			tracks[id] = Track(eye).also { it.seenTick = tick }
			return
		}
		track.seenTick = tick
		if (back) {
			if (track.approaching) {
				track.backTicks++
				if (track.backTicks == 1) {
					track.turnFrom = track.lastEye
					track.turnTo = eye
				}
				if (track.backTicks >= REVERSE_TICKS) {
					turns += Turn(id, tick, track.turnFrom, track.turnTo, track.minEye, track.clicked)
					track.approaching = false
					track.clicked = false
					track.backTicks = 0
				}
			}
		} else {
			track.backTicks = 0
			if (eye < track.lastEye - MOTION_EPSILON) {
				if (!track.approaching) {
					track.approaching = true
					track.clicked = false
					track.minEye = eye
				}
				track.minEye = minOf(track.minEye, eye)
			} else if (track.approaching && eye > track.minEye + PASS_MARGIN) {
				// Passed the player (or turned away) without flying back: this approach is over.
				track.approaching = false
				track.clicked = false
			}
		}
		track.lastEye = eye
	}

	/** A bot click went out at bullet [id] (during its approach: the deflect is ours). */
	fun onClick(id: Int) {
		val track = tracks[id] ?: return
		if (track.approaching) track.clicked = true
	}

	/** End of [tick] with the player's [health] and [levitating]: the hits and the resolved turns of this tick. */
	fun observeTick(tick: Long, health: Float, levitating: Boolean): List<Event> {
		events.clear()
		val iterator = tracks.values.iterator()
		while (iterator.hasNext()) if (iterator.next().seenTick != tick) iterator.remove()
		val damaged = !lastHealth.isNaN() && health < lastHealth - HEALTH_EPSILON
		val levitated = levitating && !lastLevitating
		if (damaged || levitated) {
			var nearest = Double.MAX_VALUE
			var nearestBullet = -1
			for (slot in 0 until HIT_WINDOW) {
				if (nearTick[slot] < tick - (HIT_WINDOW - 1) || nearTick[slot] > tick) continue
				if (nearEye[slot] < nearest) {
					nearest = nearEye[slot]
					nearestBullet = nearId[slot]
				}
			}
			// A hit that shows only after the turn (its packet late): the turned bullet was near at its closest.
			for (turn in turns) {
				if (turn.closest < nearest) {
					nearest = turn.closest
					nearestBullet = turn.id
				}
			}
			if (nearest <= HIT_NEAR) {
				hits++
				lastHitTick = tick
				lastHitBullet = nearestBullet
				for (turn in turns) if (turn.id == nearestBullet) turn.hit = true
				events += Event(Kind.HIT, nearestBullet, tick, nearest, nearest, nearest, if (damaged) lastHealth else health, health, levitated && !damaged)
			}
		}
		if (!health.isNaN()) lastHealth = health
		lastLevitating = levitating
		val turnIterator = turns.iterator()
		while (turnIterator.hasNext()) {
			val turn = turnIterator.next()
			val hitBefore = lastHitBullet == turn.id && turn.tick - lastHitTick in 0..HIT_BEFORE_TICKS
			val kind = when {
				turn.hit || hitBefore -> Kind.HIT_RETURN
				tick < turn.tick + CONFIRM_TICKS -> continue
				turn.clicked -> Kind.DEFLECT
				else -> Kind.UNCLICKED
			}
			if (kind == Kind.DEFLECT) deflects++
			events += Event(kind, turn.id, turn.tick, turn.eyeFrom, turn.eyeTo, turn.closest)
			turnIterator.remove()
		}
		return events
	}

	/**
	 * The fight ends now (a win comes right after the last deflect): open turns resolve at once, without waiting the rest
	 * of [CONFIRM_TICKS] for a hit.
	 */
	fun flush(): List<Event> {
		events.clear()
		for (turn in turns) {
			val hitBefore = lastHitBullet == turn.id && turn.tick - lastHitTick in 0..HIT_BEFORE_TICKS
			val kind = when {
				turn.hit || hitBefore -> Kind.HIT_RETURN
				turn.clicked -> Kind.DEFLECT
				else -> Kind.UNCLICKED
			}
			if (kind == Kind.DEFLECT) deflects++
			events += Event(kind, turn.id, turn.tick, turn.eyeFrom, turn.eyeTo, turn.closest)
		}
		turns.clear()
		return events
	}

	companion object {
		/** Ticks in a row the bullet must fly back to the shulker before it counts as turned. */
		const val REVERSE_TICKS = 2
		/** Ticks after the turn a hit packet may still arrive before the turn counts as a clean deflect. */
		const val CONFIRM_TICKS = 3
		/** A hit of the same bullet at most this many ticks before the turn makes it a return after a hit (log: 2). */
		const val HIT_BEFORE_TICKS = 8
		/** A bullet within this of the eyes in the last [HIT_WINDOW] ticks caused a health drop or levitation. */
		const val HIT_NEAR = 1.5
		const val HIT_WINDOW = 3
		/** Receding this far past its closest approach without flying back ends the approach (it passed the player). */
		const val PASS_MARGIN = 1.0
		private const val MOTION_EPSILON = 0.005
		private const val HEALTH_EPSILON = 0.01f
	}
}
