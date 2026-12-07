package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Looking around while the bot watches from a scouting vantage: a random sequence of sweeps, glances across, returns
 * to the scouted area and small adjustments, with pauses in between. Every watch draws its own style (preferred sweep
 * side, sweep width, turn pace, pause length), so no two watches look alike. Tick-driven; the turns run through
 * [HumanRotation] as loose aims. With Look Around off ([HideonleafMacroOptions.lookAround]) there are no glances: the
 * camera holds its direction with the idle drift.
 */
internal object HideonleafLook {
	private val random = Random()
	private var anchorYaw = 0.0f
	private var anchorPitch = 0.0f
	private var ticks = 0
	private var nextGlanceTick = 0
	private var glances = 0
	private var offsetYaw = 0.0f
	private var side = 1
	private var spread = 60.0f
	private var pace = 1.5f
	private var pauseScale = 1.0

	/** Starts a new watch facing the scouted area around [centerX]/[centerY]/[centerZ]. */
	fun begin(player: LocalPlayer, centerX: Double, centerY: Double, centerZ: Double) {
		val eyeY = player.y + player.eyeHeight
		val dx = centerX - player.x
		val dz = centerZ - player.z
		if (sqrt(dx * dx + dz * dz) < 4.0) {
			// Standing in the area itself: look around from the current heading, slightly down.
			anchorYaw = player.yRot
			anchorPitch = 5.0f + random.nextFloat() * 15.0f
		} else {
			val rotation = EtherwarpRays.rotationTo(player.x, eyeY, player.z, centerX, centerY, centerZ)
			anchorYaw = rotation[0]
			anchorPitch = rotation[1].coerceIn(-20.0f, 45.0f)
		}
		ticks = 0
		glances = 0
		offsetYaw = Mth.wrapDegrees(player.yRot - anchorYaw).coerceIn(-150.0f, 150.0f)
		side = if (random.nextBoolean()) 1 else -1
		spread = 45.0f + random.nextFloat() * 75.0f
		pace = 1.3f + random.nextFloat() * 0.9f
		pauseScale = 0.7 + random.nextDouble() * 0.8
		nextGlanceTick = 1 + random.nextInt(6)
		HideonleafDebug.log {
			"LOOK watch anchor=${HideonleafDebug.rot(anchorYaw, anchorPitch)} side=$side spread=${HideonleafDebug.a1(spread)} " +
				"pace=${HideonleafDebug.a1(pace)} pauses=${HideonleafDebug.d2(pauseScale)}"
		}
	}

	/** Once per tick while watching: starts the next glance when the previous one and its pause are over. */
	fun tick(player: LocalPlayer) {
		if (!HideonleafMacroOptions.lookAround) {
			// A glance already running ends where it was going; after that the camera only drifts.
			HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
			return
		}
		if (++ticks < nextGlanceTick) return
		val previous = offsetYaw
		val roll = random.nextDouble()
		val kind: String
		if (glances == 0 || roll < 0.15) {
			kind = "centre"
			offsetYaw = (random.nextFloat() - 0.5f) * 24.0f
		} else if (roll < 0.55) {
			kind = "sweep"
			var next = offsetYaw + side * (25.0f + random.nextFloat() * 45.0f)
			if (abs(next) > spread) {
				side = -side
				next = offsetYaw + side * (25.0f + random.nextFloat() * 45.0f)
			}
			offsetYaw = next.coerceIn(-spread, spread)
		} else if (roll < 0.8) {
			kind = "across"
			side = -side
			offsetYaw = side * spread * (0.4f + random.nextFloat() * 0.6f)
		} else {
			kind = "adjust"
			offsetYaw = (offsetYaw + (random.nextFloat() - 0.5f) * 30.0f).coerceIn(-spread, spread)
		}
		val pitch = (anchorPitch + (random.nextFloat() - 0.55f) * 24.0f).coerceIn(-35.0f, 60.0f)
		val turnPace = pace * (0.8f + random.nextFloat() * 0.45f)
		HumanRotation.setTarget(player, anchorYaw + offsetYaw, pitch, slack = HumanRotation.LOOK_SLACK, pace = turnPace)
		glances++
		// Turn time (about 60 ms + 1 ms per degree, scaled by the pace and the look speed) plus a pause to look.
		val turnTicks = ((60.0 + abs(offsetYaw - previous)) * turnPace / (50.0 * HumanRotation.speedFactor)).toInt()
		nextGlanceTick = ticks + turnTicks + ((4 + random.nextInt(26)) * pauseScale).toInt()
		HideonleafDebug.log { "LOOK $kind yaw-off=${HideonleafDebug.a1(offsetYaw)} pitch=${HideonleafDebug.a1(pitch)} next in ${nextGlanceTick - ticks}t" }
	}
}
