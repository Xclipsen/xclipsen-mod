package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafScreenPolicy.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafScreenPolicyTest {
	/** Travelling is always a hop state too. */
	private fun cause(kind: Kind, travelling: Boolean = false, hopping: Boolean = travelling) =
		HideonleafScreenPolicy.stopCause(kind, travelling, hopping)

	@Test
	fun `a screen the server shows is a failsafe, also on the trip to Galatea`() {
		assertEquals(HideonleafStopCause.FAILSAFE, cause(Kind.SERVER))
		assertEquals(HideonleafStopCause.FAILSAFE, cause(Kind.SERVER, hopping = true))
		assertEquals(HideonleafStopCause.FAILSAFE, cause(Kind.SERVER, travelling = true))
	}

	@Test
	fun `the player's own screens stop the hunt and hops quietly, the trip keeps running`() {
		assertEquals(HideonleafStopCause.USER, cause(Kind.PLAYER))
		assertEquals(HideonleafStopCause.USER, cause(Kind.PLAYER, hopping = true))
		assertNull(cause(Kind.PLAYER, travelling = true))
	}

	@Test
	fun `loading screens belong to hops and the trip, while hunting they are a failsafe`() {
		assertEquals(HideonleafStopCause.FAILSAFE, cause(Kind.LOADING))
		assertNull(cause(Kind.LOADING, hopping = true))
		assertNull(cause(Kind.LOADING, travelling = true))
	}

	@Test
	fun `a disconnect from the player's own screen is theirs, any other one alerts`() {
		val own = HideonleafScreenPolicy.disconnectCause(playerScreenOpen = true)
		assertEquals(HideonleafStopCause.USER, own)
		assertFalse(own.alerts)
		val other = HideonleafScreenPolicy.disconnectCause(playerScreenOpen = false)
		assertEquals(HideonleafStopCause.FAILSAFE, other)
		assertTrue(other.alerts)
	}
}
