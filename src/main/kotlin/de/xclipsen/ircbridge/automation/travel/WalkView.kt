package de.xclipsen.ircbridge.automation.travel

import net.minecraft.util.Mth
import kotlin.math.abs

/**
 * When the view of a walk moves: a hand on a mouse turns it now and then and leaves it alone in between, not a little in every
 * tick. It rests while the way ahead lies within a few degrees of it (drawn anew for each rest) and then turns until it is there.
 */
internal class WalkView(private val random: java.util.Random = java.util.Random()) {
	private var rests = false
	private var calm = 0.0f

	/** Whether a view at [viewYaw]/[viewPitch] turns in this tick, with the way ahead at [yaw]/[pitch]. */
	fun turns(yaw: Float, pitch: Float, viewYaw: Float, viewPitch: Float): Boolean {
		val aside = abs(Mth.wrapDegrees(yaw - viewYaw))
		val over = abs(pitch - viewPitch) * PITCH_SHARE
		if (rests) {
			rests = aside <= calm && over <= calm
		} else if (aside <= THERE && over <= THERE) {
			rests = true
			calm = CALM + random.nextFloat() * CALM_SPREAD
		}
		return !rests
	}

	/** The next view turns to the way at once. */
	fun reset() {
		rests = false
	}

	private companion object {
		val THERE = (System.getProperty("wv.there") ?: "1.5").toFloat()
		val CALM = (System.getProperty("wv.calm") ?: "6").toFloat()
		val CALM_SPREAD = (System.getProperty("wv.spread") ?: "4").toFloat()
		/** Up and down the view may lie further off. */
		val PITCH_SHARE = (System.getProperty("wv.pitch") ?: "0.5").toFloat()
	}
}
