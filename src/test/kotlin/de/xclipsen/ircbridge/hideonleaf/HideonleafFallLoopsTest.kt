package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HideonleafFallLoopsTest {
	/** Runs one guard of [ticks] ticks from [start]; the bound it reached, or null. */
	private fun HideonleafFallLoops.guard(start: Long, ticks: Int, x: Double = 0.5, z: Double = 0.5): String? {
		onStart(start, x, z)?.let { return it }
		for (tick in start until start + ticks) onTick(tick)?.let { return it }
		return null
	}

	@Test
	fun `guards that give up and start again stop at the time bound`() {
		val loops = HideonleafFallLoops()
		// The shaft loop: every guard gives up after 201 ticks and the next one starts on the following tick.
		assertNull(loops.guard(0L, 201))
		assertNotNull(loops.guard(202L, 201))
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
	fun `falls at one place stop on the start after the bound even when each guard recovered`() {
		val loops = HideonleafFallLoops()
		repeat(HideonleafFallLoops.MAX_STARTS) {
			assertNull(loops.guard(it * 200L, 40, x = 0.5 + it))
			loops.onRecovered()
		}
		assertNotNull(loops.onStart(HideonleafFallLoops.MAX_STARTS * 200L, 3.5, -2.5))
	}

	@Test
	fun `falls elsewhere start a new count`() {
		val loops = HideonleafFallLoops()
		repeat(HideonleafFallLoops.MAX_STARTS) { assertNull(loops.onStart(it * 100L, 0.5, 0.5)) }
		assertNull(loops.onStart(1_000L, 0.5 + HideonleafFallLoops.RADIUS + 1.0, 0.5))
	}

	@Test
	fun `falls after the window start a new count`() {
		val loops = HideonleafFallLoops()
		repeat(HideonleafFallLoops.MAX_STARTS) { assertNull(loops.onStart(it * 100L, 0.5, 0.5)) }
		assertNull(loops.onStart(HideonleafFallLoops.WINDOW_TICKS + 1, 0.5, 0.5))
	}

	@Test
	fun `a new run starts clean`() {
		val loops = HideonleafFallLoops()
		repeat(HideonleafFallLoops.MAX_STARTS) { loops.onStart(it.toLong(), 0.5, 0.5) }
		repeat(HideonleafFallLoops.MAX_FALL_TICKS - 1) { loops.onTick(10L + it) }
		loops.clear()
		assertNull(loops.guard(HideonleafFallLoops.MAX_FALL_TICKS + 10L, HideonleafFallLoops.MAX_FALL_TICKS - 1))
	}
}
