package de.xclipsen.ircbridge

/**
 * Keeps Discord bot link codes out of IRC chat: IRC is public (Discord and every mod user), and anyone who sees a code
 * can redeem it for a mod credential of the player's account while it is valid. The bot tells players to run
 * `/irc link CODE`, which this mod does not have (codes belong to `/xclipsen link`), so a code typed into `/irc`, `/i`
 * or the IRC chat mode is refused locally.
 */
object IrcLinkCodeFilter {
	const val REFUSED_MESSAGE =
		"That looks like a link code, so it was not sent to IRC, where anyone could use it. Run /xclipsen link <code> instead (not needed while the mod is signed in)."

	/**
	 * "link CODE" (also with a leading "/irc", "/i" or "/xclipsen") or a bare 22-character link code as the whole
	 * message, or "link CODE" / "link: CODE" anywhere inside a longer message (such as the bot's whole DM line).
	 */
	fun looksLikeLinkCode(message: String): Boolean =
		LINK_CODE_MESSAGE.matches(message.trim().trim('`', '"', '\'').trim()) || EMBEDDED_LINK_CODE.containsMatchIn(message)

	private val LINK_CODE_MESSAGE = Regex("(?i)(?:/?(?:irc|i|xclipsen)\\s+)?(?:link\\s+)?[A-Za-z0-9_-]{22}")
	private val EMBEDDED_LINK_CODE = Regex("(?i)(?<![A-Za-z0-9_-])link\\s*:?\\s+[A-Za-z0-9_-]{22}(?![A-Za-z0-9_-])")
}
