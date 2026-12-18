package de.xclipsen.ircbridge.automation.travel

/**
 * Columns a bot never stands in: no walk cell, teleport landing or settle inside (a column spans every height). Each
 * host passes its own ([TravelPlanRequest.noGo], [TravelRays.settle], [TravelRays.isStandable]); [NONE] allows all.
 */
internal fun interface NoGoColumns {
	fun contains(x: Int, z: Int): Boolean

	companion object {
		val NONE = NoGoColumns { _, _ -> false }
	}
}
