package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * The mining engine's camera on the blocks it digs (client thread): a hop onto the block ([hop]), then every tick a point
 * that glides over its face towards the next block ([tick], [FaceGlide]), seen from where the eye will be once the camera
 * gets there, so it stays on the block while the body moves. The crosshair box of the face ([AutoMinerTargeting.faceBox])
 * keeps the camera from ever slipping off.
 */
internal class AutoMinerCamera {
	private val glide = FaceGlide()

	/** The block the camera is on or turns to: still the last one while a pause runs before the hop to the next. */
	var block: BlockPos? = null
		private set
	/** The glide of the running dig heads for this block's side ([headed]; null: no next block known). */
	private var headedFor: BlockPos? = null
	private var headed = false
	private var box: HumanRotation.AimBox? = null
	private var boxEye: Vec3? = null
	private var boxPoint: Vec3? = null
	/** The last point of the block a ray from the eye reached. */
	private var inSight: Vec3? = null

	fun reset() {
		glide.clear()
		block = null
		headedFor = null
		headed = false
		box = null
		boxEye = null
		boxPoint = null
		inSight = null
	}

	/** Where the camera looks on [pos], or null while it is on another block. */
	fun pointOn(pos: BlockPos): Vec3? = if (pos == block) glide.point else null

	/**
	 * Turns to [point] on [pos], a move of its own: bell-shaped, a little softer than a flick, without a staged miss. Returns
	 * the ticks after which a dig must have started ([MAX_START_TICKS], more after a long turn).
	 */
	fun hop(client: Minecraft, player: LocalPlayer, pos: BlockPos, point: Vec3): Int {
		glide.enter(Vec3.atCenterOf(pos), point)
		block = pos
		inSight = point
		headed = false
		headedFor = null
		boxEye = null
		val eye = player.eyePosition
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		look(client, eye, pos, point, rotation)
		HumanRotation.setTarget(player, rotation[0], rotation[1], slack = SLACK, pace = HOP_PACE, overshoot = false, box = box, fresh = true)
		val degrees = hypot(Mth.wrapDegrees(rotation[0] - player.yRot).toDouble(), (rotation[1] - player.xRot).toDouble())
		val turn = HumanRotation.ticksFor(degrees, HOP_PACE) / HumanRotation.speedFactor
		return MAX_START_TICKS + ceil(turn - TURN_TICKS).toInt().coerceAtLeast(0)
	}

	/**
	 * The dig left the block (a part of its face the box missed is hidden): back to [point] and on from there without
	 * heading for the next block again.
	 */
	fun returnTo(client: Minecraft, player: LocalPlayer, pos: BlockPos, point: Vec3, next: BlockPos?) {
		hop(client, player, pos, point)
		headed = true
		headedFor = next
	}

	/**
	 * One tick on the block: with its dig running ([digging], about [ticksLeft] ticks more) the point glides towards [next];
	 * after the break it goes on over the mined block until the next [hop]. False when no point of the block is in sight
	 * any more.
	 */
	fun tick(client: Minecraft, player: LocalPlayer, digging: Boolean, broken: Boolean, next: BlockPos?, ticksLeft: Int): Boolean {
		val pos = block ?: return true
		val eye = player.eyePosition
		if (digging && (!headed || headedFor != next)) {
			headed = true
			headedFor = next
			glide.head(eye, next?.let(Vec3::atCenterOf), ticksLeft)
		}
		var point = (if (digging || broken) glide.advance() else glide.point) ?: return true
		if (!broken) {
			if (!AutoMinerTargeting.canHit(client, pos, point)) {
				// Glided behind an edge or out of reach: back to where the block was in sight, else to any part of it that is.
				point = inSight?.takeIf { AutoMinerTargeting.canHit(client, pos, it) } ?: AutoMinerTargeting.lazyAimPoint(client, pos, player.lookAngle) ?: return false
				glide.enter(Vec3.atCenterOf(pos), point)
				boxEye = null
			}
			inSight = point
		}
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		look(client, eye, pos, point, rotation)
		val ahead = (HumanRotation.lagSeconds * TICKS_PER_SECOND - HALF_TICK).coerceIn(0.0, MAX_AHEAD_TICKS)
		val seen = EtherwarpRays.rotationTo(
			eye.x + (player.x - player.xo) * ahead, eye.y + (player.y - player.yo) * ahead, eye.z + (player.z - player.zo) * ahead,
			point.x, point.y, point.z,
		)
		HumanRotation.glide(player, rotation[0], rotation[1], Mth.wrapDegrees(seen[0] - rotation[0]), seen[1] - rotation[1], SLACK, box)
		return true
	}

	/** The crosshair box of the face around [point], looked at again once the eye or the point moved on. */
	private fun look(client: Minecraft, eye: Vec3, pos: BlockPos, point: Vec3, rotation: FloatArray) {
		val fromEye = boxEye
		val fromPoint = boxPoint
		if (fromEye != null && fromPoint != null && fromEye.distanceToSqr(eye) < EYE_EPSILON_SQ && fromPoint.distanceToSqr(point) < BOX_POINT_STEP_SQ) return
		box = AutoMinerTargeting.faceBox(client, pos, point, rotation[0], rotation[1])
		boxEye = eye
		boxPoint = point
	}

	companion object {
		/** A hop takes this much longer than the engine's quickest turn; at 1.4 it peaks like la's own (22.9 * degrees^0.67 per second). */
		const val HOP_PACE = 1.1f
		/** Drift (degrees) around the gliding point. */
		private const val SLACK = 0.4f
		/** A dig that has not started by then never will: the crosshair does not find the block. */
		private const val MAX_START_TICKS = 9
		/** Turn time that [MAX_START_TICKS] already allows for. */
		private const val TURN_TICKS = 5.0
		private const val TICKS_PER_SECOND = 20.0
		/** The goal moves once per tick: on average it is half a tick behind the point already. */
		private const val HALF_TICK = 0.5
		private const val MAX_AHEAD_TICKS = 4.0
		private const val EYE_EPSILON_SQ = 1.0E-4
		/** The box is built around the point: every this many blocks (squared) of its way anew. */
		private const val BOX_POINT_STEP_SQ = 0.0225
	}
}
