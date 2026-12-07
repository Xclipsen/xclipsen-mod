package de.xclipsen.ircbridge.hideonleaf

/**
 * Hold Right-Click ([HideonleafMacroOptions.holdClick]): instead of single clicks, the use key is held down for the whole
 * engagement, and vanilla uses the fight item at once and again every 4 ticks while it stays down, so no bullet slips
 * through between two clicks. The hold latches once the engagement's first bullet of our shulker has flown
 * [HideonleafMacroOptions.holdDistance] from the shulker centre: held right from the throw, the first use would hit the
 * bullet still at the shell and send it through the shulker. Latched, it stays down until the fight ends, through
 * deflects and re-throws; only the AOTV in hand or a player or NPC under the crosshair keep it up meanwhile, and it
 * resumes as soon as they are gone. Every new engagement (a fight start or a re-engage) latches anew.
 */
internal object HideonleafBulletHold {
	/**
	 * Why the hold must not latch yet, or null to latch it now. [shulkerDistance] is the distance of the engagement's
	 * bullet from the shulker centre, null without one; it latches from [holdDistance] on.
	 */
	fun latchReason(shulkerDistance: Double?, holdDistance: Double): String? = when {
		shulkerDistance == null -> "no bullet coming yet"
		shulkerDistance < holdDistance ->
			"bullet ${HideonleafDebug.d2(shulkerDistance)} from the shulker, holding from ${HideonleafDebug.d2(holdDistance)}"
		else -> null
	}
}
