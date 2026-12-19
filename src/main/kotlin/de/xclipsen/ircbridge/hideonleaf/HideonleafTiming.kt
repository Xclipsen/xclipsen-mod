package de.xclipsen.ircbridge.hideonleaf

import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The planner's cost model: client ticks of wall-clock time for each thing the bot does on a route, measured on
 * Hypixel where it could be and on the bot's own camera model ([HumanRotation]) otherwise (docs/hideonleaf-planner.md,
 * "Cost model"). Pure numbers and functions; safe on any thread.
 */
internal object HideonleafTiming {
	/** Click to the landing position packet: Hypixel mean 4.8 ticks (n = 41, 2026-12-05). */
	const val TELEPORT_LATENCY = 4.8

	/** After the position packet the feet are on the ground, at rest, with the next player tick. */
	const val GROUND = 1.0

	/**
	 * Camera settled to click: half a tick until the tick check sees it, the settle ticks beyond the first (etherwarp
	 * 1, transmission 2) and the human extra tick (+1 at 25 %, +2 at 7 %: 0.39 on average).
	 */
	const val ETHER_CLICK = 0.89
	const val AOTV_CLICK = 1.89

	/** Sneak pressed for an etherwarp that does not follow another one (the next movement packet carries it). */
	const val SNEAK = 1.0

	/** The camera starts turning to the next hop this long after a teleport click (bot PRETURN_DELAY_TICKS). */
	const val PRETURN_DELAY = 2.0

	/** Ticks of that pre-turn hidden in the teleport: from [PRETURN_DELAY] after the click until the feet are grounded. */
	const val PRETURN_OVERLAP = TELEPORT_LATENCY + GROUND - PRETURN_DELAY

	/**
	 * The shortest precise turn [HumanRotation] makes: one settle onto an aim a fraction of a degree away. The planner
	 * charges it at least once per hop after a teleport. The bot no longer re-settles there (it pre-turns to the hop's
	 * own aim and keeps it when it passes the click's check, 98 to 99.7 % of pre-turned hops in the benchmark), but
	 * charging 0 instead shortened no benchmark trip (38.0 ticks either way) and let the variation's route noise grow
	 * the search by 8 % at variation 1; it stays as an allowance for the turn a typical hop has left after its landing.
	 */
	const val CORRECTION = 2.97

	/**
	 * A walk run: the acceleration overhead at its start and the coast to rest after it, which a teleport click waits
	 * for (the camera turns meanwhile). Ground physics at Speed 0.35: 1 block 2 + 8 ticks, 5 blocks 7 + 8, 20 blocks
	 * 22 + 9 (move + rest).
	 */
	const val WALK_START = 2.0
	const val WALK_REST = 8.0

	/** Ticks lost per jumped-up block and per dropped block while walking. */
	const val JUMP = 2.0
	const val DROP_PER_BLOCK = 0.5

	/** Allow half a walk stall for lining up a multi-block drop the run can carry straight across. */
	const val NARROW_DROP = 20.0

	/** Walking through water is roughly this much slower. */
	const val WATER_FACTOR = 3.0

	/**
	 * Extra ticks for walking into a cell whose feet or head is a plant that catches the crosshair or holds the body
	 * (sugar cane, tall plants, vines: [de.xclipsen.ircbridge.automation.WarpBlocks.SNAG]): a few cells' detour is cheaper.
	 */
	const val SNAG_WALK = 6.0

	/** Forward is held only once the camera is within this many degrees of the walk direction; about half the turn is lost. */
	const val WALK_TURN_LIMIT = 50.0
	const val WALK_TURN_SHARE = 0.5

	/** Sprinting ground speed per movement-speed point: 1.3 (sprint) × 0.98 (input) / (1 - 0.546 ground drag). */
	const val SPRINT_BLOCKS_PER_SPEED = 1.3 * 0.98 / (1.0 - 0.6 * 0.91)

	/** Camera turn assumed for the first hop when the request carries no camera rotation. */
	const val UNKNOWN_TURN_DEGREES = 45.0

	/**
	 * Mean ticks until a precise camera turn has settled, measured on [HumanRotation] at 60 fps (24 seeds, mostly yaw):
	 * the planner benchmark re-measures it and prints its table (BenchTiming). Made non-decreasing below 10°, where
	 * every turn is one precise settle.
	 */
	private val TURN_DEGREES = doubleArrayOf(0.0, 0.1, 10.0, 20.0, 30.0, 45.0, 60.0, 90.0, 120.0, 150.0, 180.0)
	private val TURN_TICKS = doubleArrayOf(0.0, 2.97, 3.0, 3.36, 3.94, 5.02, 5.91, 8.04, 9.36, 10.52, 11.52)

	/** Ticks until a precise turn of [degrees] (any sign, clamped to 180) has settled; 0 for no turn at all. */
	fun turnTicks(degrees: Double): Double {
		val angle = abs(degrees)
		if (angle < 1.0E-3) return 0.0
		if (angle >= TURN_DEGREES[TURN_DEGREES.size - 1]) return TURN_TICKS[TURN_TICKS.size - 1]
		var index = 1
		while (TURN_DEGREES[index + 1] < angle) index++
		if (angle <= TURN_DEGREES[index]) return TURN_TICKS[index]
		val low = TURN_DEGREES[index]
		val fraction = (angle - low) / (TURN_DEGREES[index + 1] - low)
		return TURN_TICKS[index] + (TURN_TICKS[index + 1] - TURN_TICKS[index]) * fraction
	}

	/** Angle in degrees between two rotations, the way a camera turn covers it (wrapped yaw, then pitch). */
	fun angle(fromYaw: Float, fromPitch: Float, toYaw: Float, toPitch: Float): Double =
		hypot(Mth.wrapDegrees(toYaw - fromYaw).toDouble(), (toPitch - fromPitch).toDouble())

	/** Absolute yaw difference in degrees (the pitch is held at the next hop's while walking). */
	fun yawAngle(fromYaw: Float, toYaw: Float): Double = abs(Mth.wrapDegrees(toYaw - fromYaw).toDouble())

	/** Ticks a fall of [blocks] takes (gravity 0.08 blocks/tick², drag 0.98); at least one tick for any drop. */
	fun fallTicks(blocks: Double): Double {
		if (blocks <= 1.0E-3) return 0.0
		var velocity = 0.0
		var fallen = 0.0
		var ticks = 0
		while (fallen < blocks && ticks < MAX_FALL_TICKS) {
			velocity = (velocity + 0.08) * 0.98
			fallen += velocity
			ticks++
		}
		return ticks.toDouble()
	}

	/** Ground blocks per tick sprinting with movement speed [speed] (attribute value; vanilla walking is 0.1). */
	fun sprintBlocksPerTick(speed: Double): Double = speed * SPRINT_BLOCKS_PER_SPEED

	private const val MAX_FALL_TICKS = 200
}
