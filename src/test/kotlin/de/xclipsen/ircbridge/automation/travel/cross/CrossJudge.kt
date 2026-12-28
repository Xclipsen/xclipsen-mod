package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkCells
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Input
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot

/** Something a player would not do: [kind] (what it looks like), [cause] (why, as far as the walk shows it), [place] (what the way does there). */
internal class CrossFinding(val kind: String, val cause: String, val place: String, val floor: String, val tick: Int, val x: Double, val y: Double, val z: Double, val amount: Double)

/**
 * Looks through a walk for everything that does not look like a player: stutter up and down and to and fro, needless slowing,
 * going up on the way down, jumps where the body steps up, standing, plans, falls, harm, keys and camera. The way that was
 * planned says what the ground asked for; only what goes beyond it counts.
 */
internal class CrossJudge(private val world: BlockWorld, private val track: CrossTrack, private val autostep: Boolean) {
	private val ticks = track.ticks
	private val run = track.run
	val found = ArrayList<CrossFinding>()
	/** Every up and down of half a block and more within a second, asked for or not. */
	var swings = 0
		private set
	/** The sprint jumps on ground the way only walks over: each from the tick that leaves the ground to the one that lands. */
	val sprintJumps: List<IntRange> = (1 until ticks.size).filter { ticks[it].keys.jump() && ticks[it].keys.forward() && ticks[it].sprinting && !ticks[it].ground && ticks[it - 1].ground }
		.map { from -> from..((from until ticks.size).firstOrNull { ticks[it].ground } ?: (ticks.size - 1)) }.filterNot(::isPlannedJump)

	/** First tick of the first leg and the last one before the coasting. */
	private val begin = track.legs.firstOrNull()?.from ?: 0
	private val end = (track.legs.lastOrNull()?.to ?: 0).coerceAtMost(ticks.size) - 1

	fun judge(): List<CrossFinding> {
		if (end - begin < 5) return found
		bobbing()
		toAndFro()
		dips()
		down()
		jumps()
		rows()
		standing()
		plans()
		falls()
		harm()
		keys()
		view()
		return found
	}

	/** What belongs together: findings at most [TOGETHER] ticks apart, named after the first one that is no mere sign of another. */
	class Incident(val root: CrossFinding, val kinds: List<String>, val lost: Double, val length: Int)

	fun incidents(): List<Incident> {
		val sorted = found.sortedBy { it.tick }
		val groups = ArrayList<ArrayList<CrossFinding>>()
		for (finding in sorted) {
			val open = groups.lastOrNull()
			if (open != null && finding.tick - open.last().tick <= TOGETHER) open += finding else groups += arrayListOf(finding)
		}
		return groups.map { group ->
			val root = group.firstOrNull { it.kind !in SIGNS } ?: group.first()
			val span = (group.first().tick - 2).coerceAtLeast(begin)..(group.last().tick + TOGETHER).coerceAtMost(end)
			Incident(root, group.map { it.kind }.distinct(), span.sumOf { i -> ticks[i].speed.let { if (it.isNaN()) 0.0 else maxOf(0.0, 1.0 - it / run) } }, group.last().tick - group.first().tick)
		}
	}

	private fun add(kind: String, cause: String, tick: Int, amount: Double, place: String = place(tick)) {
		val at = ticks[tick.coerceIn(0, ticks.size - 1)]
		found += CrossFinding(kind, cause, place, at.floor, tick, at.x, at.y, at.z, amount)
	}

	private fun place(tick: Int): String {
		val at = ticks[tick.coerceIn(0, ticks.size - 1)]
		return at.way?.shape(world, at.along) ?: "no way"
	}

	/** The walker's last event of these kinds in the [back] ticks before [tick], as its cause. */
	private fun event(tick: Int, back: Int, vararg kinds: String): CrossTrack.Event? = track.events.lastOrNull { it.tick <= tick + 1 && it.tick >= tick - back && it.kind in kinds }

	private fun afterWarp(tick: Int, back: Int): Boolean = (maxOf(0, tick - back)..tick).any { ticks[it].landed }
	private fun warping(tick: Int): Boolean = ticks[tick].phase == "WARPING"

	/** Why the walker planned again, without places and numbers. */
	private fun reason(detail: String): String = detail.replace(Regex("\\(.*?\\)"), "").replace(Regex(" (at|to|by|towards) .*"), "").replace(Regex("[-0-9.,]+"), "").trim()

	// ── Stutter ─────────────────────────────────────────────────────────

	/** The height goes one way and back within a second although the way does not. */
	private fun bobbing() {
		// Turning points of the height, those smaller than SWING left out.
		val turns = ArrayList<Int>()
		var low = begin
		var high = begin
		var rising: Boolean? = null
		for (i in begin + 1..end) {
			if (ticks[i].landed) {
				turns.clear()
				low = i
				high = i
				rising = null
				continue
			}
			if (ticks[i].y > ticks[high].y) high = i
			if (ticks[i].y < ticks[low].y) low = i
			if (rising != false && ticks[high].y - ticks[i].y >= SWING) {
				turns += high
				rising = false
				low = i
				swing(turns, i)
			} else if (rising != true && ticks[i].y - ticks[low].y >= SWING) {
				turns += low
				rising = true
				high = i
				swing(turns, i)
			}
		}
	}

	/** The last turning point, reached at [now] again from the other side: up and down again or down and up again. */
	private fun swing(turns: List<Int>, now: Int) {
		val top = turns.last()
		val up = ticks[now].y < ticks[top].y
		// Back to when the body was last at this height before the turn.
		var from = top
		while (from > begin && top - from < SWING_TICKS && !ticks[from].landed && (if (up) ticks[from].y > ticks[top].y - SWING else ticks[from].y < ticks[top].y + SWING)) from--
		if (now - from > SWING_TICKS || ticks[from].landed || (if (up) ticks[from].y > ticks[top].y - SWING else ticks[from].y < ticks[top].y + SWING)) return
		swings++
		val way = ticks[top].way ?: return
		val s0 = ticks[from].takeIf { it.way === way }?.along ?: (ticks[top].along - 1.0)
		val s1 = ticks[now].takeIf { it.way === way }?.along ?: (ticks[top].along + 1.0)
		var asked = way.asks(up, minOf(s0, s1) - ROOM, maxOf(s0, s1) + ROOM, SWING - 0.05)
		// A new goal or plan in between: each half belongs to the way of its time.
		val next = ticks[now].way
		if (!asked && next != null && next !== way) {
			val first = way.swings(s0 - ROOM, ticks[top].along + ROOM)
			val second = next.swings(ticks[now].along - 2 * ROOM, ticks[now].along + ROOM)
			asked = (if (up) first.first else first.second) >= SWING - 0.05 && (if (up) second.second else second.first) >= SWING - 0.05
		}
		val jumped = (maxOf(begin, from - 1)..top).any { ticks[it].keys.jump() }
		if (isJumping(top) || isJumping(now)) return
		val size = abs(ticks[top].y - ticks[now].y)
		if (asked && !(jumped && autostep)) return
		val beside = ticks[top].off
		val slope = way.ground(ticks[top].along + 4.0) - way.ground(ticks[top].along - 3.0)
		val going = if (slope <= -1.4) "on the way down" else if (slope >= 1.4) "on the way up" else "on the level"
		// Which half nobody asked for: the way up or the way down of it.
		val room = minOf(s0, s1) - ROOM to maxOf(s0, s1) + ROOM
		val (rise, fall) = way.swings(room.first, room.second)
		val lifted = rise < SWING - 0.05 || (up && fall >= SWING - 0.05 && rise < size - 0.3)
		val line = way.asks(up, room.first, room.second, SWING - 0.05, world) || way.lineRises(room.first, room.second, world) >= rise + SWING - 0.05
		val cause = when {
			jumped && warping(top) -> "jumps while a warp is prepared"
			jumped -> if (ticks[top].step < 1.0 && autostep) "jumps, the talisman is off after a sneak" else "jumps"
			afterWarp(from, 6) -> "lands from a warp beside the way's height"
			lifted && line && beside < 0.6 -> "the straightened line runs over a bump the planned cells go around"
			!up && line && beside < 0.6 -> "the straightened line climbs an edge beside the planned cells"
			lifted -> if (beside > 0.45) "lifted onto an edge beside the way" else "lifted onto an edge it brushes"
			beside > 0.6 -> "drops off beside the way and climbs back"
			else -> "drops where the way does not"
		}
		add("bob", "$cause, $going", top, size)
	}

	/** Forward, back, forward: the body turns round although the way does not. */
	private fun toAndFro() {
		var last = -100
		for (i in begin + TURN_SPAN..end - TURN_SPAN) {
			if (i - last < TURN_SPAN * 2) continue
			if ((i - TURN_SPAN..i + TURN_SPAN).any { ticks[it].landed }) continue
			val a = ticks[i - TURN_SPAN]
			val b = ticks[i]
			val c = ticks[i + TURN_SPAN]
			val ax = b.x - a.x
			val az = b.z - a.z
			val bx = c.x - b.x
			val bz = c.z - b.z
			val before = hypot(ax, az)
			val after = hypot(bx, bz)
			if (before < TURN_BLOCKS || after < TURN_BLOCKS) continue
			val angle = Math.toDegrees(acos(((ax * bx + az * bz) / (before * after)).coerceIn(-1.0, 1.0)))
			if (angle < TURN_ROUND) continue
			// A new goal, or a way that turns back itself.
			if (track.legs.any { it.from in i - 2 * TURN_SPAN..i + TURN_SPAN }) continue
			if (b.way != null && b.way === c.way && b.way.bend(b.along - 2.5, b.along + 2.5) > 100.0) continue
			last = i
			val plan = event(i + 2, 14, "REPLAN", "LEG")
			val cause = when {
				event(i, 12, "STALL") != null -> "backs off after a stall"
				plan?.kind == "LEG" -> "the next leg leads back"
				plan != null -> "a new plan leads back (${reason(plan.detail)})"
				afterWarp(i, 12) -> "overshoots or turns back after a warp"
				warping(i) -> "goes back to a warp's launch point"
				b.way != null && b.way.length - b.along < 3.0 -> "overshoots the goal and comes back"
				(i - TURN_SPAN..i + TURN_SPAN).any { ticks[it].pushes } -> "runs against something and back"
				b.way != null && b.way.bend(b.along - 3.0, b.along + 3.0) > 60.0 -> "overshoots a corner and comes back"
				else -> "turns back on the way"
			}
			add("to and fro", cause, i, after)
		}
	}

	/** The speed falls below half and comes back. */
	private fun dips() {
		var i = begin + 10
		while (i <= end) {
			val fast = (i - 10 until i).mapNotNull { ticks[it].speed.takeUnless(Double::isNaN) }.let { if (it.size < 6) 0.0 else it.sortedDescending()[2] }
			val speed = ticks[i].speed
			if (speed.isNaN() || fast < 0.65 * run || speed >= 0.5 * fast) {
				i++
				continue
			}
			var back = i
			while (back <= end && back - i <= DIP_TICKS && !(ticks[back].speed >= 0.8 * fast) && !ticks[back].landed) back++
			val recovered = back <= end && back - i <= DIP_TICKS && !ticks[back].landed
			if (!recovered) {
				i = back + 1
				continue
			}
			val lowest = (i until back).minByOrNull { ticks[it].speed.let { v -> if (v.isNaN()) 9.0 else v } } ?: i
			slowed(i, back, lowest, fast)
			i = back + 3
		}
	}

	private fun slowed(from: Int, to: Int, lowest: Int, fast: Double) {
		val at = ticks[lowest]
		val way = at.way ?: return
		if (track.legs.any { abs(it.from - from) < 14 }) return
		val span = from - 2..to
		val lost = span.sumOf { i -> ticks.getOrNull(i)?.speed?.let { if (it.isNaN()) 0.0 else maxOf(0.0, 1.0 - it / fast) } ?: 0.0 }
		fun most(test: (CrossTick) -> Boolean): Boolean = (from - 2..to - 1).count { test(ticks[it]) } * 2 >= to - from
		val planning = (from - 3..to).firstOrNull { ticks[it].phase == "REPLANNING" || ticks[it].phase == "SEARCHING" || ticks[it].phase == "SURVEYING" }
		val plan = event(to, to - from + 4, "REPLAN", "LEG")
		val bend = way.bend(ticks[from].along - 1.5, ticks[from].along + 3.0)
		val sneaks = (from - 2..to).any { ticks[it].keys.shift() }
		val nothing = most { it.keys == Input.EMPTY || !it.keys.forward() && !it.keys.backward() && !it.keys.left() && !it.keys.right() }
		val stop = way.range(at.along - 1.5, at.along + 3.0).any { way.kinds[it].toInt() != WalkCells.WALK }
		val rising = way.swings(ticks[from].along - 1.0, ticks[from].along + 2.5).first >= 0.9
		val cause = when {
			planning != null -> "keys up while it plans (${plan?.let { if (it.kind == "LEG") "next leg" else reason(it.detail) } ?: "?"})"
			event(to, to - from + 8, "STALL") != null -> "stall"
			(from - 2..to).any { warping(it) } -> if (sneaks) "sneaks for a warp" else "slows down for a warp"
			afterWarp(from, 8) -> "after a warp"
			(from - 2..to).any { ticks[it].wet } -> "water"
			at.floor in STICKY -> "sticky floor (${at.floor})"
			most { !it.ground } -> when {
				(from - 2..to).any { ticks[it].pushes } -> "hits the next step while still in the air"
				askedDown(from, to) -> "in the air on the way down"
				else -> "in the air after a bump"
			}
			sneaks -> if (bend > 50.0) "sneaks at an edge in a corner" else if (stop) "sneaks before a drop" else "sneaks at an edge"
			(from - 1..to).any { ticks[it].keys.jump() } -> "jumps"
			(from - 1..from + 2).any { it in 1..<ticks.size && ticks[it].pushes && maxOf(ticks[it].y, ticks[minOf(it + 1, end)].y) - ticks[it - 1].y in 0.05..1.3 } -> "more than one step in a tick"
			(from - 2..to).any { ticks[it].pushes } -> if (bend > 20.0) "runs into the wall in a corner" else if (rising) "runs into a step" else "runs into something"
			nothing -> if (stop) "keys up before a drop" else if (bend > 35.0) "keys up in a corner" else "keys up on a free way"
			most { it.keys.backward() } -> if (bend > 35.0) "brakes with S in a corner" else "brakes with S on a free way"
			bend > 50.0 -> "corner"
			else -> "slows down with W held"
		}
		// A sharp corner, a step or a drop costs everyone some speed: these are kept apart.
		val fair = cause == "corner" || cause == "water" || cause == "in the air on the way down" || cause == "more than one step in a tick" || cause.startsWith("sticky")
		add(if (fair) "slower" else "dip", cause, from, lost)
	}

	/** The body is in the air between these ticks because the way itself goes down from where it left the ground. */
	private fun askedDown(from: Int, to: Int): Boolean {
		// The last flight at or before [from] (which may be the landing), and the ground it left.
		var ground = from
		while (ground > begin && ground > from - 8 && ticks[ground].ground) ground--
		while (ground > begin && !ticks[ground].ground) ground--
		val way = ticks[ground].way ?: return false
		val until = ticks[to].takeIf { it.way === way }?.along ?: (ticks[ground].along + 6.0)
		return way.swings(ticks[ground].along - 1.5, until + 1.5).second >= 0.4
	}

	// ── Up and down ─────────────────────────────────────────────────────

	/** On the way down any tick that goes up, on ground the way only descends. */
	private fun down() {
		var last = -100
		for (i in begin + 1..end) {
			val at = ticks[i]
			val way = at.way ?: continue
			if (at.landed || at.speed.isNaN()) continue
			val before = ticks[i - 1]
			val (up, fall) = way.swings(at.along - 1.5, at.along + 3.5)
			if (up > 0.3 || fall < 1.4) continue
			val rises = at.y - before.y > 0.1
			val (dx, dz) = way.direction(at.along)
			val against = at.speed > 0.05 && (at.x - before.x) * dx + (at.z - before.z) * dz < -0.05
			if (!rises && !against || rises && isJumping(i)) continue
			val fresh = i - last > 10
			last = i
			if (!fresh) continue
			val jumped = (maxOf(begin, i - 3)..i).any { ticks[it].keys.jump() }
			val cause = when {
				rises && jumped -> "jumps"
				rises -> if (at.off > 0.45) "steps up beside the way" else "steps up"
				at.phase == "REPLANNING" || event(i, 12, "REPLAN") != null -> "goes back for a new plan"
				at.phase == Traveler.Phase.RESCUING.name -> "backs off"
				else -> "goes back"
			}
			add("down, but up or back", cause, i, if (rises) at.y - before.y else at.speed)
		}
	}

	/** With the talisman a step is never jumped. */
	private fun jumps() {
		if (!autostep) return
		for (i in begin + 1..end) {
			val at = ticks[i]
			if (!at.keys.jump() || ticks[i - 1].keys.jump() || !ticks[i - 1].ground || isJumping(i)) continue
			val way = at.way
			val rise = way?.let { it.ground(at.along + 1.2) - at.y } ?: 0.0
			val cause = when {
				way != null && way.range(at.along - 0.5, at.along + 1.6).any { it > 0 && way.kinds[it].toInt() == WalkCells.JUMP } -> "a planned jump"
				at.step < 1.0 -> "the talisman is off after a sneak"
				rise > 0.5 -> "a step the talisman takes"
				at.pushes || ticks[i - 1].pushes -> "pushes against something"
				else -> "nothing to jump at"
			}
			add("jump with autostep", cause, i, rise)
		}
	}

	/** In a sprint jump, or on the ground between two of them. */
	private fun isJumping(tick: Int): Boolean = sprintJumps.any { tick in it.first - 1..it.last }

	/** The way has a jump of its own where this flight goes, or it is a leap. */
	private fun isPlannedJump(flight: IntRange): Boolean {
		val at = ticks[flight.first]
		val way = at.way ?: return true
		if (at.phase == Traveler.Phase.MOVING.name) return true
		val to = ticks[flight.last].takeIf { it.way === way }?.along ?: (at.along + FLIGHT)
		return way.range(at.along - 0.5, maxOf(to, at.along + 1.1) + 0.5).any { it > 0 && way.kinds[it].toInt() == WalkCells.JUMP }
	}

	/** Sprint jumps come in rows and bring the body on faster than the run: a single one, or a row that does not, is none a player makes. */
	private fun rows() {
		var at = 0
		while (at < sprintJumps.size) {
			val from = at
			while (at + 1 < sprintJumps.size && sprintJumps[at + 1].first <= sprintJumps[at].last + 1) at++
			val row = sprintJumps[from].first..sprintJumps[at].last
			val gain = row.sumOf { i -> ticks[i].speed.let { if (it.isNaN()) 0.0 else it } } / (row.count() * run)
			if (at == from) add("sprint jump", "a single one", row.first, gain) else if (gain < 1.0) add("sprint jump", "a row slower than the run", row.first, gain)
			at++
		}
	}

	private fun falls() {
		var from = begin
		for (i in begin + 1..end) {
			if (ticks[i].landed) {
				from = i
				continue
			}
			if (!ticks[i].ground) continue
			val depth = ticks[from].y - ticks[i].y
			if (i - from > 1 && depth > 2.0) {
				val before = ticks[from]
				val way = before.way
				// The way comes down to here within reach of the flight, over the line of it or its cells; into water it goes on down with the stream.
				val line = ticks[i].way?.takeIf { ticks[i].off < 2.5 }?.let { it.ground(ticks[i].along) - ticks[i].y } ?: Double.NaN
				val planned = abs(line) < 1.3 || ticks[i].wet && line in 0.0..4.0 || way != null && way.range(before.along - 1.0, before.along + maxOf(4.0, (i - from) * run + 2.0)).any { cell ->
					abs(way.feet[cell] - ticks[i].y) < 1.3 && hypot(BlockPos.getX(way.cells[cell]) + 0.5 - ticks[i].x, BlockPos.getZ(way.cells[cell]) + 0.5 - ticks[i].z) < 2.5
				}
				// Down a planned drop, but a ledge beside its column ends it part way.
				val caught = way != null && way.range(before.along - 1.0, before.along + maxOf(4.0, (i - from) * run + 2.0)).any { cell ->
					way.kinds[cell].toInt() == WalkCells.DROP && way.feet[cell] < ticks[i].y && hypot(BlockPos.getX(way.cells[cell]) + 0.5 - ticks[i].x, BlockPos.getZ(way.cells[cell]) + 0.5 - ticks[i].z) < LEDGE
				}
				if (!planned && caught) {
					add("ledge", "a ledge part way down a planned drop", from, depth)
				} else if (!planned) {
					val sneaks = (maxOf(begin, from - 4)..from).any { ticks[it].keys.shift() }
					val cause = when {
						afterWarp(from, 10) -> "runs off an edge after a warp"
						before.phase == "REPLANNING" || before.phase == "SEARCHING" -> "slides off while it plans"
						before.phase == Traveler.Phase.RESCUING.name -> "backs off over an edge"
						before.phase == "WARPING" -> "runs off while a warp is prepared"
						sneaks -> "slips off although it sneaks"
						way != null && way.bend(before.along - 2.0, before.along + 2.0) > 35.0 -> "carried off in a corner"
						else -> "runs off an edge"
					}
					add("fall", cause, from, depth)
				}
			}
			from = i
		}
	}

	// ── Standing and plans ──────────────────────────────────────────────

	private fun standing() {
		var i = begin
		while (i <= end) {
			if (!(ticks[i].speed < STILL && ticks[i].ground)) {
				i++
				continue
			}
			var to = i
			while (to <= end && ticks[to].speed < STILL && ticks[to].ground) to++
			val length = to - i
			val leg = track.legs.lastOrNull { it.from <= i }
			val start = leg != null && i - leg.from < 4
			if (length >= if (start) START_TICKS else STAND_TICKS) {
				val phases = (i until to).groupingBy { ticks[it].phase }.eachCount().maxByOrNull { it.value }!!.key
				val plan = event(to, length + 6, "REPLAN", "LEG")
				val cause = when {
					start -> if ((i until to).count { ticks[it].phase != "WALKING" } * 2 > length) "plans before the first step" else "turns before the first step"
					phases == "REPLANNING" || phases == "SEARCHING" -> "plans (${plan?.let { if (it.kind == "LEG") "next leg" else reason(it.detail) } ?: "?"})"
					phases == "WARPING" -> if (ticks[i].keys.shift()) "sneaks for a warp" else "waits for a warp"
					phases == Traveler.Phase.RESCUING.name -> "backs off"
					ticks[(i + to) / 2].keys.shift() -> "sneaks at an edge and gets nowhere"
					ticks[(i + to) / 2].pushes -> "pushes against something"
					ticks[(i + to) / 2].keys == Input.EMPTY -> "keys up"
					else -> "keys down, does not move"
				}
				val burns = (i until to).any { ticks[it].hurt } || ticks[i].harm < 0.35
				add("stand", if (burns) "$cause, in or beside fire or lava" else cause, i, length.toDouble())
			}
			i = to
		}
	}

	private fun plans() {
		for (event in track.events) {
			if (event.tick !in begin..end) continue
			val tick = event.tick.coerceAtMost(end)
			val at = ticks[tick]
			when (event.kind) {
				"REPLAN" -> {
					val leg = track.legs.lastOrNull { it.from <= event.tick } ?: continue
					if (event.tick - leg.from <= 2) continue
					val left = hypot(leg.goal.x + 0.5 - at.x, leg.goal.z + 0.5 - at.z)
					add(if (left < LATE_BLOCKS) "late plan" else "plan", reason(event.detail), tick, 1.0)
				}
				"STALL" -> add("stall", if (at.keys.shift()) "sneaks" else if (at.pushes) "pushes" else "else", tick, 1.0)
				"PAD" -> add("pad", event.detail, tick, 1.0)
				"CLICK" -> if (event.detail == "no target" || event.detail == "blocked") add("missed warp", event.detail, tick, 1.0)
				"WARP", "AOTV" -> if (event.detail.startsWith("elsewhere")) add("missed warp", "landed elsewhere", tick, 1.0) else if (event.detail.startsWith("cancelled missed")) add("missed warp", "ran past the launch point", tick, 1.0)
			}
		}
	}

	private fun harm() {
		episodes({ it.hurt }) { from, to -> add("harm", "in it (${ticks[from].phase.lowercase()})", from, (to - from).toDouble()) }
		episodes({ !it.hurt && it.harm < 0.3 }) { from, to -> add("beside harm", "closer than 0.3 blocks", from, (to - from).toDouble()) }
		episodes({ it.wet }) { from, to -> if (to - from >= 5) add("water", "in it", from, (to - from).toDouble()) }
	}

	private inline fun episodes(test: (CrossTick) -> Boolean, action: (Int, Int) -> Unit) {
		var i = begin
		while (i <= end) {
			if (!test(ticks[i])) {
				i++
				continue
			}
			val from = i
			var last = i
			while (i <= end && i - last <= 5) {
				if (test(ticks[i])) last = i
				i++
			}
			action(from, last + 1)
		}
	}

	// ── Keys and camera ─────────────────────────────────────────────────

	private fun keys() {
		var last = -100
		val changes = (begin + 1..end).filter { ticks[it].keys != ticks[it - 1].keys }
		for (index in changes.indices) {
			val tick = changes[index]
			if (tick - last < 20) continue
			val within = changes.subList(index, changes.size).takeWhile { it < tick + 20 }
			if (within.size <= KEYS_A_SECOND) continue
			last = tick
			val what = within.groupingBy { changed(ticks[it - 1], ticks[it]) }.eachCount().maxByOrNull { it.value }!!.key
			add("keys flicker", "mostly $what", tick, within.size.toDouble())
		}
	}

	private fun changed(a: CrossTick, b: CrossTick): String {
		val parts = ArrayList<String>()
		if (a.keys.shift() != b.keys.shift()) parts += "sneak"
		if (a.keys.jump() != b.keys.jump()) parts += "jump"
		if (a.keys.forward() != b.keys.forward() || a.keys.backward() != b.keys.backward()) parts += "W/S"
		if (a.keys.left() != b.keys.left() || a.keys.right() != b.keys.right()) parts += "A/D"
		if (parts.isEmpty()) parts += "sprint"
		return parts.joinToString("+")
	}

	private fun view() {
		// The body goes elsewhere than the camera looks.
		var i = begin + 1
		while (i <= end) {
			val from = i
			while (i <= end && aside(i) > ASIDE) i++
			if (i - from > ASIDE_TICKS) {
				val leg = track.legs.lastOrNull { it.from <= from }
				val plan = event(from + 2, PLAN_TICKS, "REPLAN", "LEG")
				val cause = when {
					leg != null && from - leg.from < 12 -> "at the start, before it has turned"
					afterWarp(from, 8) -> "after a warp"
					(from until i).any { warping(it) } -> "while it aims a warp"
					ticks[from].phase == Traveler.Phase.RESCUING.name -> "backs off"
					plan != null -> "after a new plan or leg, before it has turned"
					ticks[from].way != null && ticks[from].way!!.bend(ticks[from].along - 2.0, ticks[from].along + 3.0) > 50.0 -> "in a corner"
					ticks[from].way != null && ticks[from].way!!.length - ticks[from].along < 3.0 -> "at the end"
					else -> "on the way"
				}
				add("walks where it does not look", cause, from, (i - from).toDouble())
			}
			i++
		}
		blind()
		spins()
		var last = -100
		for (tick in begin + 1..end) {
			val turn = maxOf(abs(Mth.wrapDegrees(ticks[tick].yaw - ticks[tick - 1].yaw)), abs(ticks[tick].pitch - ticks[tick - 1].pitch)).toDouble()
			if (turn <= FLICK || tick - last < 6) continue
			last = tick
			val leg = track.legs.lastOrNull { it.from <= tick }
			val cause = when {
				leg != null && tick - leg.from < 12 -> "at the start"
				warping(tick) -> "to aim a warp"
				afterWarp(tick, 8) -> "after a warp"
				event(tick, 10, "REPLAN", "LEG") != null -> "after a new plan"
				else -> "on the way"
			}
			add("view jumps", cause, tick, turn)
		}
	}

	/** The forward key goes down although the camera has not come round to the next blocks: the feet run an arc while it turns. */
	private fun blind() {
		var i = begin
		while (i < end) {
			val from = i
			while (i < end && ticks[i + 1].keys.forward() && ticks[i].ground && !warping(i + 1) && ahead(i) > BLIND) i++
			if (i > from) {
				val leg = track.legs.lastOrNull { it.from <= from }
				val cause = when {
					leg != null && from - leg.from < 12 -> "at the start"
					afterWarp(from, 8) -> "after a warp"
					ticks[from].phase == Traveler.Phase.RESCUING.name -> "backs off"
					event(from + 2, 10, "REPLAN", "LEG") != null -> "after a new plan or leg"
					ticks[from].way != null && ticks[from].way!!.bend(ticks[from].along - 2.0, ticks[from].along + 3.0) > 50.0 -> "in a corner"
					else -> "on the way"
				}
				add("runs before it looks", cause, from, (i - from).toDouble())
			}
			i++
		}
	}

	/** The camera turns by [SPIN] and more within half a second while the forward key stays down: round a hairpin in one arc. */
	private fun spins() {
		var i = begin + 1
		while (i <= end) {
			var turned = 0.0f
			var most = 0.0f
			var to = i
			while (to <= end && to < i + SPIN_TICKS && ticks[to].keys.forward() && !warping(to) && ticks[to].speed > SPIN_SPEED) {
				turned += Mth.wrapDegrees(ticks[to].yaw - ticks[to - 1].yaw)
				most = maxOf(most, abs(turned))
				to++
			}
			if (most < SPIN) {
				i++
				continue
			}
			val leg = track.legs.lastOrNull { it.from <= i }
			val cause = if (leg != null && i - leg.from < 15) "at the start" else if (event(i, 10, "REPLAN", "LEG") != null) "after a new plan or leg" else if (afterWarp(i, 8)) "after a warp" else "on the way"
			add("turns round on the run", cause, i, most.toDouble())
			i += SPIN_TICKS
		}
	}

	/** Degrees between the view and where the body is [BLIND_BLOCKS] on, 0 where it stops or warps before that. */
	private fun ahead(tick: Int): Double {
		val at = ticks[tick]
		var gone = 0.0
		for (next in tick + 1..end) {
			val step = ticks[next].speed
			if (step.isNaN() || ticks[next].landed || step < STILL) return 0.0
			gone += step
			if (gone < BLIND_BLOCKS) continue
			val dx = ticks[next].x - at.x
			val dz = ticks[next].z - at.z
			return if (hypot(dx, dz) < 1.0) 0.0 else abs(Mth.wrapDegrees(Math.toDegrees(atan2(-dx, dz)).toFloat() - at.yaw)).toDouble()
		}
		return 0.0
	}

	/** Degrees between the view and the movement, 0 while the body hardly moves. */
	private fun aside(tick: Int): Double {
		val at = ticks[tick]
		if (at.speed.isNaN() || at.speed < 0.1 || !at.ground) return 0.0
		val before = ticks[tick - 1]
		val heading = Math.toDegrees(atan2(-(at.x - before.x), at.z - before.z)).toFloat()
		return abs(Mth.wrapDegrees(heading - at.yaw)).toDouble()
	}

	companion object {
		private const val TOGETHER = 12
		private val SIGNS = setOf("runs before it looks", "turns round on the run", "keys flicker", "view jumps", "slower", "beside harm", "missed warp", "water")
		private const val SWING = 0.45
		private const val SWING_TICKS = 20
		/** The body is on the next step of the way this much before its cell and after it. */
		private const val ROOM = 2.5
		private const val LEDGE = 2.5
		/** Blocks of a jump that ends on another way than it began on. */
		private const val FLIGHT = 6.0
		private const val TURN_SPAN = 7
		private const val TURN_BLOCKS = 0.5
		private const val TURN_ROUND = 125.0
		private const val DIP_TICKS = 40
		const val STILL = 0.03
		private const val STAND_TICKS = 3
		private const val START_TICKS = 12
		private const val LATE_BLOCKS = 6.0
		private const val KEYS_A_SECOND = 8
		private const val BLIND = 60.0
		private const val BLIND_BLOCKS = 2.5
		private const val SPIN = 120.0f
		private const val SPIN_TICKS = 10
		private const val SPIN_SPEED = 0.15
		private const val ASIDE = 45.0
		private const val ASIDE_TICKS = 3
		private const val FLICK = 40.0
		/** Planning a leg takes up to seven ticks, and the first steps come after it. */
		private const val PLAN_TICKS = 30
		private val STICKY = setOf("soul sand", "honey", "web", "slime")
	}
}
