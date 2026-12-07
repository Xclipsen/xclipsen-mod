package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HideonleafFallLoopsTest {
	/** Runs one guard of [ticks] ticks from [start]; the bound it reached, or null. */
	private fun HideonleafFallLoops.guard(start: Long, ticks: Int, x: Double = 0.5, z: Double = 0.5, counted: Boolean = true): String? {
		onStart(start, x, z, counted)?.let { return it }
		for (tick in start until start + ticks) onTick(tick)?.let { return it }
		return null
	}

	@Test
	fun `guards that give up and start again stop at the time bound`() {
		val loops = HideonleafFallLoops()
		// The shaft loop: every guard gives up after 201 ticks and the next one starts on the following tick.
		assertNull(loops.guard(0L, 201))
		assertNotNull(loops.guard(202L, 201))
		// The same in a fight, where the starts do not count: the time bound still stops it.
		val fight = HideonleafFallLoops()
		assertNull(fight.guard(0L, 201, counted = false))
		assertNotNull(fight.guard(202L, 201, counted = false))
	}

	@Test
	fun `standing between two guards starts the time from zero`() {
		val loops = HideonleafFallLoops()
		assertNull(loops.guard(0L, 300))
		loops.onRecovered()
		assertNull(loops.guard(301L, 300))
	}

	@Test
	fun `a guard long after the last one starts the time from zero`() {
		val loops = HideonleafFallLoops()
		assertNull(loops.guard(0L, 300))
		assertNull(loops.guard(300L + HideonleafFallLoops.CONTINUE_TICKS + 1, 300, x = 100.5))
	}

	@Test
	fun `falls at one place that never end standing stop on the start after the bound`() {
		val loops = HideonleafFallLoops()
		// Each guard gives up while the player still falls (or hangs on a vine), and the next starts after a pause.
		repeat(HideonleafFallLoops.MAX_STARTS) { assertNull(loops.guard(it * 200L, 40, x = 0.5 + it)) }
		assertNotNull(loops.onStart(HideonleafFallLoops.MAX_STARTS * 200L, 3.5, -2.5, counted = true))
	}

	@Test
	fun `falls that end with the player standing do not count`() {
		val loops = HideonleafFallLoops()
		repeat(3 * HideonleafFallLoops.MAX_STARTS) {
			assertNull(loops.guard(it * 100L, 40, x = 0.5 + it % 3))
			loops.onRecovered()
		}
		// The count starts over with the next guard that does not end standing.
		repeat(HideonleafFallLoops.MAX_STARTS) { assertNull(loops.guard(5_000L + it * 100L, 40)) }
		assertNotNull(loops.onStart(5_000L + HideonleafFallLoops.MAX_STARTS * 100L, 0.5, 0.5, counted = true))
	}

	@Test
	fun `falls in a fight do not count however they end`() {
		val loops = HideonleafFallLoops()
		// A shulker perched high above known ground: every levitation hit ends in the guard, about every 10 s.
		repeat(3 * HideonleafFallLoops.MAX_STARTS) {
			assertNull(loops.guard(it * 200L, 40, counted = false))
			if (it % 2 == 0) loops.onRecovered()
		}
		// Uncounted starts between counted ones do not add to them either.
		repeat(HideonleafFallLoops.MAX_STARTS) {
			assertNull(loops.guard(5_000L + it * 200L, 40))
			assertNull(loops.guard(5_100L + it * 200L, 40, counted = false))
		}
		assertNotNull(loops.onStart(5_000L + HideonleafFallLoops.MAX_STARTS * 200L, 0.5, 0.5, counted = true))
	}

	@Test
	fun `falls elsewhere start a new count`() {
		val loops = HideonleafFallLoops()
		repeat(HideonleafFallLoops.MAX_STARTS) { assertNull(loops.onStart(it * 100L, 0.5, 0.5, counted = true)) }
		assertNull(loops.onStart(1_000L, 0.5 + HideonleafFallLoops.RADIUS + 1.0, 0.5, counted = true))
	}

	@Test
	fun `falls after the window start a new count`() {
		val loops = HideonleafFallLoops()
		repeat(HideonleafFallLoops.MAX_STARTS) { assertNull(loops.onStart(it * 100L, 0.5, 0.5, counted = true)) }
		assertNull(loops.onStart(HideonleafFallLoops.WINDOW_TICKS + 1, 0.5, 0.5, counted = true))
	}

	@Test
	fun `a new run starts clean`() {
		val loops = HideonleafFallLoops()
		repeat(HideonleafFallLoops.MAX_STARTS) { loops.onStart(it.toLong(), 0.5, 0.5, counted = true) }
		repeat(HideonleafFallLoops.MAX_FALL_TICKS - 1) { loops.onTick(10L + it) }
		loops.clear()
		assertNull(loops.guard(HideonleafFallLoops.MAX_FALL_TICKS + 10L, HideonleafFallLoops.MAX_FALL_TICKS - 1))
	}
}
