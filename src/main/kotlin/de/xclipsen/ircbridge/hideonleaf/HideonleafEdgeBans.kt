package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep

/** How many failures of one teleport edge (from a cell onto a block) the bot takes before it bans the edge for a while. */
internal object HideonleafEdgeBans {
	const val FAILURES = 2
	/** A direct etherwarp onto the shulker's block that failed once is not tried again from that cell. */
	const val DIRECT_FAILURES = 1
	/** The failure says nothing about the edge. */
	const val NEVER = Int.MAX_VALUE

	/**
	 * For an etherwarp click that brought no teleport in time. Hypixel's [refusal] ([EtherwarpStep.refusalOf]) or a line with
	 * little room ([clearance], [EtherwarpRays.clearance]) blames the line: the same click would fail again, so one is
	 * enough. Without either it may as well be a lag spike. Too little mana is not the line's fault.
	 */
	fun afterNoTeleport(clearance: Double, refusal: String?): Int = when {
		refusal != null -> if (EtherwarpStep.isManaRefusal(refusal)) NEVER else 1
		clearance < EtherwarpRays.GOOD_CLEARANCE -> 1
		else -> FAILURES
	}
}
