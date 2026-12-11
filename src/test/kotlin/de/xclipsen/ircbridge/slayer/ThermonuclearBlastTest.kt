package de.xclipsen.ircbridge.slayer

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThermonuclearBlastTest {
	@Test
	fun `the blast is pending from the stand's first sighting, not a countdown after its last`() {
		assertFalse(ThermonuclearBlast.pending(0L, 0L, 1_000L))
		// Seen from 10 s to 15 s (its countdown), then gone with the lightning.
		assertTrue(ThermonuclearBlast.pending(10_000L, 15_000L, 16_000L))
		assertTrue(ThermonuclearBlast.pending(10_000L, 15_000L, 10_000L + ThermonuclearBlast.BLAST_MS))
		assertFalse(ThermonuclearBlast.pending(10_000L, 15_000L, 10_000L + ThermonuclearBlast.BLAST_MS + 1))
		// A stand that stays longer keeps it pending a little past its last sighting.
		assertTrue(ThermonuclearBlast.pending(10_000L, 19_000L, 19_000L + ThermonuclearBlast.GRACE_MS))
		assertFalse(ThermonuclearBlast.pending(10_000L, 19_000L, 19_000L + ThermonuclearBlast.GRACE_MS + 1))
	}

	@Test
	fun `a sighting after a gap starts a new stand, one within the grace continues it`() {
		assertTrue(ThermonuclearBlast.newStand(0L, 5_000L))
		assertFalse(ThermonuclearBlast.newStand(5_000L, 5_200L))
		assertTrue(ThermonuclearBlast.newStand(5_000L, 5_000L + ThermonuclearBlast.GRACE_MS + 1))
	}
}
