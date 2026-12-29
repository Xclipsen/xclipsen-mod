package de.xclipsen.ircbridge.debug

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WarpChoice
import de.xclipsen.ircbridge.automation.travel.WarpWatch
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Locale
import java.util.Random
import kotlin.math.hypot

/**
 * `/xclipsen dev path course [full]`: one walk through the surroundings that measures on Hypixel what the shared pathfinding
 * still has to assume ([CourseStage], docs/testing.md). It has no fixed coordinates: [CoursePlaces] looks for a place for every
 * stage around the feet, the nearest one comes next, and the trip of the warps leads on to where the others may be found. The
 * [traveler] and the failsafes around it are [de.xclipsen.ircbridge.path.PathBot]'s, the numbers go into a recording ([PathMeasure]).
 *
 * Nothing is tried twice: a lag back on the run or the steps ends that stage. One instance per course, client thread only.
 */
internal class PathCourse(private val traveler: Traveler, full: Boolean, private val player: () -> LocalPlayer?) {
	private enum class Step { LOOK, LOOKING, APPROACH, READY, GO, BACK, COAST, WARP, SETTLE, DOWN }

	private val random = Random()
	private val stages = CourseStage.entries.filter { full || !it.full }
	private val open = ArrayList(stages)
	private val results = HashMap<CourseStage, String>()
	private val warp = EtherwarpStep(pastLadders = true) { PathMeasure.write("COURSE WARP $it") }

	private var step = Step.LOOK
	private var ticks = 0
	private var stepTicks = 0
	/** Ticks the feet stand before the next thing to do. */
	private var pause = 0
	private var found: Map<CourseStage, CoursePlace>? = null
	private var stage: CourseStage? = null
	private var place: CoursePlace? = null

	/** The feet a tick ago, and what they moved in each of the last ticks. */
	private var lastX = Double.NaN
	private var lastZ = 0.0
	private val moves = DoubleArray(SPEED_TICKS)
	/** The most blocks per tick over [SPEED_TICKS] of the stage. */
	private var top = 0.0
	private var topUp = 0.0
	private var goTicks = 0
	private var coastX = 0.0
	private var coastZ = 0.0
	/** Warps up the ladder that a rung took, where the last one landed and since when, and how far the body sank there at most. */
	private var rungs = 0
	private var rungY = 0.0
	private var rungTicks = RUNG_TICKS
	private var sank = 0.0
	private var note = ""
	private var arrivedView: String? = null

	// ── The walk ──────────────────────────────────────────────────────

	/** Before the [traveler]'s tick; false once every stage is measured or left out. */
	fun tick(client: Minecraft, player: LocalPlayer): Boolean {
		ticks++
		stepTicks++
		follow(player)
		// The server change of a /warp ends the recording, else the course ends with it.
		if (!PathMeasure.isRecording && stage != CourseStage.WARP_COMMAND) return false
		if (traveler.status == Traveler.Status.FAILED && (step == Step.LOOKING || isUnderWay)) {
			if (step == Step.LOOKING) return leaveOutRest("not reached, ${traveler.failureText}")
			leaveOut(traveler.failureText)
		} else if (isUnderWay && stepTicks > LONGEST_WAY_TICKS) {
			leaveOut("it took too long")
		}
		when (step) {
			Step.LOOK -> if (stepTicks > pause) look(player)
			Step.LOOKING -> found?.let { if (!choose(it, player)) return false }
			Step.APPROACH -> if (arrived) step(Step.READY, draw(READY_TICKS))
			Step.READY -> if (stepTicks > pause) begin(player)
			Step.GO, Step.BACK -> go(player)
			Step.COAST -> if (moved < STILL || stepTicks > COAST_TICKS) {
				note = String.format(Locale.ROOT, ", coasted %.1f", hypot(player.x - coastX, player.z - coastZ))
				settle()
			}
			Step.WARP -> warp(client, player)
			Step.SETTLE -> if (stepTicks > pause) done(result(player))
			Step.DOWN -> if (arrived) step(Step.LOOK)
		}
		return true
	}

	private val isUnderWay: Boolean get() = step == Step.APPROACH || step == Step.GO || step == Step.BACK || step == Step.DOWN

	private val arrived: Boolean get() = traveler.status == Traveler.Status.ARRIVED

	private fun step(next: Step, pause: Int = 0) {
		step = next
		stepTicks = 0
		this.pause = pause
	}

	private fun goTo(cell: Long, warps: Boolean, what: String) {
		traveler.options = TravelOptions(warps = warps)
		traveler.goTo(TravelGoal.AnyOf(cell), "the course's $what")
	}

	/** Looks for places for the stages left from where the feet are. */
	private fun look(player: LocalPlayer) {
		found = null
		val body = WalkPhysics.read(player)
		val aotv = AotvItems.findAotv(player)
		blocked(body, aotv).forEach { (stage, why) -> if (open.remove(stage)) results[stage] = "left out, $why" }
		val left = open.toList()
		val places = HashMap<CourseStage, CoursePlace>()
		traveler.options = TravelOptions(warps = false)
		traveler.survey(
			CoursePlaces.LOOK_BLOCKS, CoursePlaces.LOOK_NODES,
			look = { survey, _ ->
				val finder = CoursePlaces(survey, body, aotv?.etherwarpRange ?: 0.0, aotv?.transmissionRange ?: 0.0, random)
				left.forEach { stage -> finder.find(stage)?.let { places[stage] = it } }
			},
		) { found = if (it == null) emptyMap() else places }
		step(Step.LOOKING)
	}

	private fun blocked(body: WalkPhysics, aotv: AotvItems.Aotv?): Map<CourseStage, String> = open.mapNotNull { stage ->
		val depth = stage.depths?.first
		val mana = AotvMana.currentMana()
		when {
			depth != null && body.maxDrop < depth -> stage to "your body may only drop ${body.maxDrop} blocks now"
			stage.warps && aotv?.etherwarp != true -> stage to "no Aspect of the Void with Etherwarp in the hotbar"
			stage.warps && mana in 0 until LEAST_MANA -> stage to "only $mana mana"
			else -> null
		}
	}.toMap()

	/** The nearest place comes next, the trip into another corner once there is none other here, a `/warp` last. */
	private fun choose(places: Map<CourseStage, CoursePlace>, player: LocalPlayer): Boolean {
		val next = places.values.filter { it.stage != CourseStage.WARPS }.minByOrNull { it.cost } ?: places[CourseStage.WARPS]
		if (next != null && ticks < LAST_START_TICKS) {
			LAST.note()
			stage = next.stage
			place = next
			PathMeasure.write("COURSE ${next.stage} at ${short(next.start)} -> ${short(next.end)}")
			goTo(next.start, warps = false, "way to ${next.stage.label}")
			step(Step.APPROACH)
			return true
		}
		if (next != null) return leaveOutRest("left out, no time left")
		open.forEach { if (it != CourseStage.WARP_COMMAND) results[it] = "left out, ${it.missing}" }
		return CourseStage.WARP_COMMAND in open && beginCommand(player)
	}

	private fun leaveOutRest(why: String): Boolean {
		open.forEach { results[it] = why }
		return false
	}

	/** At the start of the place: what counts for the stage begins now. */
	private fun begin(player: LocalPlayer) {
		val place = place ?: return
		PathMeasure.newTally()
		moves.fill(0.0)
		top = 0.0
		goTicks = 0
		rungs = 0
		rungTicks = RUNG_TICKS
		sank = 0.0
		note = ""
		if (place.target == EtherwarpRays.NONE) {
			goTo(place.end, place.stage.warps, place.stage.label)
			step(Step.GO)
		} else {
			val aotv = AotvItems.findAotv(player) ?: return leaveOut("the Aspect of the Void left the hotbar")
			warp.begin(aotv.slot, place.target, place.end, aotv.etherwarpRange)
			step(Step.WARP)
		}
	}

	private fun go(player: LocalPlayer) {
		goTicks++
		val place = place ?: return goCommand(player)
		if ((place.stage == CourseStage.RUN || place.stage == CourseStage.STEPS) && PathMeasure.tally.lagBacks > 0) {
			// It is never tried again to find the exact limit.
			traveler.hold()
			return settle()
		}
		if (rungTicks < RUNG_TICKS) {
			rungTicks++
			sank = maxOf(sank, rungY - player.y)
		}
		when {
			place.stage == CourseStage.RUN && hypot(BlockPos.getX(place.end) + 0.5 - player.x, BlockPos.getZ(place.end) + 0.5 - player.z) < COAST_ROOM -> {
				traveler.pause("the keys go up")
				coastX = player.x
				coastZ = player.z
				step(Step.COAST)
			}
			!arrived -> Unit
			place.stage == CourseStage.STEPS && step == Step.GO -> {
				topUp = top
				top = 0.0
				goTo(place.start, warps = false, place.stage.label)
				step(Step.BACK)
			}
			else -> settle()
		}
	}

	/** One standing etherwarp at a block behind a ladder; either answer is the result. */
	private fun warp(client: Minecraft, player: LocalPlayer) {
		HumanRotation.onTick(player)
		note = when (val result = warp.tick(client)) {
			EtherwarpStep.Result.Running -> return
			is EtherwarpStep.Result.Landed -> "it goes through, landed after ${result.ticks}t"
			is EtherwarpStep.Result.Failed -> if (result.refused) "a ladder stops it: ${result.reason}" else "not clear: ${result.reason}"
		}
		warp.finish()
		settle()
	}

	/** The body stands, and what the server says about the way comes in. */
	private fun settle() = step(Step.SETTLE, draw(SETTLE_TICKS))

	private fun leaveOut(why: String) {
		traveler.hold()
		warp.finish()
		done("not done, $why")
	}

	private fun done(result: String) {
		val stage = stage ?: return step(Step.LOOK)
		results[stage] = result
		open -= stage
		PathMeasure.write("COURSE $stage $result")
		val foot = place?.start
		this.stage = null
		place = null
		if (stage == CourseStage.LADDER && foot != null && arrived) {
			// Up there may be no way on but the ladder.
			goTo(foot, warps = false, "way back down")
			step(Step.DOWN)
		} else {
			step(Step.LOOK)
		}
	}

	// ── /warp ─────────────────────────────────────────────────────────

	/** A trip to where the farthest `/warp` of the island lands: the walker takes it itself. False when there is none. */
	private fun beginCommand(player: LocalPlayer): Boolean {
		val now = System.currentTimeMillis()
		val pace = 1.0 / WalkPhysics.read(player).runSpeed.coerceAtLeast(0.05)
		val far = WarpWatch.memory.usable(LocationTracker.currentIsland, now).mapNotNull(WarpWatch.memory::landing)
			.associateWith { WarpChoice.estimate(hypot(it.x - player.x, it.z - player.z), it.y - player.y, pace) }.maxByOrNull { it.value }
		if (far == null || far.value < FAR_TICKS) {
			results[CourseStage.WARP_COMMAND] = "left out, ${CourseStage.WARP_COMMAND.missing}"
			return false
		}
		LAST.note()
		stage = CourseStage.WARP_COMMAND
		place = null
		PathMeasure.newTally()
		PathMeasure.write("COURSE $stage")
		traveler.options = TravelOptions(warps = false, scrolls = true)
		traveler.goTo(TravelGoal.Near(far.key.x, far.key.y, far.key.z, WARP_RADIUS), "the course's /warp")
		step(Step.GO)
		return true
	}

	private fun goCommand(player: LocalPlayer) {
		val view = arrivedView
		if (view != null) {
			traveler.hold()
			note = "${WarpWatch.lastDecision.substringAfterLast("| ")}, looks $view"
			settle()
		} else if (!traveler.isScrolling && (arrived || (traveler.trip?.walked ?: 0.0) > WALKS_ON)) {
			traveler.hold()
			note = "not taken: ${WarpWatch.lastDecision}"
			settle()
		}
	}

	// ── What came of it ───────────────────────────────────────────────

	/** Blocks the feet moved in the last tick. */
	private var moved = 0.0

	private fun follow(player: LocalPlayer) {
		moved = if (lastX.isNaN()) 0.0 else hypot(player.x - lastX, player.z - lastZ)
		lastX = player.x
		lastZ = player.z
		if (moved > TELEPORT) moves.fill(0.0)
		moves[ticks % SPEED_TICKS] = if (moved > TELEPORT) 0.0 else moved
		top = maxOf(top, moves.average())
	}

	private fun result(player: LocalPlayer): String {
		val stage = stage ?: return ""
		val tally = PathMeasure.tally
		val lost = 100.0 * tally.hurt / player.maxHealth
		val numbers = when (stage) {
			CourseStage.RUN -> "${speed(top)}$note"
			CourseStage.STEPS -> place?.let { "${BlockPos.getY(it.end) - BlockPos.getY(it.start)} blocks up at ${speed(topUp)}, down at ${speed(top)}" }.orEmpty()
			CourseStage.DROP, CourseStage.DEEP_DROP -> String.format(Locale.ROOT, "fell %.1f blocks, %.0f%% health lost", tally.fell, lost)
			CourseStage.LADDER ->
				if (rungs == 0) "no warp ended on a rung${if (note.isEmpty()) "" else ": $note"}"
				else String.format(Locale.ROOT, "%s on a rung, sank %.2f blocks at most", count(rungs, "warp"), sank)
			CourseStage.LADDER_SIGHT, CourseStage.WARP_COMMAND -> note
			CourseStage.WARPS -> String.format(
				Locale.ROOT, "%.0f blocks in %.1f s, %s of %s ticks, %.1f off at most, %d without a teleport", traveler.trip?.let { it.walked + it.warpSaved } ?: 0.0,
				goTicks / 20.0, count(tally.warps, "warp"), if (tally.warps == 0) "-" else String.format(Locale.ROOT, "%.1f", tally.warpTicks.toDouble() / tally.warps), tally.worstMiss, tally.refused,
			)
		}
		val hurt = if (stage.depths == null && tally.hurt > 0.0f) String.format(Locale.ROOT, ", %.0f%% health lost", lost) else ""
		return "$numbers$hurt${if (tally.lagBacks == 0) "" else ", ${count(tally.lagBacks, "lag back")}"}"
	}

	private fun count(number: Int, what: String): String = if (number == 1) "1 $what" else "$number ${what}s"

	private fun speed(perTick: Double): String = String.format(Locale.ROOT, "%.1f blocks/s", perTick * 20.0)

	/** The course is over: one line for every stage. */
	fun end() {
		if (warp.isActive) warp.finish()
		PathMeasure.write("COURSE end ticks=$ticks")
		stages.forEach { PathMeasure.say("${it.label}: ${results[it] ?: "not reached"}.") }
	}

	// ── Hooks ─────────────────────────────────────────────────────────

	fun onFrame(player: LocalPlayer) {
		if (warp.isActive) HumanRotation.onFrame(player)
	}

	fun onMessage(text: String) {
		if (warp.isActive) warp.onMessage(text)
	}

	/** The course's own etherwarp explains a teleport now. */
	fun ownTeleport(tick: Long): Boolean = warp.clickTick >= 0 && tick - warp.clickTick in 0..OWN_WARP_TICKS

	fun onEvent(event: Traveler.Event) {
		val player = player() ?: return
		when (event.kind) {
			"SCROLL" -> arrivedView = String.format(Locale.ROOT, "%.0f/%.0f", Mth.wrapDegrees(player.yRot), player.xRot)
			"AOTV" -> if (stage == CourseStage.LADDER) {
				if (event.detail.startsWith("landed")) {
					rungs++
					rungY = player.y
					rungTicks = 0
				} else if (!event.detail.startsWith("start")) {
					note = event.detail
				}
			}
		}
	}

	private fun draw(range: IntRange): Int = range.first + random.nextInt(range.last - range.first + 1)

	private fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

	/** When and on which server the last course was. */
	private object LAST {
		private var ms = 0L
		private var server = ""

		fun note() {
			ms = System.currentTimeMillis()
			server = LocationTracker.currentServerName
		}

		fun minutesLeft(): Long = if (server != LocationTracker.currentServerName) 0L else (ms + AGAIN_MS - System.currentTimeMillis() + 59_999L) / 60_000L
	}

	companion object {
		/** Why no course can start here and now, or null. */
		fun blocker(player: LocalPlayer): String? = when {
			PathMeasure.isRecording -> "end the recording first (/xclipsen dev path record)"
			LocationTracker.currentIsland in NOT_ON -> "not on this island"
			!player.onGround() -> "stand on the ground first"
			player.health < player.maxHealth * LEAST_HEALTH -> "your health is below ${(LEAST_HEALTH * 100).toInt()}%"
			System.currentTimeMillis() - WarpWatch.lastFightMs < AFTER_FIGHT_MS -> "you were in a fight just now"
			player.level().players().any { it !== player && BotFailsafe.isRealPlayer(it.uuid) && !it.isSpectator && it.distanceTo(player) < OTHERS_AWAY } -> "another player is within ${OTHERS_AWAY.toInt()} blocks"
			LAST.minutesLeft() > 0 -> "this lobby had its course; in another one, or in ${LAST.minutesLeft()} min"
			else -> null
		}

		private val NOT_ON = setOf(IslandType.CATACOMBS, IslandType.KUUDRA_ARENA, IslandType.THE_RIFT)
		private const val LEAST_HEALTH = 0.7f
		private const val LEAST_MANA = 400
		private const val AFTER_FIGHT_MS = 10_000L
		private const val OTHERS_AWAY = 8.0f
		private const val AGAIN_MS = 600_000L

		/** A new stage begins no later: the recording ends after five minutes. */
		private const val LAST_START_TICKS = 4_800
		private const val LONGEST_WAY_TICKS = 900
		/** Ticks at the start of a stage, and after it until the server has said everything about it. */
		private val READY_TICKS = 4..14
		private val SETTLE_TICKS = 20..36
		private const val SPEED_TICKS = 8
		/** Blocks before the end of the run at which the keys go up. */
		private const val COAST_ROOM = 4.0
		private const val COAST_TICKS = 40
		private const val STILL = 0.003
		private const val TELEPORT = 4.0
		/** Ticks after a warp onto a rung in which the body would sink. */
		private const val RUNG_TICKS = 6
		private const val OWN_WARP_TICKS = 40L

		/** A `/warp` that saves less is not taken anyway ([WarpChoice.pays]); so far the walker goes without it, and this near to its landing is there. */
		private const val FAR_TICKS = 200.0
		private const val WALKS_ON = 40.0
		private const val WARP_RADIUS = 4.0
	}
}
