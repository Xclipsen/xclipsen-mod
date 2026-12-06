package de.xclipsen.ircbridge.hideonleaf

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HideonleafTransferCooldownTest {
	@Test
	fun `no world change yet lets the warp go at once`() {
		assertEquals(0L, HideonleafTransferCooldown(Random(1)).remainingMs(10_000L))
	}

	@Test
	fun `a world change holds the warp for three seconds plus a random margin`() {
		val minimum = HideonleafTransferCooldown.COOLDOWN_MS + HideonleafTransferCooldown.MARGIN_MIN_MS
		val maximum = minimum + HideonleafTransferCooldown.MARGIN_SPREAD_MS
		val waits = HashSet<Long>()
		for (seed in 0L until 50L) {
			val cooldown = HideonleafTransferCooldown(Random(seed))
			cooldown.start(1_000L)
			val wait = cooldown.remainingMs(1_000L)
			assertTrue(wait in minimum..maximum, "wait $wait outside $minimum..$maximum")
			assertEquals(0L, cooldown.remainingMs(1_000L + wait))
			assertEquals(1L, cooldown.remainingMs(1_000L + wait - 1L))
			waits += wait
		}
		assertTrue(waits.size > 10, "the margin varies between world changes")
	}

	@Test
	fun `a later world change restarts it and a reset clears it`() {
		val cooldown = HideonleafTransferCooldown(Random(7))
		cooldown.start(0L)
		cooldown.start(2_000L)
		assertTrue(cooldown.remainingMs(4_000L) > 0L)
		cooldown.reset()
		assertEquals(0L, cooldown.remainingMs(4_000L))
	}
}
