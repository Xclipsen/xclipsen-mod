package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BotScreenPolicyTest {
	/** Travelling is always a hop state too. */
	private fun cause(kind: Kind, travelling: Boolean = false, hopping: Boolean = travelling) =
		BotScreenPolicy.stopCause(kind, travelling, hopping)

	@Test
	fun `a screen the server shows is a failsafe, also on a trip to another island`() {
		assertEquals(BotStopCause.FAILSAFE, cause(Kind.SERVER))
		assertEquals(BotStopCause.FAILSAFE, cause(Kind.SERVER, hopping = true))
		assertEquals(BotStopCause.FAILSAFE, cause(Kind.SERVER, travelling = true))
	}

	@Test
	fun `only the menu the bot asked for keeps it running, every other server screen stays a failsafe`() {
		assertNull(BotScreenPolicy.stopCause(Kind.SERVER, travelling = false, hopping = false, expectedMenu = true))
		assertEquals(BotStopCause.FAILSAFE, BotScreenPolicy.stopCause(Kind.SERVER, travelling = false, hopping = false, expectedMenu = false))
		// The exemption is for server menus only: the player's screens and loading screens keep their causes.
		assertEquals(BotStopCause.USER, BotScreenPolicy.stopCause(Kind.PLAYER, travelling = false, hopping = false, expectedMenu = true))
		assertEquals(BotStopCause.FAILSAFE, BotScreenPolicy.stopCause(Kind.LOADING, travelling = false, hopping = false, expectedMenu = true))
	}

	@Test
	fun `the player's own screens stop the hunt and hops quietly, the trip keeps running`() {
		assertEquals(BotStopCause.USER, cause(Kind.PLAYER))
		assertEquals(BotStopCause.USER, cause(Kind.PLAYER, hopping = true))
		assertNull(cause(Kind.PLAYER, travelling = true))
	}

	@Test
	fun `loading screens belong to hops and the trip, while hunting they are a failsafe`() {
		assertEquals(BotStopCause.FAILSAFE, cause(Kind.LOADING))
		assertNull(cause(Kind.LOADING, hopping = true))
		assertNull(cause(Kind.LOADING, travelling = true))
	}

	@Test
	fun `a disconnect from the pause menu is theirs, any other one alerts`() {
		val own = BotScreenPolicy.disconnectCause(pauseMenuOpen = true)
		assertEquals(BotStopCause.USER, own)
		assertFalse(own.alerts)
		val other = BotScreenPolicy.disconnectCause(pauseMenuOpen = false)
		assertEquals(BotStopCause.FAILSAFE, other)
		assertTrue(other.alerts)
	}

	@Test
	fun `a server menu right after the player's own press stops quietly, any other stays a failsafe`() {
		assertEquals(BotStopCause.USER, BotScreenPolicy.stopCause(Kind.SERVER, travelling = false, hopping = false, ownMenu = true))
		assertEquals(BotStopCause.FAILSAFE, BotScreenPolicy.stopCause(Kind.SERVER, travelling = false, hopping = false, ownMenu = false))
		// The menu the bot asked for still keeps it running; loading screens are never the player's.
		assertNull(BotScreenPolicy.stopCause(Kind.SERVER, travelling = false, hopping = false, expectedMenu = true, ownMenu = true))
		assertEquals(BotStopCause.FAILSAFE, BotScreenPolicy.stopCause(Kind.LOADING, travelling = false, hopping = false, ownMenu = true))
	}
}
