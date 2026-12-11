package de.xclipsen.testmod

import de.xclipsen.ircbridge.automation.travel.MovementInput
import de.xclipsen.ircbridge.automation.travel.WalkProfile
import net.minecraft.client.player.LocalPlayer
import kotlin.math.sqrt

/**
 * How smoothly the bot walks, sampled every client tick of an [AutoTest] run: the ticks the bot held the movement keys
 * while the player moved ([Counts.moving]), of those the ticks without forward ([Counts.released]: braking or coasting)
 * and the brakes (forward let go at more than [BRAKE_SPEED] blocks per tick). The walk's off-path columns and unplanned
 * drops come from the executor's `WALK off path` / `WALK unplanned drop` lines, falls from [SimPlayers.Counters]; the
 * report (`scripts/sim-autotest-report.py`) reads all of them. Logged at the end of the run as
 *
 * `[AutoTest] WALK moving=<ticks> released=<ticks> brakes=<n> falls=<n>`
 *
 * Client thread.
 */
object AutoTestWalk {
	/** Horizontal blocks per tick above which the player counts as moving. */
	private const val MOVING_SPEED = 0.1

	/** Forward let go above this speed (blocks per tick) counts as a brake. */
	private const val BRAKE_SPEED = 0.3

	/** A position change above this (blocks per tick) is a teleport, not walking. */
	private const val TELEPORT_DISTANCE = 3.0

	class Counts(var moving: Int = 0, var released: Int = 0, var brakes: Int = 0) {
		fun copy() = Counts(moving, released, brakes)

		operator fun minus(other: Counts) = Counts(moving - other.moving, released - other.released, brakes - other.brakes)
	}

	private val total = Counts()
	private var lastX = Double.NaN
	private var lastZ = Double.NaN
	private var lastForward = false

	fun sample(player: LocalPlayer) {
		val dx = player.x - lastX
		val dz = player.z - lastZ
		lastX = player.x
		lastZ = player.z
		val forward = MovementInput.active && MovementInput.forward
		val wasForward = lastForward
		lastForward = forward
		if (!MovementInput.active || dx.isNaN()) return
		val speed = sqrt(dx * dx + dz * dz)
		if (speed > TELEPORT_DISTANCE || speed < MOVING_SPEED) return
		total.moving++
		if (!forward) total.released++
		if (wasForward && !forward && speed > BRAKE_SPEED) total.brakes++
	}

	/** The counts so far (a travel leg takes one at its start and reports the difference). */
	fun snapshot(): Counts = total.copy()

	/** `-Dxclipsen.autotest.walkProfile=careful|follow`: the walk profile for this run, or [default] when unset. */
	internal fun profile(default: WalkProfile): WalkProfile =
		when (System.getProperty("xclipsen.autotest.walkProfile")?.trim()?.lowercase()) {
			"careful" -> WalkProfile.CAREFUL
			"follow" -> WalkProfile.FOLLOW
			else -> default
		}

	fun line(falls: Int): String = "WALK moving=${total.moving} released=${total.released} brakes=${total.brakes} falls=$falls"
}
