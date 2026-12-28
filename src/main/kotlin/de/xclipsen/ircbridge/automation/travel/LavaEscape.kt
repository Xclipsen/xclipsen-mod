package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.tags.FluidTags
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Gets a body that fell into lava, or is about to, onto a safe stand: the click of the AOTV that [LavaRescue] finds goes through
 * the walk's own [step], and until it lands, or without one, the body swims for the nearest bank. [warped] hears of every landing
 * and says whether there is anything to warp with again.
 */
internal class LavaEscape(
	private val cells: WarpCells,
	private val step: EtherwarpStep,
	private val warped: () -> Boolean,
	private val log: (String) -> Unit,
) {
	enum class State {
		IN,

		/** On its feet again. */
		OUT,

		/** Nothing leads out of here. */
		LOST,

		/** A teleport no click of this rescue explains. */
		ELSEWHERE,
	}

	private var rescue = LavaRescue(cells, 0.0, 0.0)
	private var gear: WarpGear? = null
	private var aim: LavaRescue.Aim? = null
	/** A click brought the body here, and it has not been in the lava since. */
	private var landed = false
	/** The swim to the nearest bank ([LavaRescue.shore]). */
	private var way: LongArray? = null
	private var ticks = 0
	private var lostTicks = 0
	private var lastY = 0.0

	/** A new fall, with what the player can teleport with now, if anything. */
	fun begin(player: LocalPlayer, gear: WarpGear?) {
		use(gear)
		landed = false
		way = null
		ticks = 0
		lostTicks = 0
		lastY = player.y
	}

	private fun use(gear: WarpGear?) {
		this.gear = gear
		aim = null
		rescue = LavaRescue(cells, if (gear != null && gear.transmissionSlot >= 0) gear.transmissionRange else 0.0, if (gear != null && gear.slot >= 0) gear.range else 0.0)
	}

	/** Every tick until it is no longer [State.IN]; the keys are the caller's again then. */
	fun tick(client: Minecraft, player: LocalPlayer, physics: WalkPhysics): State {
		ticks++
		if (step.isActive) when (val result = step.tick(client)) {
			EtherwarpStep.Result.Running -> if (step.isLanding && step.flightTicks > ANSWER_TICKS) turnedDown("no answer")
			is EtherwarpStep.Result.Landed -> landed()
			is EtherwarpStep.Result.Failed -> when {
				result.surprise -> return State.ELSEWHERE
				result.elsewhere -> landed()
				result.noMana -> use(null)
				else -> turnedDown(result.reason)
			}
		}
		val inLava = player.isInLava
		if (!inLava && (player.onGround() || player.isInWater)) {
			step.finish(keepCamera = true)
			WalkKeys.release()
			return State.OUT
		}
		if (!step.isLanding) {
			// After a warp over a floor the body only has to come down; one that bobs out of the lava comes back into it.
			if (inLava) landed = false
			if (!landed || LiquidCells.overLava(cells, player.blockX, player.blockY, player.blockZ)) aim(player) else drop()
		}
		// The click lands wherever the body is by then; a key still held would jump or run off the stand again.
		if (step.isLanding) WalkKeys.release() else swim(player, physics)
		lostTicks = if (inLava && way == null && !step.isActive && rescue.searched) lostTicks + 1 else 0
		return if (lostTicks > LOST_TICKS || ticks > MAX_TICKS) State.LOST else State.IN
	}

	private fun landed() {
		landed = true
		aim?.let(rescue::landed)
		drop()
		if (!warped()) use(null)
	}

	private fun drop() {
		if (step.isActive) step.finish(keepCamera = true)
		aim = null
	}

	private fun turnedDown(reason: String) {
		aim?.let(rescue::refuse)
		drop()
		log("LAVA click turned down: $reason")
	}

	/** The best click from where the body is now; the camera stays on the one it turns to until that is out of reach ([LavaRescue.aim]). */
	private fun aim(player: LocalPlayer) {
		val before = aim
		val best = rescue.aim(player.x, player.y, player.z, player.yRot, player.xRot, before)
		aim = best
		val gear = gear
		if (best == null || gear == null) return step.finish(keepCamera = true)
		if (best.point === before?.point) return
		step.beginRunning(
			if (best.sneak) gear.slot else gear.transmissionSlot, best.target, best.landing, if (best.sneak) gear.range else gear.transmissionRange,
			best.point, !best.sneak, TURN_PACE, upright = if (best.up) floatArrayOf(best.yaw, best.pitch) else null,
		) { cell -> if (best.up) LavaRescue.rises(player.y, cell) else LiquidCells.kind(cells, cell) == LiquidCells.DRY }
		// An etherwarp sneaks at once. A transmission clicks from anywhere, and its look stays on the point whatever cell it leads to by now.
		step.atLaunch = best.sneak
		log("LAVA aim ${if (best.up) "straight up" else Traveler.short(best.landing)}${if (best.sneak) " by etherwarp" else ""}, ${Traveler.fmt(best.ticks)}t away")
	}

	/** The keys towards the bank, whatever the camera looks at, and the jump key held as in water ([LiquidSteering]). */
	private fun swim(player: LocalPlayer, physics: WalkPhysics) {
		if (way == null || ticks % WAY_TICKS == 0) way = rescue.shore(player.x, player.y, player.z, physics)
		WalkKeys.release()
		val way = way
		val next = way?.getOrNull(1)
		if (next != null) {
			val dx = BlockPos.getX(next) + 0.5 - player.x
			val dz = BlockPos.getZ(next) + 0.5 - player.z
			// The keys do not need the camera, and the next click may be on the other side: it only turns to the bank when there is none.
			if (rescue.searched && !step.isActive) HumanRotation.setTarget(player, EtherwarpRays.yawOf(dx, dz), 0.0f, track = true, pace = TURN_PACE)
			val far = hypot(dx, dz).coerceAtLeast(1.0E-3)
			val keys = TravelKeys.keyAxes(player.yRot, dx / far, dz / far, TravelKeys.KEY_DEADZONE)
			WalkKeys.forward = keys[0] > 0
			WalkKeys.back = keys[0] < 0
			WalkKeys.left = keys[1] > 0
			WalkKeys.right = keys[1] < 0
		}
		val start = way?.first()
		val bank = way?.last()
		val wades = start != null && WalkCells.holds(cells, BlockPos.getX(start), BlockPos.getY(start) - 1, BlockPos.getZ(start))
		WalkKeys.jump = LiquidSteering.keys(
			LiquidSteering.State(
				depth = player.getFluidHeight(FluidTags.LAVA),
				eyesUnder = false,
				lid = false,
				climbed = player.y - lastY,
				onGround = player.onGround(),
				swimming = false,
				wades = wades,
				long = false,
				left = if (bank == null) Double.MAX_VALUE else {
					maxOf(abs(BlockPos.getX(bank) + 0.5 - player.x), abs(BlockPos.getZ(bank) + 0.5 - player.z)) - 0.5 - WalkCells.BODY_HALF_WIDTH
				},
				rise = if (start == null || bank == null) 0.0 else WalkCells.feetY(cells, bank) - BlockPos.getY(start),
				stepHeight = physics.stepHeight,
			),
		).jump
		lastY = player.y
	}

	companion object {
		/** Without an answer for so many ticks after a click another one is aimed: 5 to 6 are usual. */
		const val ANSWER_TICKS = 12
		private const val WAY_TICKS = 5
		/** Two hits of the lava; a `/warp` out of it takes 30 to 50 ticks more. */
		private const val LOST_TICKS = 10
		/** The longest swim ([LavaRescue.shore]) takes about 300. */
		private const val MAX_TICKS = 400
		private const val TURN_PACE = 1.1f
	}
}
