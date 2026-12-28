package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos

/**
 * The Scribe rises with the hit that takes it to [HEALTH], cannot be hurt and draws a pattern of 17 to 28 coal blocks under it with a beam, the first
 * after 15 to 18 ticks. A block turns to gold when the player looks at it or walks over it, also while it still draws. The beam costs 20 s each second who stands
 * in it, so the feet go round the pattern from the first block on. Blocks nobody can see from here, or that a look does not turn, are walked
 * over. All gold: it comes down again. Players take 7 to 10 s for it.
 */
internal class ScribeTactic : PhaseTactic(HEALTH, SOLVE_LIMIT_TICKS) {
	override val watch = BlockWatch(CruxBlock.COAL, radius = PATTERN_RADIUS, below = 4, above = 3, natural = 12)

	private val known = HashSet<Long>()
	private var newTick = -1L

	/** For how long the view was on a block that is still coal. */
	private val looked = HashMap<Long, Int>()
	private var aim: Long? = null
	private var step: Long? = null
	private var stepSince = 0L
	private val unreached = HashSet<Long>()
	private var hiddenSince = -1L

	override fun starts(view: MobView, ago: Long): Boolean = true

	override fun shows(view: MobView): Boolean = view.blocks.isNotEmpty()

	override fun begin(view: MobView) {
		known.clear()
		newTick = -1L
		looked.clear()
		aim = null
		step = null
		unreached.clear()
		hiddenSince = -1L
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		for (block in view.blocks) if (known.add(block)) newTick = view.tick
		if (known.isEmpty()) return elapsed >= NOTHING_TICKS
		return view.blocks.isEmpty() && !isDrawing(view)
	}

	private fun isDrawing(view: MobView): Boolean = newTick < 0 || view.tick - newTick < DRAWING_TICKS

	override fun dodge(view: MobView, elapsed: Long): MobOrder {
		val moving = known.isNotEmpty()
		val coal = view.blocks
		aim?.let { block ->
			if (block !in coal) aim = null else if (Bearings.angleTo(view, block) <= ON_IT_DEGREES) looked.merge(block, 1, Int::plus)
		}
		step?.let { block ->
			if (block in coal && view.tick - stepSince < STEP_LIMIT_TICKS) return MobOrder.StepOn(block)
			if (block in coal) unreached += block
			step = null
		}
		val open = coal.filter { (looked[it] ?: 0) < LOOK_TICKS && view.sees(it) }
		// The one the view is on its way to stays: no swinging to and fro while the feet move.
		val next = aim?.takeIf { it in open } ?: open.minByOrNull { Bearings.angleTo(view, it) }
		aim = next
		if (next != null) {
			hiddenSince = -1L
			return gaze(next, moving)
		}
		if (coal.isEmpty()) return MobOrder.Gaze(view.mobX, view.y, view.mobZ, moving)
		if (hiddenSince < 0) hiddenSince = view.tick
		if (view.tick - hiddenSince >= HIDDEN_TICKS && !isDrawing(view)) {
			if (unreached.containsAll(coal)) {
				// Everything was tried once: from the top.
				unreached.clear()
				looked.clear()
			}
			step = coal.filter { it !in unreached }.minByOrNull { Bearings.distance(view.x, view.z, BlockPos.getX(it) + 0.5, BlockPos.getZ(it) + 0.5) }
			stepSince = view.tick
			step?.let { return MobOrder.StepOn(it) }
		}
		return gaze(coal.minBy { Bearings.angleTo(view, it) }, moving)
	}

	private fun gaze(block: Long, moving: Boolean) = MobOrder.Gaze(BlockPos.getX(block) + 0.5, BlockPos.getY(block) + 1.0, BlockPos.getZ(block) + 0.5, moving)

	companion object {
		/** "65 or 66" on the forum; on the videos it was over at 57 and less, and not yet at 76 and more. */
		const val HEALTH = 66.0

		/** The largest pattern on the videos is 9 by 9. */
		private const val PATTERN_RADIUS = 6

		/** It is still drawing as long as a new block turned up this recently. A guess. */
		const val DRAWING_TICKS = 20L

		/** The view rests on a block when it is this near its middle. How exactly the server wants it is not known. */
		private const val ON_IT_DEGREES = 7.0

		/** A block that does not turn in so long a look is hidden from the server: over to the next. A guess. */
		const val LOOK_TICKS = 12
		const val HIDDEN_TICKS = 8L
		const val STEP_LIMIT_TICKS = 80L

		/** No pattern at all by then: it did not begin, hits tell. */
		private const val NOTHING_TICKS = 160L

		/** Twice what the players of the videos took. */
		const val SOLVE_LIMIT_TICKS = 400L

		/** The Temporal Pillar of the plaza pulls in whoever comes close: no fight within so many blocks of it. A guess of the research. */
		const val PILLAR_BLOCKS = 20.0
	}
}
