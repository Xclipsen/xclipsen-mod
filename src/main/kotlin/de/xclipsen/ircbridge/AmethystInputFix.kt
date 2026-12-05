package de.xclipsen.ircbridge

/**
 * Amethyst (iOS launcher) delivers every hardware-keyboard character twice on the GLFW path: once as a CharMods event that
 * falls back to the Char callback and once as a plain Char event, both queued in the same input poll. Only on Amethyst, a
 * character identical to the previous one within a few milliseconds is dropped; real repeated typing is far slower.
 */
object AmethystInputFix {
	private const val DUPLICATE_WINDOW_NANOS = 8_000_000L

	private val isAmethyst = System.getenv("AME_HOME") != null || System.getenv("POJAV_HOME") != null

	private var lastCodepoint = -1
	private var lastCharNanos = 0L

	/** Returns true when this character event is Amethyst's duplicate and must be dropped. */
	fun isDuplicateChar(codepoint: Int): Boolean {
		if (!isAmethyst) return false
		val now = System.nanoTime()
		val duplicate = codepoint == lastCodepoint && now - lastCharNanos < DUPLICATE_WINDOW_NANOS
		if (duplicate) {
			lastCodepoint = -1
			return true
		}
		lastCodepoint = codepoint
		lastCharNanos = now
		return false
	}
}
