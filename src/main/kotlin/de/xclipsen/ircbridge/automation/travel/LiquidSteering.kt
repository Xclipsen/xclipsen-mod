package de.xclipsen.ircbridge.automation.travel

import kotlin.math.abs

/**
 * The keys of one tick in water or lava, the way a player swims (pure): the jump key held to float and let go as the body
 * leaves the liquid, so that no jump comes of it on the bank, and a sprint swim over long water. Forward is where the walk
 * looks; the camera only looks up or down for the swim.
 */
internal object LiquidSteering {
	/** [pitch]: where the camera looks for the swim, NaN when it stays as the walk has it. */
	class Keys(val forward: Boolean, val jump: Boolean, val sprint: Boolean, val pitch: Float = Float.NaN)

	class State(
		/** Liquid over the feet up to its surface, and whether the eyes are under water. */
		val depth: Double,
		val eyesUnder: Boolean,
		/** Something over the water holds the body down ([LiquidCells.lid]); the walk then looks along [LiquidCells.wayUp]. */
		val lid: Boolean,
		/** How much higher the feet are than a tick ago. */
		val climbed: Double,
		val onGround: Boolean,
		val swimming: Boolean,
		/** There is a floor a block down at most ([LiquidCells.WADE], or lava one deep). */
		val wades: Boolean,
		/** The water ahead is long enough to swim ([LiquidPhysics.swims]); never in lava. */
		val long: Boolean,
		/** Blocks to the bank, or to where a warp starts. */
		val left: Double,
		/** How high the bank's top is over the floor the body wades on, and the step height it has now. */
		val rise: Double,
		val stepHeight: Double,
	)

	fun keys(state: State): Keys {
		val atBank = state.left < AT_BANK
		if (state.wades) return Keys(forward = true, jump = atBank && state.depth > 0.0 && state.rise > state.stepHeight, sprint = true)
		if (state.long && state.left > SWIM_ENDS && state.depth < DEEP) {
			// Down until the swim begins, then at the depth where it does not come up.
			val pitch = if (state.swimming) ((SWIM_DEPTH - state.depth) * PITCH_PER_BLOCK).coerceIn(MAX_UP, MAX_DOWN).toFloat() else DIVE_PITCH
			return Keys(forward = true, jump = false, sprint = true, pitch)
		}
		// Held all the way: the body bobs out of the water, which is quicker, and at a bank that lifts it out even from a low surface.
		val stands = state.onGround && state.depth <= LiquidCells.JUMP_DEPTH
		// Under water it comes up before it goes on, but not when it does not come up here.
		val rises = !state.lid && abs(state.climbed) > STILL
		return Keys(forward = !state.eyesUnder || !rises, jump = !stands && !(atBank && state.depth <= 0.0), sprint = false)
	}

	private const val AT_BANK = 0.8
	/** A height that changes less in a tick does not change: a body rises by 0.1 and more. */
	private const val STILL = 0.01
	/** This far before the bank or the warp's place the swim ends: the body stands upright 3 ticks later. */
	private const val SWIM_ENDS = 1.6
	private const val SWIM_DEPTH = 1.05
	/** From deeper it comes straight up first: down there the way at the surface may lead through a wall. */
	private const val DEEP = 2.5
	private const val DIVE_PITCH = 25.0f
	private const val PITCH_PER_BLOCK = 60.0
	private const val MAX_UP = -30.0
	private const val MAX_DOWN = 35.0
}
