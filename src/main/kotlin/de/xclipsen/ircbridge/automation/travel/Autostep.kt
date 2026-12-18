package de.xclipsen.ircbridge.automation.travel

/**
 * Hypixel's Autostep Talisman (AUTOSTEP_TALISMAN, an accessory that also works from the accessory bag and toggles with a
 * right click): "Allows you to automatically walk up the side of a single full block. Disabled while sneaking!"
 *
 * Movement is the client's own, so the only way a server can make a vanilla client walk up a full block is the step
 * height attribute (`minecraft:step_height`, vanilla 0.6), which it syncs to the client. The talisman is therefore
 * detected by that attribute ([net.minecraft.world.entity.Entity.maxUpStep]): no item, inventory or accessory bag check,
 * no config toggle, and a talisman switched off reads as vanilla again. "Disabled while sneaking" means the server drops
 * the attribute while it sees the sneak, so a sample taken while sneaking (or right after, before the update came back)
 * says nothing about the talisman: [Tracker] keeps its last answer then.
 *
 * The planner ([RouteSearch]) walks up a rise of at most [AUTOSTEP_HEIGHT] (the same orthogonal edge with
 * head room above the start it otherwise jumps) at [STEP_UP_TICKS] instead of a jump's, and the bot's walk takes such
 * a rise without the jump key, unsneaked, while the step height in force covers it ([stepsUpNow]); otherwise it jumps
 * as before.
 */
internal object Autostep {
	/** Vanilla step height: a rise up to this is walked up by everyone (slabs, carpets on a floor). */
	const val VANILLA_STEP_HEIGHT = 0.6

	/** Step height with the talisman: a single full block. */
	const val AUTOSTEP_HEIGHT = 1.0

	/** Planner ticks a walked step-up costs on top of the walk: a little more than a level step, much less than a jump. */
	const val STEP_UP_TICKS = 0.5

	/**
	 * Unsneaked ticks after which a step height below [AUTOSTEP_HEIGHT] means the talisman is off (or gone): the sneak's
	 * release reaches the server with the next movement packet and the restored attribute comes back a round trip later.
	 */
	const val SETTLE_TICKS = 10

	private const val EPSILON = 1.0E-3

	/** The talisman's state as last seen ([Tracker.available] of the bot's tracker); read by the planner request. */
	@Volatile
	var available = false
		private set

	private val tracker = Tracker()

	/** Ticks the server has seen no sneak, up to [SETTLE_TICKS] (from the bot's tracker); read by follow plan requests. */
	val unsneakedTicks: Int
		get() = tracker.unsneakedTicks

	/** Feeds one client tick's step height and the sneak the server has into the bot's tracker; true when [available] changed. */
	fun sample(stepHeight: Double, shiftSent: Boolean): Boolean {
		val changed = tracker.sample(stepHeight, shiftSent)
		available = tracker.available
		return changed
	}

	/** Forgets the state (a new run, a new world): unknown until the next sample. */
	fun reset() {
		tracker.reset()
		available = false
	}

	/** A step height of [stepHeight] walks up a full block. */
	fun isAutostep(stepHeight: Double): Boolean = stepHeight >= AUTOSTEP_HEIGHT - EPSILON

	/**
	 * Whether the planner prices the walk up of [rise] blocks (standing feet height to standing feet height) as a
	 * step-up: [autostep] is available, the rise is at most [AUTOSTEP_HEIGHT], the start is dry (a swimmer climbs out
	 * with the jump key) and the walk does not set off from an etherwarp landing ([afterEtherwarp]): the sneak of that
	 * click is released only just before, and the server may not have given the step height back yet (the bot then
	 * jumps, so that edge keeps the jump's price).
	 */
	fun plannedStepUp(autostep: Boolean, rise: Double, dry: Boolean, afterEtherwarp: Boolean): Boolean =
		autostep && dry && !afterEtherwarp && rise <= AUTOSTEP_HEIGHT + EPSILON

	/**
	 * Whether the bot's walk takes a rise of [rise] blocks ahead without the jump key: more than vanilla's own step
	 * (below that nobody jumps), covered by the step height in force ([stepHeight], the client steps with it) and no
	 * sneak held or still at the server ([sneak]: the talisman is off while sneaking).
	 */
	fun stepsUpNow(stepHeight: Double, rise: Double, sneak: Boolean): Boolean =
		!sneak && rise > VANILLA_STEP_HEIGHT && rise <= stepHeight + EPSILON

	/**
	 * Whether the talisman is on, from the step height seen each tick: a full-block step height says so at once (also
	 * while sneaking, should the server keep it then); a lower one says it is off only after [SETTLE_TICKS] ticks without
	 * the sneak at the server. Before that the last answer stands, so the bot's many short sneaks (every etherwarp) do
	 * not switch the planner back to jumping.
	 */
	class Tracker {
		var available = false
			private set
		var unsneakedTicks = 0
			private set

		/** One tick's [stepHeight] with the sneak the server has ([shiftSent]); true when [available] changed. */
		fun sample(stepHeight: Double, shiftSent: Boolean): Boolean {
			unsneakedTicks = if (shiftSent) 0 else (unsneakedTicks + 1).coerceAtMost(SETTLE_TICKS)
			val now = when {
				isAutostep(stepHeight) -> true
				unsneakedTicks >= SETTLE_TICKS -> false
				else -> available
			}
			if (now == available) return false
			available = now
			return true
		}

		fun reset() {
			available = false
			unsneakedTicks = 0
		}
	}
}
