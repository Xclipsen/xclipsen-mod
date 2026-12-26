package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The keys of a walk while the body is in the water (pure, unit-tested), in place of [WalkSteering]'s: [WalkFollower] says
 * where the way goes on and where the bank is, [LiquidSteering] what a swimmer presses for it. The body goes where the camera
 * looks, so the forward key waits for it to come round; where it comes no further, as over the last block, the other keys help.
 */
internal class WaterSteering(private val cells: WarpCells) {
	/** Forward (+1) / back (-1), left (+1) / right (-1): only the forward key while the camera comes round. */
	var forward = 0
		private set
	var left = 0
		private set
	var jump = false
		private set
	var sprint = false
		private set
	/** Where the camera looks up or down for a swim; NaN when it stays as the walk has it. */
	var pitch = Float.NaN
		private set

	/** The body is in water, or was a moment ago and comes down into it or onto the bank again: these keys count. */
	var afloat = false
		private set
	/** Too far under water to have the eyes out of it in a moment, as a warp needs them. */
	var deep = false
		private set
	/** On its way up, or until the camera has come round, the body gets no further. */
	val waits: Boolean get() = afloat && forward == 0 && left == 0

	/** The air is short: no swim until there is enough of it again. */
	private var breathes = false
	private var lastY = Double.NaN
	private var climbed = 0.0
	/** Height of the feet when they were last in the water. */
	private var wetY = 0.0

	/** Every tick, whatever the walk does: whether [body] is [afloat]. On a stair under water it walks and jumps. */
	fun look(body: WalkSteering.Body): Boolean {
		climbed = if (lastY.isNaN()) 0.0 else body.y - lastY
		lastY = body.y
		if (body.water > 0.0) wetY = body.y
		afloat = if (body.water > 0.0) cell(body)?.let { LiquidCells.wet(cells, it) } != false else afloat && !body.onGround && body.y > wetY - FALLS
		return afloat
	}

	/** The body was somewhere else (a warp landed): it is in no water it does not feel. */
	fun reset() {
		afloat = false
		lastY = Double.NaN
	}

	/** The keys along [steer] for the prices of [physics]; without it the body only stays at the surface. [upright]: it does not swim. */
	fun update(steer: WalkFollower.Steer?, body: WalkSteering.Body, physics: LiquidPhysics, upright: Boolean = false) {
		val along = steer != null && steer.water > 0.0
		val cell = cell(body)
		val wades = cell != null && LiquidCells.kind(cells, cell) == LiquidCells.WADE
		// The game measures only as far up as the body reaches.
		val depth = if (body.eyesUnder && cell != null && !wades) LiquidCells.surfaceY(cells, cell) - body.y else body.water
		deep = body.eyesUnder && (!body.swimming || depth > SWIM_DEPTH)
		breathes = body.air < if (breathes) RESTED else SHORT_OF_AIR
		val keys = LiquidSteering.keys(
			LiquidSteering.State(
				depth = depth,
				eyesUnder = body.eyesUnder,
				lid = body.eyesUnder && (cell == null || LiquidCells.pressed(cells, body.x, body.y, body.z)),
				climbed = climbed,
				onGround = body.onGround,
				swimming = body.swimming,
				wades = wades,
				long = along && !upright && !breathes && (body.swimming || physics.swims(steer.water)),
				left = if (along) steer.bank else Double.MAX_VALUE,
				rise = if (along && wades) steer.bankTop - LiquidCells.feetY(cells, cell) else 0.0,
				stepHeight = body.stepHeight,
			),
		)
		jump = keys.jump
		forward = 0
		left = 0
		if (steer != null && keys.forward && !steer.brake) {
			val dx = steer.targetX - body.x
			val dz = steer.targetZ - body.z
			val near = hypot(steer.lookX - body.x, steer.lookZ - body.z) < NEAR
			if (!near && aside(steer, body) < TURNS) {
				forward = 1
			} else if (hypot(dx, dz) > CENTRED && (near || abs(Mth.wrapDegrees(body.targetYaw - body.yaw)) < SETTLED)) {
				val axes = TravelKeys.keyAxes(body.yaw, dx, dz, hypot(dx, dz) * TravelKeys.KEY_DEADZONE)
				forward = axes[0]
				left = axes[1]
			}
		}
		sprint = keys.sprint && forward > 0
		pitch = if (steer != null) keys.pitch else Float.NaN
	}

	private fun cell(body: WalkSteering.Body): Long? = LiquidCells.standingCell(cells, body.x, body.y, body.z)

	/** How far (degrees) the way is off the camera when the keys are read. */
	private fun aside(steer: WalkFollower.Steer, body: WalkSteering.Body): Double {
		val yaw = TravelKeys.keyYaw(body.yaw, body.yawSpeed, body.targetYaw)
		return abs(Mth.wrapDegrees(EtherwarpRays.yawOf(steer.targetX - body.x, steer.targetZ - body.z) - yaw)).toDouble()
	}

	private companion object {
		/** Further off the camera than this (degrees) the forward key leads away from the way. */
		const val TURNS = 50.0
		/** For a point as near as this (blocks, sideways) the camera does not turn, and this near no key goes there. */
		const val NEAR = 1.2
		/** With less than this (degrees) of its turn left the camera looks aside of the way for good, as off a drop beside a waterfall. */
		const val SETTLED = 5.0
		const val CENTRED = 0.2
		/** Below the place where it was in the water by this much (blocks) the body falls. */
		const val FALLS = 1.0
		/** A swim along the surface is no deeper than this. */
		const val SWIM_DEPTH = 1.4
		/** Ticks of air: a swim comes up when it has less than this, half a second before it would hurt at the latest, and goes on from here. */
		const val SHORT_OF_AIR = 40.0
		const val RESTED = 250.0
	}
}
