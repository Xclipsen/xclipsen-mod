package de.xclipsen.ircbridge.autominer.walk

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [CampWarp]'s reading of Hypixel's answers to `/warp camp`. */
class CampWarpTest {
	@Test
	fun `the warp cooldown line gives its seconds`() {
		assertEquals(5, CampWarp.cooldownSeconds("Please wait 5 seconds between SkyBlock warps!"))
		assertEquals(1, CampWarp.cooldownSeconds("Please wait 1 second between SkyBlock warps!"))
		assertNull(CampWarp.cooldownSeconds("Warping..."))
	}

	@Test
	fun `a locked destination is recognised`() {
		assertTrue(CampWarp.isLocked("You haven't unlocked this fast travel destination!"))
		assertFalse(CampWarp.isLocked("Warping..."))
	}
}
