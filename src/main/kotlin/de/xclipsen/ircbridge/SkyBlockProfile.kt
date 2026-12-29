package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.safety.BotChat
import net.minecraft.client.Minecraft
import java.util.Locale

/**
 * The SkyBlock profile the player is on, for what belongs to a profile and not to the whole account. The id comes from
 * Hypixel's chat line "Profile ID: …", which arrives on every SkyBlock server; the name from its other profile lines and the
 * tab list. Sends nothing. Client thread.
 */
internal object SkyBlockProfile {
	/** The profile's UUID in lower case (with "-alpha" on the alpha server); null until Hypixel names it, and after a switch. */
	var id: String? = null
		private set

	/** The profile's fruit name in lower case; null until it is known. */
	var name: String? = null
		private set

	private var idAt = NEVER
	private var nameAt = NEVER

	/** A server chat line, also one another mod hides (`GAME_CANCELED`). */
	fun onMessage(line: String) {
		if ("rofile" !in line) return
		val client = Minecraft.getInstance()
		client.execute { onMessage(line, isAlpha(client.currentServer?.ip), System.currentTimeMillis()) }
	}

	internal fun onMessage(line: String, alpha: Boolean, now: Long) {
		val text = BotChat.plain(line)
		ID_LINE.matchEntire(text)?.let { match ->
			val shown = match.groupValues[1].lowercase(Locale.ROOT) + if (alpha) ALPHA_SUFFIX else ""
			// Another profile than before: an older name belongs to the old one.
			if (id != null && shown != id && !isFresh(nameAt, now)) name = null
			id = shown
			idAt = now
			return
		}
		CHANGED_LINE.matchEntire(text)?.let { match ->
			id = null
			named(match.groupValues[1], now)
			return
		}
		PLAYING_LINE.matchEntire(text)?.let { match ->
			// Comes together with the id line, before or after it; an id from earlier is the old profile's.
			if (name != null && name != clean(match.groupValues[1]) && !isFresh(idAt, now)) id = null
			named(match.groupValues[1], now)
		}
	}

	/** The tab list's [lines]. Its name is behind for a moment after a switch, so a fresh chat line counts more. */
	fun onTab(lines: List<String>, now: Long) {
		if (isFresh(idAt, now) || isFresh(nameAt, now)) return
		val shown = lines.firstNotNullOfOrNull { TAB_LINE.matchEntire(it.trim()) }?.let { clean(it.groupValues[1]) } ?: return
		if (shown == name) return
		// A switch whose chat lines never came.
		if (name != null) id = null
		name = shown
	}

	/** Left the server, or another Minecraft account. */
	fun reset() {
		id = null
		name = null
		idAt = NEVER
		nameAt = NEVER
	}

	private fun named(shown: String, now: Long) {
		name = clean(shown)
		nameAt = now
	}

	private fun isFresh(at: Long, now: Long): Boolean = at != NEVER && now - at < FRESH_MS

	private fun clean(shown: String): String = shown.trim().lowercase(Locale.ROOT)

	/** Hypixel's test server has copies of the profiles with the same ids. */
	internal fun isAlpha(address: String?): Boolean = address?.trim()?.lowercase(Locale.ROOT)?.startsWith("alpha.") == true

	/** How [id] looks. */
	val ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}(-alpha)?")
	private const val ALPHA_SUFFIX = "-alpha"
	private val ID_LINE = Regex("Profile ID: ([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})")
	private val CHANGED_LINE = Regex("Your profile was changed to: ([A-Za-z ]{1,24}?)(?: \\(Co-op\\))?")
	private val PLAYING_LINE = Regex("You are playing on profile: ([A-Za-z ]{1,24}?)(?: \\(Co-op\\))?")

	/** With a sign after the name for Ironman, Bingo and Stranded. */
	private val TAB_LINE = Regex("Profile: ([A-Za-z]{1,24}(?: [A-Za-z]{1,24})?)[^A-Za-z]*")
	private const val FRESH_MS = 10_000L
	private const val NEVER = Long.MIN_VALUE
}
