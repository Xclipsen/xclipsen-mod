package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.debug.CameraSamples
import net.minecraft.world.entity.player.Input
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The replay lines of [MinerReplayTrace]: the replay viewer parses exactly this format. */
class MinerReplayTraceTest {
	private val locale = Locale.getDefault()

	@AfterTest
	fun restoreLocale() = Locale.setDefault(locale)

	private fun ms(value: Double) = (value * 1_000_000).toLong()

	private fun keys(forward: Boolean = false, back: Boolean = false, left: Boolean = false, right: Boolean = false, jump: Boolean = false, sprint: Boolean = false) =
		Input(forward, back, left, right, jump, false, sprint)

	@Test
	fun `a CAM line has the agreed format in any locale`() {
		Locale.setDefault(Locale.GERMANY)
		val camera = CameraSamples()
		camera.start(0L)
		camera.frame(ms(12.4), 69.6f, -1.8f)
		camera.tick(ms(28.9), 69.84f, -1.85f)
		val line = StringBuilder()
		MinerReplayFormat.cam(line, "MINING", -40.5, 147.62, 358.5, onGround = true, crouching = false, keys = keys(forward = true, sprint = true), camera = camera)
		assertEquals("CAM st=MINING e=-40.500,147.620,358.500 g=1 s=0 k=FS f=12:69.60/-1.80,28:69.84/-1.85", line.toString())
	}

	@Test
	fun `every key has its letter and none is a dash`() {
		val camera = CameraSamples().apply { start(0L); tick(0L, 0.0f, 0.0f) }
		fun line(keys: Input) = StringBuilder().also { MinerReplayFormat.cam(it, "WALKING", 0.0, 0.0, 0.0, onGround = false, crouching = true, keys = keys, camera = camera) }.toString()
		assertEquals("CAM st=WALKING e=0.000,0.000,0.000 g=0 s=1 k=- f=0:0.00/0.00", line(keys()))
		assertEquals("CAM st=WALKING e=0.000,0.000,0.000 g=0 s=1 k=FBLRJS f=0:0.00/0.00", line(keys(true, true, true, true, true, true)))
	}

	@Test
	fun `the header names module, version and speed`() {
		assertEquals("REPLAY v1 module=Commission Macro mod=1.9.0-dev.1 speed=2466", MinerReplayFormat.header("Commission Macro", "1.9.0-dev.1", 2466.4))
		assertEquals("REPLAY v1 module=Auto Miner mod=1.9.0 speed=?", MinerReplayFormat.header("Auto Miner", "1.9.0", null))
	}
}
