package de.xclipsen.ircbridge.debug

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The camera samples and numbers shared by the miner's `CAM` and the path recording's `MOVE` lines. */
class TraceLinesTest {
	private fun ms(value: Double) = (value * 1_000_000).toLong()

	private fun fixed(value: Double, decimals: Int) = StringBuilder().also { TraceFormat.fixed(it, value, decimals) }.toString()

	private fun samples(camera: CameraSamples) = StringBuilder().also { camera.appendTo(it) }.toString()

	@Test
	fun `frames closer than 12 ms are skipped, the tick is always there`() {
		val camera = CameraSamples()
		camera.start(0L)
		for (frame in 0..11) camera.frame(ms(frame * 4.0), frame.toFloat(), 0.0f)
		camera.tick(ms(45.0), 11.5f, 0.0f)
		assertEquals("0:0.00/0.00,12:3.00/0.00,24:6.00/0.00,36:9.00/0.00,45:11.50/0.00", samples(camera))
	}

	@Test
	fun `the next line counts from the last one without drift`() {
		val camera = CameraSamples()
		camera.start(0L)
		var sum = 0
		// 50.9 ms a tick: whole milliseconds alone would lose 0.9 ms with each line.
		for (tick in 1..100) {
			camera.tick(ms(tick * 50.9), 0.0f, 0.0f)
			sum += samples(camera).substringBefore(':').toInt()
			camera.next()
		}
		assertEquals(5090, sum)
	}

	@Test
	fun `a stall keeps the line short and still ends with the tick`() {
		val camera = CameraSamples()
		camera.start(0L)
		for (frame in 0..2000) camera.frame(ms(frame * 16.0), -1234.56f, -89.99f)
		camera.tick(ms(32_016.0), 1.0f, 2.0f)
		assertEquals(CameraSamples.MAX_SAMPLES, camera.size)
		val text = samples(camera)
		assertTrue(text.length < 1800, "${text.length} characters")
		assertTrue(text.endsWith(",32016:1.00/2.00"), text.takeLast(40))
	}

	@Test
	fun `numbers are rounded, padded and never a negative zero`() {
		assertEquals("0.05", fixed(0.05, 2))
		assertEquals("-0.05", fixed(-0.05, 2))
		assertEquals("0.00", fixed(-0.004, 2))
		assertEquals("-359.99", fixed(-359.994, 2))
		assertEquals("725.10", fixed(725.1, 2))
		assertEquals("147.007", fixed(147.0071, 3))
	}
}
