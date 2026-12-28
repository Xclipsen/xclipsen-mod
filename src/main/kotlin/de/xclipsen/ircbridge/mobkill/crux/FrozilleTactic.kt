package de.xclipsen.ircbridge.mobkill.crux

/**
 * With a hit that nearly kills it the Frozille jumps a few blocks away, cannot be hurt and closes a cube of ice around it; 10 s later it takes 180 s,
 * unless all of the ice is broken: one click a block. At which health is not clear (all on the videos had 5 left, none did it at 31 or 23), so only
 * the ice itself or the line "BOOM! in 9.5s" over its tag tells. The island's own ice looks the same and is left alone ([BlockWatch.natural]). When it will not be done in
 * time the feet run. After the boom it is still there, and one more hit kills it.
 */
internal class FrozilleTactic : PhaseTactic(NEVER, ICE_LIMIT_TICKS) {
	override val watch = BlockWatch(CruxBlock.ICE, radius = 4, below = 3, above = 4, natural = 16)

	/** When the ice goes off, or -1. */
	private var boomTick = -1L
	private var cubeSince = -1L
	private var emptySince = -1L
	private val clicks = HashMap<Long, Long>()
	private var aim: Long? = null

	override fun starts(view: MobView, ago: Long): Boolean = false

	override fun shows(view: MobView): Boolean = view.blocks.size >= CUBE_BLOCKS || countdown(view) != null

	/** Seconds left by the line over its tag. */
	private fun countdown(view: MobView): Double? =
		view.names.filter { Bearings.distance(it.x, it.z, view.mobX, view.mobZ) <= OWN_LINE }.firstNotNullOfOrNull { boomIn(it.text) }

	override fun begin(view: MobView) {
		boomTick = -1L
		cubeSince = -1L
		emptySince = -1L
		clicks.clear()
		aim = null
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		if (view.blocks.size >= CUBE_BLOCKS && cubeSince < 0) cubeSince = view.tick
		if (boomTick < 0 && cubeSince >= 0) boomTick = cubeSince + BOOM_TICKS
		countdown(view)?.let { boomTick = view.tick + (it * TICKS_A_SECOND).toLong() }
		if (boomTick >= 0 && view.tick - boomTick >= AFTER_TICKS) return true
		if (cubeSince < 0 || view.blocks.isNotEmpty()) {
			emptySince = -1L
			return false
		}
		if (emptySince < 0) emptySince = view.tick
		return view.tick - emptySince >= EMPTY_TICKS
	}

	override fun dodge(view: MobView, elapsed: Long): MobOrder {
		if (boomTick < 0) {
			// Hits do nothing, and there is neither ice nor its line.
			if (elapsed >= NOTHING_TICKS) return MobOrder.Leave(LEAVE_TICKS, "nothing hurts it")
		} else if (boomTick - view.tick <= RUN_TICKS && (view.blocks.isNotEmpty() || cubeSince < 0)) {
			return MobOrder.KeepAway(view.mobX, view.mobZ, BOOM_BLOCKS)
		}
		if (view.blocks.isEmpty()) return MobOrder.Gaze(view.mobX, view.mobY + 1.0, view.mobZ, moving = false)
		val due = view.blocks.filterTo(HashSet()) { view.tick - (clicks[it] ?: Long.MIN_VALUE / 2) >= AGAIN_TICKS }
		val open = due.filter(view.sees)
		val next = aim?.takeIf { it in open } ?: open.minByOrNull { Bearings.angleTo(view, it) }
		aim = next
		// None left that shows from here, or only answers to wait for.
		return MobOrder.Break(next, due, around = next == null && due.isNotEmpty())
	}

	override fun clicked(block: Long, tick: Long) {
		clicks[block] = tick
		if (aim == block) aim = null
	}

	companion object {
		/** No health tells. */
		private const val NEVER = -1.0
		private const val TICKS_A_SECOND = 20

		/** The line hangs over its own Frozille. */
		private const val OWN_LINE = 2.5
		private val BOOM = Regex("""^BOOM!? in (\d{1,2}(?:\.\d+)?)s""", RegexOption.IGNORE_CASE)

		/** The seconds in "BOOM! in 9.5s", or null. */
		fun boomIn(text: String): Double? = BOOM.find(text.trim())?.groupValues?.get(1)?.toDoubleOrNull()

		/** So many new blocks of ice are the cube (27 less what the mob and the ground take) and no stray one. */
		const val CUBE_BLOCKS = 9

		/** All sources: Ice Boom after 10 s. Its line says so more exactly. */
		const val BOOM_TICKS = 200L

		/** Off with ice left so long before the boom. It hit a player 4 to 5 blocks away (videos), and some say it cannot be outrun. */
		const val RUN_TICKS = 20L
		private const val NOTHING_TICKS = 40L
		private const val BOOM_BLOCKS = 16.0
		private const val AFTER_TICKS = 10L

		/** A block that still stands so long after its click gets another one. A guess: two ways and a server tick or two. */
		const val AGAIN_TICKS = 6L
		private const val EMPTY_TICKS = 4L
		private const val ICE_LIMIT_TICKS = 320L

		/** The boom takes 180 s, and a reserve. */
		const val RIFT_SECONDS = 240

		/** The Living Stillness, where the cold takes 60 s each second (wiki) without Living Metal: x 3..56, z -220..-178, y 45..49 (SkyHanni's paths), in the west to x -19 (videos), entered at 14 69 -198. */
		val COLD = listOf(DangerZone("Living Stillness", 29.5, 48.0, -199.0, 34.0), DangerZone("Living Stillness", -12.0, 47.0, -206.0, 16.0))

		/** Why this fight must not begin, or null: [metal] whether all four parts of the armor are full of Living Metal, [riftSeconds] the time left (-1 unknown). */
		fun problem(metal: Boolean, riftSeconds: Int): String? = when {
			!metal -> "it needs all four armor parts with 100 % Living Metal, the cold takes 60 s each second without"
			riftSeconds < RIFT_SECONDS -> "it needs $RIFT_SECONDS s of Rift Time, its ice can take 180 s"
			else -> null
		}
	}
}
