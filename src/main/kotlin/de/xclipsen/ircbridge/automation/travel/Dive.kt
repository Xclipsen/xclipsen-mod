package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.hypot

/**
 * From the surface to the ground under it at [cell] ([LiquidCells.ground]), standing there, and up again for air (pure,
 * unit-tested): the keys of one body for as long as it is to stay there. It sinks with the sneak key once it is over the middle of
 * the cell and has breathed in, and goes up while the air still lasts for that.
 */
internal class Dive(cells: WarpCells, val cell: Long) {
	enum class State {
		/** At the surface or on the way there, until there is air enough and the cell is below. */
		RISES,
		SINKS,
		STANDS,
		/** Pushed too far off to come back with these keys. */
		OFF,
		/** It does not get down. */
		STUCK,
	}

	var state = State.RISES
		private set

	/** Ticks until it has to go up for air; endless with the eyes out of the water. */
	var spare = Double.MAX_VALUE
		private set

	var forward = 0
		private set
	var left = 0
		private set
	var jump = false
		private set
	var sneak = false
		private set

	private val x = BlockPos.getX(cell) + 0.5
	private val z = BlockPos.getZ(cell) + 0.5
	private val feet = WalkCells.feetY(cells, cell)
	private val top = LiquidCells.surfaceY(cells, LiquidCells.surface(cells, cell) ?: cell)
	private val covered = top - feet > WalkCells.EYE_HEIGHT
	private var ticks = 0

	/** One tick of [body], which moves in water by [physics] and has [air] for so many ticks ([AirGauge]). */
	fun update(body: WalkSteering.Body, physics: LiquidPhysics, air: Double): State {
		spare = if (covered) air - RESERVE - (top - body.y).coerceAtLeast(0.0) / RISE else Double.MAX_VALUE
		val dx = x - body.x
		val dz = z - body.z
		val off = hypot(dx, dz)
		val here = body.onGround && abs(body.y - feet) < LEVEL
		ticks++
		state = when {
			off > REACH -> State.OFF
			state == State.STANDS && here && off < HOLDS && spare > 0.0 -> State.STANDS.also { ticks = 0 }
			ticks > MAX_TICKS -> State.STUCK
			here && off < NEAR && hypot(body.vx, body.vz) < STILL && spare > 0.0 -> State.STANDS
			state == State.RISES && covered && (body.eyesUnder || air < RESTED) -> State.RISES
			state != State.RISES && spare <= 0.0 -> State.RISES
			state == State.RISES && !here && off > NEAR -> State.RISES
			else -> State.SINKS
		}
		steer(body, physics, dx, dz)
		return state
	}

	private fun steer(body: WalkSteering.Body, physics: LiquidPhysics, dx: Double, dz: Double) {
		jump = state == State.RISES && !(body.onGround && body.water <= LiquidCells.JUMP_DEPTH)
		// On the rim of something higher beside the cell a sneak would hold the body there.
		val rim = body.onGround && body.y > feet + LEVEL
		// A tick of a key goes further than the cell is wide with Depth Strider; not so with the sneak key.
		val coarse = physics.wade > NEAR
		sneak = state == State.SINKS && !rim && (coarse || !body.onGround)
		val slide = physics.wade * if (sneak) SNEAK_SHARE else 1.0
		val axes = TravelKeys.keyAxes(body.yaw, dx - body.vx * physics.coast, dz - body.vz * physics.coast, maxOf(CENTRED, slide / 2.0))
		val steers = state == State.RISES || state == State.SINKS
		forward = if (steers) axes[0] else 0
		left = if (steers) axes[1] else 0
	}

	private companion object {
		/** Blocks per tick up with the jump key held. */
		const val RISE = 0.13
		/** Ticks of air that are never planned with: the eyes come out a little later than the count says, or the server lags. */
		const val RESERVE = 50.0
		/** With less air than this it breathes on first: out of the water it comes back four times as fast as it goes. */
		const val RESTED = 280.0
		/** Longer than it takes to breathe in and get down from any depth. */
		const val MAX_TICKS = 400

		const val LEVEL = 0.1
		/** Horizontally: it stands this near to the middle of the cell, is steered to it from this far off, holds up to here, and gives up there. */
		const val NEAR = 0.25
		const val CENTRED = 0.08
		const val HOLDS = 0.5
		const val REACH = 2.0
		const val STILL = 0.02
		const val SNEAK_SHARE = 0.3
	}
}
