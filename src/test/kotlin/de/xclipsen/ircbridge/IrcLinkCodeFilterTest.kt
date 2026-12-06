package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IrcLinkCodeFilterTest {
	private val code = "AbCdEfGhIjKlMnOpQrSt-_"

	@Test
	fun `refuses link codes in the forms the bot and players use`() {
		for (message in listOf(
			"link $code",
			"LINK $code",
			"  link   $code  ",
			code,
			"/irc link $code",
			"irc link $code",
			"/xclipsen link $code",
			"`/irc link $code`",
			"\"$code\"",
			"Run `/irc link $code` in Minecraft before it expires.",
			"my link: $code",
			"/link $code please",
		)) {
			assertTrue(IrcLinkCodeFilter.looksLikeLinkCode(message), message)
		}
	}

	@Test
	fun `lets normal messages through`() {
		for (message in listOf(
			"hello",
			"link",
			"link me the video",
			"check this link",
			"link ${code}x",
			"link ${code.dropLast(1)}",
			"${code}x",
			"https://example.com/$code",
		)) {
			assertFalse(IrcLinkCodeFilter.looksLikeLinkCode(message), message)
		}
	}
}
