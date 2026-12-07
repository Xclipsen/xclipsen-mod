package de.xclipsen.ircbridge.hideonleaf

/**
 * Hold Right-Click ([HideonleafMacroOptions.holdClick]): instead of single clicks, the use key is held down on an
 * incoming bullet of our shulker, and vanilla uses the fight item at once and again every 4 ticks while it stays down.
 * The hold starts only [HideonleafMacroOptions.holdDelayMs] after the shulker threw the bullet: held right from the
 * throw, the first use would hit the bullet still at the shell and send it through the shulker. It ends as soon as the
 * bullet is deflected (no longer approaching), comes back within the shell distance, or is gone.
 */
internal object HideonleafBulletHold {
	/**
	 * Why the use key must stay up for an incoming bullet, or null to hold it. [ticksSinceThrow] is null for a bullet that
	 * was never seen at the shell (already in flight when the fight started): it waits for no delay.
	 */
	fun waitReason(ticksSinceThrow: Long?, delayTicks: Int, shulkerDistance: Double, minShulkerDistance: Double): String? = when {
		shulkerDistance <= minShulkerDistance -> "too close to the shulker (${HideonleafDebug.d2(shulkerDistance)})"
		ticksSinceThrow != null && ticksSinceThrow < delayTicks -> "hold delay ${ticksSinceThrow}/${delayTicks}t since the throw"
		else -> null
	}
}
