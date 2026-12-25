package de.xclipsen.ircbridge.autominer

import net.minecraft.world.entity.player.Input
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The replay lines of [MinerReplayTrace]: the replay viewer parses exactly this format. */
class MinerReplayTraceTest {
	private val locale = Locale.getDefault()

	@AfterTest
	fun restoreLocale() = Locale.setDefault(locale)

	private fun ms(value: Double) = (value * 1_000_000).toLong()

	private fun fixed(value: Double, decimals: Int) = StringBuilder().also { MinerReplayFormat.fixed(it, value, decimals) }.toString()

	private fun samples(camera: MinerReplayCamera) = StringBuilder().also { camera.appendTo(it) }.toString()

	private fun keys(forward: Boolean = false, back: Boolean = false, left: Boolean = false, right: Boolean = false, jump: Boolean = false, sprint: Boolean = false) =
		Input(forward, back, left, right, jump, false, sprint)

	@Test
	fun `a CAM line has the agreed format in any locale`() {
		Locale.setDefault(Locale.GERMANY)
		val camera = MinerReplayCamera()
		camera.start(0L)
		camera.frame(ms(12.4), 69.6f, -1.8f)
		camera.tick(ms(28.9), 69.84f, -1.85f)
		val line = StringBuilder()
		MinerReplayFormat.cam(line, "MINING", -40.5, 147.62, 358.5, onGround = true, crouching = false, keys = keys(forward = true, sprint = true), camera = camera)
		assertEquals("CAM st=MINING e=-40.500,147.620,358.500 g=1 s=0 k=FS f=12:69.60/-1.80,28:69.84/-1.85", line.toString())
	}

	@Test
	fun `every key has its letter and none is a dash`() {
		val camera = MinerReplayCamera().apply { start(0L); tick(0L, 0.0f, 0.0f) }
		fun line(keys: Input) = StringBuilder().also { MinerReplayFormat.cam(it, "WALKING", 0.0, 0.0, 0.0, onGround = false, crouching = true, keys = keys, camera = camera) }.toString()
		assertEquals("CAM st=WALKING e=0.000,0.000,0.000 g=0 s=1 k=- f=0:0.00/0.00", line(keys()))
		assertEquals("CAM st=WALKING e=0.000,0.000,0.000 g=0 s=1 k=FBLRJS f=0:0.00/0.00", line(keys(true, true, true, true, true, true)))
	}

	@Test
	fun `frames closer than 12 ms are skipped, the tick is always there`() {
		val camera = MinerReplayCamera()
		camera.start(0L)
		for (frame in 0..11) camera.frame(ms(frame * 4.0), frame.toFloat(), 0.0f)
		camera.tick(ms(45.0), 11.5f, 0.0f)
		assertEquals("0:0.00/0.00,12:3.00/0.00,24:6.00/0.00,36:9.00/0.00,45:11.50/0.00", samples(camera))
	}

	@Test
	fun `the next line counts from the last one without drift`() {
		val camera = MinerReplayCamera()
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
		val camera = MinerReplayCamera()
		camera.start(0L)
		for (frame in 0..2000) camera.frame(ms(frame * 16.0), -1234.56f, -89.99f)
		camera.tick(ms(32_016.0), 1.0f, 2.0f)
		assertEquals(MinerReplayCamera.MAX_SAMPLES, camera.size)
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

	@Test
	fun `the header names module, version and speed`() {
		assertEquals("REPLAY v1 module=Commission Macro mod=1.9.0-dev.1 speed=2466", MinerReplayFormat.header("Commission Macro", "1.9.0-dev.1", 2466.4))
		assertEquals("REPLAY v1 module=Auto Miner mod=1.9.0 speed=?", MinerReplayFormat.header("Auto Miner", "1.9.0", null))
	}
}
