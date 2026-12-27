package de.xclipsen.ircbridge.debug

import net.minecraft.world.entity.player.Input
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One recording of how the player moves (`/xclipsen dev path record`): turns the ticks, warp clicks, server position
 * packets and health changes that [PathMeasure] reads from the client into trace lines for [write], and keeps the totals
 * for the note at the end. The lines are described in docs/testing.md ("Path recording") and read by
 * `scripts/path-report.py`, so a change needs a new [VERSION] there.
 *
 * No Minecraft access (unit-tested). Client thread only; [frame] writes into arrays, everything else runs per tick or
 * per event, and nothing at all before [start].
 */
internal class PathRecording(private val write: (String) -> Unit) {
	var active = false
		private set
	private var name = ""
	private val camera = CameraSamples()
	private val line = StringBuilder(256)

	private var ticks = 0
	private var walked = 0.0
	private var warped = 0.0
	private var teleported = 0.0
	private var warpCount = 0
	private var lagBacks = 0

	private var lastX = 0.0
	private var lastY = 0.0
	private var lastZ = 0.0
	private var lastHealth = Float.NaN
	private var lastAbsorption = 0.0f
	private var sneakTicks = 0

	/** Highest feet since the ground was left, and the last landing: how far a health loss follows on a fall. */
	private var airborne = false
	private var peakY = 0.0
	private var lastDrop = 0.0
	private var landedTick = NEVER

	/** What the last `ATTR`, `HELD` and `GROUND` line said; written again only when it changes. */
	private var attributes = ""
	private var held = ""
	private var ground = ""

	/** A sent warp click whose teleport has not come yet; [landing] is the predicted feet position. */
	private class PendingWarp(val number: Int, val tick: Long, val ether: Boolean, val landing: DoubleArray?)

	private val pending = ArrayList<PendingWarp>()
	private var lastClickTick = NEVER

	/** What happened since it was put here: a stage of the course ([PathCourse]) takes a new one. */
	class Tally {
		var lagBacks = 0
		var warps = 0
		/** Ticks from the click to the landing, of all [warps] together, and how far the worst one was off its prediction. */
		var warpTicks = 0L
		var worstMiss = 0.0
		/** Warp clicks no teleport came of. */
		var refused = 0
		/** The deepest fall, and the health lost (vanilla's). */
		var fell = 0.0
		var hurt = 0.0f
	}

	var tally = Tally()

	/** The length limit is reached; the owner stops the recording. */
	val full: Boolean
		get() = active && ticks >= MAX_TICKS

	fun start(name: String, details: String, nowNs: Long, x: Double, y: Double, z: Double) {
		active = true
		this.name = name
		camera.start(nowNs)
		ticks = 0
		walked = 0.0
		warped = 0.0
		teleported = 0.0
		warpCount = 0
		lagBacks = 0
		moveTo(x, y, z)
		lastHealth = Float.NaN
		sneakTicks = 0
		airborne = false
		peakY = y
		landedTick = NEVER
		attributes = ""
		held = ""
		ground = ""
		pending.clear()
		lastClickTick = NEVER
		write("RECORD v$VERSION name=$name $details")
	}

	/** Ends the recording with its totals; null when none runs. [tps] as measured, or null. */
	fun stop(why: String, tps: Double?): Summary? {
		if (!active) return null
		active = false
		pending.clear()
		val summary = Summary(name, ticks, walked, warped, teleported, warpCount, lagBacks)
		write(
			String.format(
				Locale.ROOT, "RECORD end why='%s' ticks=%d walked=%.1f warped=%.1f teleported=%.1f warps=%d lagbacks=%d tps=%s",
				why, ticks, walked, warped, teleported, warpCount, lagBacks, tps?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "?",
			),
		)
		return summary
	}

	/** Per frame, after the camera turned. */
	fun frame(nowNs: Long, yaw: Float, pitch: Float) {
		if (active) camera.frame(nowNs, yaw, pitch)
	}

	// ── State lines, written when they change ─────────────────────────

	fun attributes(speed: Int, step: Double, gravity: Double, jump: Double, jumpBoost: Int, safeFall: Double, fallDamage: Double) {
		val text = String.format(
			Locale.ROOT, "ATTR speed=%d step=%.2f gravity=%.3f jump=%.2f boost=%d safeFall=%.1f fallDamage=%.2f",
			speed, step, gravity, jump, jumpBoost, safeFall, fallDamage,
		)
		if (text == attributes) return
		attributes = text
		write(text)
	}

	/** [item]: SkyBlock id or item id in lower case, `none` for an empty hand. */
	fun held(item: String, slot: Int) {
		val text = "HELD $item slot=${slot + 1}"
		if (text == held) return
		held = text
		write(text)
	}

	/** The block that carries the feet; only called on the ground, so a jump does not write "air". */
	fun ground(block: String, friction: Float) {
		val text = String.format(Locale.ROOT, "GROUND %s friction=%.3f", block, friction)
		if (text == ground) return
		ground = text
		write(text)
	}

	/**
	 * [health] is vanilla's (Hypixel scales it to the hearts shown), [bar] the action bar's `health/maximum` or null. Only
	 * a loss is written, with the fall that ended within [FALL_DAMAGE_TICKS] before it. [absorption] hearts count while the
	 * player was [hurt]: otherwise they ran out by themselves. Call before [tick].
	 */
	fun health(tick: Long, vanilla: Float, absorption: Float, hurt: Boolean, bar: String?) {
		val health = vanilla + absorption
		val before = if (hurt) lastHealth else lastHealth - (lastAbsorption - absorption).coerceAtLeast(0.0f)
		lastHealth = health
		lastAbsorption = absorption
		if (!active || before.isNaN() || health >= before - HEALTH_EPSILON) return
		tally.hurt += before - health
		val fell = landedTick != NEVER && tick - landedTick <= FALL_DAMAGE_TICKS
		write(
			String.format(Locale.ROOT, "HURT hp=%.2f>%.2f bar=%s ", before, health, bar ?: "-") +
				if (fell) String.format(Locale.ROOT, "drop=%.2f landed=%d", lastDrop, tick - landedTick) else "drop=- landed=-",
		)
	}

	// ── The tick ──────────────────────────────────────────────────────

	/** End of a client tick: the body as it stands now, [keys] and [sneaking] as it got them in this tick. */
	fun tick(
		tick: Long, nowNs: Long,
		x: Double, y: Double, z: Double,
		vx: Double, vy: Double, vz: Double,
		onGround: Boolean, sneaking: Boolean, sprinting: Boolean, screenOpen: Boolean,
		keys: Input, yaw: Float, pitch: Float,
	) {
		if (!active) return
		ticks++
		walked += distance(lastX, lastY, lastZ, x, y, z)
		moveTo(x, y, z)
		sneakTicks = if (sneaking) sneakTicks + 1 else 0
		trackFall(tick, y, onGround)
		expireWarps(tick)

		camera.tick(nowNs, yaw, pitch)
		line.setLength(0)
		TraceFormat.vector(line.append("MOVE p="), x, y, z)
		TraceFormat.vector(line.append(" v="), vx, vy, vz)
		line.append(" g=").append(if (onGround) '1' else '0')
		line.append(" s=").append(if (sneaking) '1' else '0')
		line.append(" r=").append(if (sprinting) '1' else '0')
		if (screenOpen) line.append(" u=1")
		TraceFormat.keys(line.append(" k="), keys)
		camera.appendTo(line.append(" f="))
		camera.next()
		write(line.toString())
	}

	private fun trackFall(tick: Long, y: Double, onGround: Boolean) {
		if (!onGround) {
			airborne = true
			if (y > peakY) peakY = y
			return
		}
		if (airborne) {
			airborne = false
			lastDrop = peakY - y
			tally.fell = maxOf(tally.fell, lastDrop)
			landedTick = tick
		}
		peakY = y
	}

	// ── Warps and server positions ────────────────────────────────────

	/**
	 * A use click with a warp item left the client. [landing]: the predicted feet position, null when the ray finds none;
	 * [mana]: the action bar's or -1.
	 */
	fun warpClick(tick: Long, ether: Boolean, yaw: Float, pitch: Float, landing: DoubleArray?, mana: Int) {
		if (!active) return
		val number = ++warpCount
		line.setLength(0)
		TraceFormat.vector(line.append("WARP #").append(number).append(if (ether) " ether from=" else " instant from="), lastX, lastY, lastZ)
		TraceFormat.fixed(line.append(" look="), yaw.toDouble(), 2)
		TraceFormat.fixed(line.append('/'), pitch.toDouble(), 2)
		line.append(" sneak=").append(sneakTicks).append(" to=")
		if (landing == null) {
			line.append("- d=-")
		} else {
			TraceFormat.vector(line, landing[0], landing[1], landing[2])
			TraceFormat.fixed(line.append(" d="), distance(lastX, lastY, lastZ, landing[0], landing[1], landing[2]), 2)
		}
		line.append(" open=").append(pending.size).append(" mana=").append(if (mana >= 0) mana.toString() else "-")
		write(line.toString())
		if (pending.size >= MAX_PENDING) pending.removeFirst()
		pending += PendingWarp(number, tick, ether, landing)
		lastClickTick = tick
	}

	/**
	 * Hypixel's word on the open click with the usual delay (as [warpOf]: chained clicks go out before the first answer). No teleport follows for want of mana and on an etherwarp; blocks in the way
	 * of an instant transmission only make it shorter.
	 */
	fun warpChat(tick: Long, text: String, noMana: Boolean) {
		if (!active) return
		val warp = answered(pending, tick) ?: return
		val refused = noMana || warp.ether
		write("WARPCHAT #${warp.number} after=${tick - warp.tick} refused=${if (refused) 1 else 0} $text")
		if (refused) {
			pending -= warp
			tally.refused++
		}
	}

	/** A server position packet moved the player. */
	fun serverPosition(tick: Long, fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double) {
		if (!active) return
		val moved = distance(fromX, fromY, fromZ, toX, toY, toZ)
		if (moved < MOVED_EPSILON) return
		val warp = warpOf(tick, moved, toX, toY, toZ)
		line.setLength(0)
		TraceFormat.fixed(line.append("SERVERPOS d="), moved, 2)
		TraceFormat.vector(line.append(" from="), fromX, fromY, fromZ)
		TraceFormat.vector(line.append(" to="), toX, toY, toZ)
		val clickTick = warp?.tick ?: lastClickTick
		line.append(" click=").append(if (clickTick == NEVER) "-" else (tick - clickTick).toString())
		if (warp != null) {
			line.append(" warp=#").append(warp.number).append(" off=")
			val landing = warp.landing
			if (landing == null) line.append('-') else TraceFormat.fixed(line, distance(toX, toY, toZ, landing[0], landing[1], landing[2]), 2)
		} else {
			line.append(" warp=- off=-")
		}
		write(line.toString())
		if (warp != null) {
			// The server answers in order: an older click that is still open got no teleport.
			while (true) {
				val first = pending.removeFirst()
				if (first === warp) break
				writeNoWarp(first, tick)
			}
		}
		if (warp != null) {
			warped += moved
			tally.warps++
			tally.warpTicks += tick - warp.tick
			warp.landing?.let { tally.worstMiss = maxOf(tally.worstMiss, distance(toX, toY, toZ, it[0], it[1], it[2])) }
		} else if (moved < LAG_BACK_BLOCKS) {
			lagBacks++
			tally.lagBacks++
		} else {
			teleported += moved
		}
		moveTo(toX, toY, toZ)
		// The fall ends here: what follows is measured from the new place.
		airborne = false
		peakY = toY
	}

	/**
	 * The open click this teleport answers: one that was to land here, else (a warp cut short by a block) any, but never a
	 * small correction. Of several the one whose delay is closest to the usual [USUAL_WARP_TICKS].
	 */
	private fun warpOf(tick: Long, moved: Double, x: Double, y: Double, z: Double): PendingWarp? {
		fun near(warp: PendingWarp): Boolean = warp.landing?.let { distance(x, y, z, it[0], it[1], it[2]) <= LANDING_BLOCKS } == true
		val candidates = pending.filter(::near).ifEmpty { if (moved >= LAG_BACK_BLOCKS) pending else emptyList() }
		return answered(candidates, tick)
	}

	private fun answered(warps: List<PendingWarp>, tick: Long): PendingWarp? = warps.minByOrNull { abs(tick - it.tick - USUAL_WARP_TICKS) }

	private fun expireWarps(tick: Long) {
		while (pending.isNotEmpty() && tick - pending[0].tick > NO_WARP_TICKS) writeNoWarp(pending.removeFirst(), tick)
	}

	private fun writeNoWarp(warp: PendingWarp, tick: Long) {
		tally.refused++
		write("WARPNONE #${warp.number} after=${tick - warp.tick}")
	}

	private fun moveTo(x: Double, y: Double, z: Double) {
		lastX = x
		lastY = y
		lastZ = z
	}

	/** What the note in chat says about a finished recording. */
	class Summary(
		val name: String, val ticks: Int, val walked: Double, val warped: Double, val teleported: Double, val warps: Int, val lagBacks: Int,
	) {
		/** `1:23 min, 412 blocks (305 on foot, 107 by 6 warps), 1 lag back`. */
		fun text(): String {
			val seconds = ticks / 20
			val length = String.format(Locale.ROOT, "%d:%02d min, %.0f blocks", seconds / 60, seconds % 60, walked + warped)
			val ways = if (warps == 0) "" else String.format(Locale.ROOT, " (%.0f on foot, %.0f by %d %s)", walked, warped, warps, if (warps == 1) "warp" else "warps")
			val other = if (teleported == 0.0) "" else String.format(Locale.ROOT, ", %.0f more by other teleports", teleported)
			val back = if (lagBacks == 0) "" else ", $lagBacks ${if (lagBacks == 1) "lag back" else "lag backs"}"
			return length + ways + other + back
		}
	}

	companion object {
		const val VERSION = 1

		/** Five minutes. */
		const val MAX_TICKS = 6000

		/** A server position this close to the player without a warp is a lag back; a warp goes farther. */
		const val LAG_BACK_BLOCKS = 2.0

		/** No teleport this long after a click: none comes (the slowest measured one took 8 ticks). */
		const val NO_WARP_TICKS = 30
		private const val USUAL_WARP_TICKS = 4.5

		/** A teleport this close to a click's predicted landing is that click's. */
		private const val LANDING_BLOCKS = 3.0
		private const val MAX_PENDING = 16
		private const val MOVED_EPSILON = 0.001
		private const val HEALTH_EPSILON = 0.005f

		/** Fall damage shows a round trip after the landing. */
		private const val FALL_DAMAGE_TICKS = 15
		private const val NEVER = Long.MIN_VALUE
		private val NAME = Regex("[A-Za-z0-9_-]{1,32}")

		/** Recording names go into the log line and the report: letters, digits, `_` and `-`, at most 32. */
		fun isValidName(name: String): Boolean = NAME.matches(name)

		private fun distance(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): Double {
			val dx = x1 - x0
			val dy = y1 - y0
			val dz = z1 - z0
			return sqrt(dx * dx + dy * dy + dz * dz)
		}
	}
}
