package de.xclipsen.ircbridge.spotfarm

/**
 * The bot's clicks until the server has answered them (docs/spot-farming-one-hit.md, part B): every kill, survival and
 * dropped click is resolved here, so a kill counts after the bot has turned to the next mob, a hit that landed on
 * another mob is booked on that mob, and a click that never went out counts for nothing. Kill credit, the hop-streak
 * reset, the kill limit and the stats all follow its [Resolution]s.
 *
 * 1. [click]: the bot queued a click on its target (it goes out with the next tick's key handling).
 * 2. [sent] or [dropped]: the attack guard decided on the fresh crosshair when the click was consumed: sent with the
 *    entity actually under the crosshair (it may be another farm mob than the target), or dropped (no packet). A click
 *    the guard never saw within [QUEUE_TIMEOUT_MS] is dropped as well.
 * 3. [resolve] every tick: a mob with a sent hit that is dead now is a [Outcome.KILL] (once per mob; [Resolution.firstHitKill]
 *    when it died within the window of our first hit on it, a one-hit kill); a mob still alive when the window of our
 *    first hit ran out is a [Outcome.FIRST_SURVIVED], when the window of our latest hit ran out a [Outcome.SURVIVED].
 *    A mob dying up to [CREDIT_MS] after our latest hit is still ours (a slow death notice); later it is forgotten.
 *
 * The window scales with the ping ([windowMs]). Pure: time and the mobs' state are passed in.
 */
class SpotFarmPendingHits {
	enum class Outcome {
		/** The mob died with a hit of ours pending or recent. */
		KILL,
		/** The mob outlived the window of our first hit on it (one-hit detection, [SpotFarmOneHit]). */
		FIRST_SURVIVED,
		/** The mob outlived the window of our latest hit on it: a follow-up hit may go out. */
		SURVIVED,
		/** A click never went out: the guard objected or never saw it. */
		DROPPED,
	}

	/** One answered click or mob: [id] is the mob the hit landed on (or the target of a dropped click). */
	class Resolution(
		val outcome: Outcome,
		val id: Int,
		val ruleId: String,
		val label: String,
		/** KILL: the mob died within the window of our first hit (one hit). */
		val firstHitKill: Boolean = false,
		/** Our sent hits on the mob. */
		val hits: Int = 0,
		/** When our first hit on the mob went out (0 for a dropped click). */
		val firstHitMs: Long = 0L,
		/** The mob's last known feet position. */
		val x: Double = 0.0,
		val y: Double = 0.0,
		val z: Double = 0.0,
		/** DROPPED: why the guard objected (or that it never saw the click). */
		val why: String = "",
	)

	/** The state of a mob the hits ask about: dead (or gone) or alive at a position. */
	fun interface Mobs {
		/** False when the mob is dead or gone; else true with its feet position written into [out] (x, y, z). */
		fun alive(id: Int, out: DoubleArray): Boolean
	}

	private class Queued(val tick: Long, val ms: Long, val targetId: Int, val ruleId: String, val label: String)

	private class MobHits(val id: Int, var ruleId: String, var label: String, val firstMs: Long) {
		var lastMs = firstMs
		var hits = 0
		var firstResolved = false
		var lastResolved = false
		var x = 0.0
		var y = 0.0
		var z = 0.0
	}

	private val queued = ArrayDeque<Queued>()
	private val mobs = LinkedHashMap<Int, MobHits>()
	/** Mobs whose entry the credit time ended, with their hits: hit again, their next hit is no first hit. */
	private val earlier = LinkedHashMap<Int, Int>()
	private val position = DoubleArray(3)

	/** Mobs with hits of ours awaiting an answer or still within the credit time. */
	val size: Int
		get() = mobs.size

	/** Clicks the guard has not decided on yet. */
	val queuedClicks: Int
		get() = queued.size

	/** The bot queued a click on [targetId] (rule [ruleId], [label]) in [tick]. */
	fun click(tick: Long, nowMs: Long, targetId: Int, ruleId: String, label: String) {
		queued.addLast(Queued(tick, nowMs, targetId, ruleId, label))
		while (queued.size > MAX_QUEUED) queued.removeFirst()
	}

	/**
	 * The guard let the click of [tick] go out with mob [hitId] under the crosshair ([ruleId] and [label] its rule, at
	 * [x], [y], [z]). Returns false when no click of that tick was queued.
	 */
	fun sent(tick: Long, nowMs: Long, hitId: Int, ruleId: String, label: String, x: Double, y: Double, z: Double): Boolean {
		queued.firstOrNull { it.tick == tick }?.let(queued::remove) ?: return false
		val mob = mobs.getOrPut(hitId) {
			MobHits(hitId, ruleId, label, nowMs).also { fresh ->
				earlier.remove(hitId)?.let { hits ->
					fresh.hits = hits
					fresh.firstResolved = true
				}
			}
		}
		mob.ruleId = ruleId
		mob.label = label
		mob.hits++
		mob.lastMs = nowMs
		mob.lastResolved = false
		mob.x = x
		mob.y = y
		mob.z = z
		while (mobs.size > MAX_MOBS) mobs.remove(mobs.keys.first())
		return true
	}

	/** The guard dropped the click of [tick] ([why]); a [Outcome.DROPPED] resolution, or null when none was queued. */
	fun dropped(tick: Long, why: String): Resolution? {
		val click = queued.firstOrNull { it.tick == tick } ?: return null
		queued.remove(click)
		return Resolution(Outcome.DROPPED, click.targetId, click.ruleId, click.label, why = why)
	}

	/** Whether a hit of ours on [id] still awaits its answer (the latest hit's window is open). */
	fun pending(id: Int): Boolean = mobs[id]?.let { !it.lastResolved } == true

	/** Our sent hits on [id] so far (0 when none or forgotten). */
	fun hitsOn(id: Int): Int = mobs[id]?.hits ?: 0

	/** Whether [id] has hits of ours that the credit time still covers. */
	fun knows(id: Int): Boolean = mobs.containsKey(id)

	/** Answers what is due at [nowMs] with the hit window [windowMs]; [mobs] tells dead from alive. */
	fun resolve(nowMs: Long, windowMs: Long, mobs: Mobs): List<Resolution> {
		var out: ArrayList<Resolution>? = null
		fun add(resolution: Resolution) {
			(out ?: ArrayList<Resolution>(4).also { out = it }).add(resolution)
		}
		while (queued.isNotEmpty() && nowMs - queued.first().ms > QUEUE_TIMEOUT_MS) {
			val click = queued.removeFirst()
			add(Resolution(Outcome.DROPPED, click.targetId, click.ruleId, click.label, why = "the click never went out"))
		}
		val iterator = this.mobs.values.iterator()
		while (iterator.hasNext()) {
			val mob = iterator.next()
			if (!mobs.alive(mob.id, position)) {
				iterator.remove()
				add(
					Resolution(
						Outcome.KILL, mob.id, mob.ruleId, mob.label, firstHitKill = !mob.firstResolved && nowMs - mob.firstMs <= windowMs,
						hits = mob.hits, firstHitMs = mob.firstMs, x = mob.x, y = mob.y, z = mob.z,
					),
				)
				continue
			}
			mob.x = position[0]
			mob.y = position[1]
			mob.z = position[2]
			if (!mob.firstResolved && nowMs - mob.firstMs > windowMs) {
				mob.firstResolved = true
				add(Resolution(Outcome.FIRST_SURVIVED, mob.id, mob.ruleId, mob.label, hits = mob.hits, firstHitMs = mob.firstMs, x = mob.x, y = mob.y, z = mob.z))
			}
			if (!mob.lastResolved && nowMs - mob.lastMs > windowMs) {
				mob.lastResolved = true
				add(Resolution(Outcome.SURVIVED, mob.id, mob.ruleId, mob.label, hits = mob.hits, firstHitMs = mob.firstMs, x = mob.x, y = mob.y, z = mob.z))
			}
			if (nowMs - mob.lastMs > CREDIT_MS) {
				iterator.remove()
				earlier.remove(mob.id)
				earlier[mob.id] = mob.hits
				while (earlier.size > MAX_EARLIER) earlier.remove(earlier.keys.first())
			}
		}
		return out ?: emptyList()
	}

	fun clear() {
		queued.clear()
		mobs.clear()
		earlier.clear()
	}

	/** For `/xclipsen dev spotfarm status`: the mobs with pending or recent hits. */
	fun statusText(nowMs: Long): String =
		if (mobs.isEmpty() && queued.isEmpty()) {
			"none"
		} else {
			buildString {
				if (queued.isNotEmpty()) append(queued.size).append(" click(s) at the guard; ")
				append(mobs.values.joinToString(", ") { "${it.label} id=${it.id} hits=${it.hits} ${nowMs - it.lastMs} ms${if (it.lastResolved) "" else " pending"}" })
			}
		}

	companion object {
		/**
		 * The hit window: this plus [PING_FACTOR] times the ping and [FRAME_FACTOR] times the frame time, within
		 * [MIN_WINDOW_MS]..[MAX_WINDOW_MS].
		 */
		const val BASE_WINDOW_MS = 150L
		const val PING_FACTOR = 2.0
		/** The client reads packets once per frame: at low frame rates a death notice waits up to a frame or two. */
		const val FRAME_FACTOR = 2.0
		const val MIN_WINDOW_MS = 250L
		const val MAX_WINDOW_MS = 1_500L
		/** A mob dying this long after our latest hit on it is still our kill (a death notice may come late). */
		const val CREDIT_MS = 3_000L
		/** A queued click the guard has not seen after this long never went out. */
		const val QUEUE_TIMEOUT_MS = 400L
		private const val MAX_QUEUED = 8
		private const val MAX_MOBS = 64
		private const val MAX_EARLIER = 256

		/**
		 * How long a hit waits for its answer at [pingMs] and a frame time of [frameMs] (the server's death notice: a
		 * round trip, a tick or two, and the frame that reads it).
		 */
		fun windowMs(pingMs: Int, frameMs: Int = 0): Long =
			(BASE_WINDOW_MS + PING_FACTOR * pingMs.coerceAtLeast(0) + FRAME_FACTOR * frameMs.coerceAtLeast(0)).toLong()
				.coerceIn(MIN_WINDOW_MS, MAX_WINDOW_MS)
	}
}

/**
 * One-hit detection per mob rule (decision 17): every rule starts as a one-hit rule; one whose mobs survive our first
 * hit [survivalsToMulti] times among the last [window] first hits is fought as a multi-hit rule (spacing, CPS), and
 * turns one-hit again after [killsToOneHit] one-hit kills in a row. Fed by [SpotFarmPendingHits]: one-hit kills and
 * first-hit survivals. Reset on stop and world change. No setting. Pure.
 */
class SpotFarmOneHit(
	private val survivalsToMulti: Int = SURVIVALS_TO_MULTI,
	private val killsToOneHit: Int = KILLS_TO_ONE_HIT,
	private val window: Int = WINDOW,
) {
	private class Rule {
		var oneHit = true
		/** The last first-hit outcomes, true for a one-hit kill. */
		val outcomes = ArrayDeque<Boolean>()
		var killStreak = 0
		var kills = 0
		var survivals = 0
	}

	private val rules = HashMap<String, Rule>()

	/**
	 * Whether mobs of rule [ruleId] are fought as one-hit kills (every unknown rule is); the slayer's own boss and
	 * minibosses ([MULTI_HIT_PREFIX]) never are.
	 */
	fun isOneHit(ruleId: String): Boolean = !ruleId.startsWith(MULTI_HIT_PREFIX) && (rules[ruleId]?.oneHit ?: true)

	/**
	 * Records our first hit on a mob of rule [ruleId]: [oneHitKill] true when it died of it, false when it survived.
	 * Returns true when the rule changed between one-hit and multi-hit.
	 */
	fun record(ruleId: String, oneHitKill: Boolean): Boolean {
		if (ruleId.startsWith(MULTI_HIT_PREFIX)) return false
		val rule = rules.getOrPut(ruleId, ::Rule)
		if (oneHitKill) rule.kills++ else rule.survivals++
		rule.outcomes.addLast(oneHitKill)
		while (rule.outcomes.size > window) rule.outcomes.removeFirst()
		rule.killStreak = if (oneHitKill) rule.killStreak + 1 else 0
		if (rule.oneHit && rule.outcomes.count { !it } >= survivalsToMulti) {
			rule.oneHit = false
			rule.outcomes.clear()
			return true
		}
		if (!rule.oneHit && rule.killStreak >= killsToOneHit) {
			rule.oneHit = true
			rule.outcomes.clear()
			return true
		}
		return false
	}

	fun clear() = rules.clear()

	/** For `/xclipsen dev spotfarm status`: each rule's state with [label] naming it. */
	fun statusText(label: (String) -> String): String =
		if (rules.isEmpty()) {
			"every rule one-hit (nothing seen yet)"
		} else {
			rules.entries.joinToString(", ") { (id, rule) ->
				"${label(id)}: ${if (rule.oneHit) "one-hit" else "multi-hit"} (${rule.kills} one-hit kills, ${rule.survivals} survived, streak ${rule.killStreak})"
			}
		}

	companion object {
		const val SURVIVALS_TO_MULTI = 2
		const val KILLS_TO_ONE_HIT = 3
		/** Rule ids of the slayer's synthetic rules ([SpotFarmSlayer]): always multi-hit fights with spacing. */
		const val MULTI_HIT_PREFIX = "slayer:"
		const val WINDOW = 6
	}
}

/**
 * Cleave (decision 23): our hit also hurts matching mobs close beside its target. A hit marks a zone of [radius] blocks
 * around the target for [windowMs]: a matching mob that dies inside a zone while it lasts is our kill
 * (`KILL … (cleave)`), and a mob inside one counts as hurt by us in [SpotFarmContest] (so a cleaved neighbour is never
 * marked contested). The target choice gives candidates with matching neighbours within [BONUS_RADIUS] a bonus
 * ([bonus]). Pure.
 */
class SpotFarmCleave(private val radius: Double = CREDIT_RADIUS) {
	private class Zone(val targetId: Int, val x: Double, val y: Double, val z: Double, val untilMs: Long)

	private val zones = ArrayDeque<Zone>()

	/** Our hit on [targetId] at [x], [y], [z] went out at [nowMs]; its zone lasts [windowMs]. */
	fun onHit(targetId: Int, x: Double, y: Double, z: Double, nowMs: Long, windowMs: Long) {
		zones.addLast(Zone(targetId, x, y, z, nowMs + windowMs))
		while (zones.size > MAX_ZONES) zones.removeFirst()
	}

	/** Whether a mob (not the hit target itself) at [x], [y], [z] lies in a live zone at [nowMs]. */
	fun claims(id: Int, x: Double, y: Double, z: Double, nowMs: Long): Boolean {
		for (zone in zones) {
			if (zone.untilMs < nowMs || zone.targetId == id) continue
			val dx = x - zone.x
			val dy = y - zone.y
			val dz = z - zone.z
			if (dx * dx + dy * dy + dz * dz <= radius * radius) return true
		}
		return false
	}

	fun prune(nowMs: Long) {
		zones.removeAll { it.untilMs < nowMs }
	}

	fun clear() = zones.clear()

	val size: Int
		get() = zones.size

	companion object {
		/** Cleave's reach around the hit target, generous (Hypixel's Cleave VI reaches about 5 blocks). */
		const val CREDIT_RADIUS = 4.5
		/** Neighbours this close count for the target choice's bonus (the low tiers' reach). */
		const val BONUS_RADIUS = 3.3
		/** A zone outlives the hit window by this much: a neighbour's death is seen on the next scan. */
		const val SCAN_SLACK_MS = 400L
		/** Bonus per neighbour in blocks of the target choice, for at most [MAX_BONUS_NEIGHBOURS]. */
		const val BONUS_PER_NEIGHBOUR = 1.5
		const val MAX_BONUS_NEIGHBOURS = 3
		private const val MAX_ZONES = 16

		/** The target choice's bonus (blocks) for [neighbours] matching mobs within [BONUS_RADIUS]. */
		fun bonus(neighbours: Int): Double = neighbours.coerceIn(0, MAX_BONUS_NEIGHBOURS) * BONUS_PER_NEIGHBOUR
	}
}
