package de.xclipsen.ircbridge.mobkill

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShutInTest {
	private val shutIn = ShutIn()

	@Test
	fun `with no way out for too long the run ends`() {
		assertFalse(shutIn.gaveUp(1_000, shutIn = true))
		assertTrue(shutIn.isIn, "a warp may take all the mana now")
		assertFalse(shutIn.gaveUp(1_000 + ShutIn.LIMIT_TICKS - 1, shutIn = true))
		assertTrue(shutIn.gaveUp(1_000 + ShutIn.LIMIT_TICKS, shutIn = true))
	}

	@Test
	fun `a mob that is out of reach is no hole`() {
		for (tick in 0L..5_000L step 50) assertFalse(shutIn.gaveUp(tick, shutIn = false))
		assertFalse(shutIn.isIn)
	}

	@Test
	fun `once something leads on the time begins anew`() {
		shutIn.gaveUp(0, shutIn = true)
		shutIn.gaveUp(300, shutIn = false)
		assertFalse(shutIn.isIn)
		assertFalse(shutIn.gaveUp(900, shutIn = true))
		shutIn.clear()
		assertFalse(shutIn.gaveUp(1_700, shutIn = true))
		assertTrue(shutIn.gaveUp(2_400, shutIn = true))
	}
}
