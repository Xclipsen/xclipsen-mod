package de.xclipsen.ircbridge.debug

import net.minecraft.world.entity.player.Input
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The lines and limits of `/xclipsen dev path record`: `scripts/path-report.py` parses exactly this format. */
class PathRecordingTest {
	private val locale = Locale.getDefault()
	private val lines = ArrayList<String>()
	private val recording = PathRecording { lines += it }

	@AfterTest
	fun restoreLocale() = Locale.setDefault(locale)

	private fun ms(value: Double) = (value * 1_000_000).toLong()

	private fun start(x: Double = 0.0, y: Double = 64.0, z: Double = 0.0) {
		recording.start("trip", "mod=1.6.0 island=HUB area='Hub'", 0L, x, y, z)
		lines.clear()
	}

	private fun tick(
		tick: Long, x: Double = 0.0, y: Double = 64.0, z: Double = 0.0, ground: Boolean = true, sneak: Boolean = false, sprint: Boolean = false,
		screen: Boolean = false, keys: Input = Input.EMPTY,
	) = recording.tick(tick, ms(tick * 50.0), x, y, z, 0.0, 0.0, 0.0, ground, sneak, sprint, screen, keys, 10.0f, 5.0f)

	private fun last(word: String) = lines.last { it.startsWith("$word ") }

	@Test
	fun `a tick has the agreed format in any locale`() {
		Locale.setDefault(Locale.GERMANY)
		recording.start("trip-2", "mod=1.6.0 island=HUB area='Hub'", 0L, 0.0, 64.0, 0.0)
		recording.frame(ms(12.4), 69.6f, -1.8f)
		recording.tick(
			7L, ms(50.0), -2.5, 70.0, -69.5, 0.0, -0.0784, 0.93, onGround = true, sneaking = false, sprinting = true, screenOpen = false,
			keys = Input(true, false, false, true, false, false, true), yaw = 69.84f, pitch = -1.85f,
		)
		assertEquals(
			listOf(
				"RECORD v1 name=trip-2 mod=1.6.0 island=HUB area='Hub'",
				"MOVE p=-2.500,70.000,-69.500 v=0.000,-0.078,0.930 g=1 s=0 r=1 k=FRS f=12:69.60/-1.80,50:69.84/-1.85",
			),
			lines,
		)
		recording.tick(
			8L, ms(100.0), -2.5, 70.0, -69.5, 0.0, 0.0, 0.0, onGround = false, sneaking = true, sprinting = false, screenOpen = true,
			keys = Input.EMPTY, yaw = 0.0f, pitch = 0.0f,
		)
		assertEquals("MOVE p=-2.500,70.000,-69.500 v=0.000,0.000,0.000 g=0 s=1 r=0 u=1 k=- f=50:0.00/0.00", lines.last())
	}

	@Test
	fun `nothing is written before the start and after the stop`() {
		tick(1L)
		recording.frame(0L, 0.0f, 0.0f)
		recording.health(1L, 20.0f, 0.0f, true, null)
		recording.warpClick(1L, true, 0.0f, 0.0f, null, -1)
		recording.serverPosition(1L, 0.0, 64.0, 0.0, 9.0, 64.0, 0.0)
		assertNull(recording.stop("by command", null))
		start()
		tick(2L)
		assertNotNull(recording.stop("by command", 19.96))
		assertEquals("RECORD end why='by command' ticks=1 walked=0.0 warped=0.0 teleported=0.0 warps=0 lagbacks=0 tps=20.0", lines.last())
		val size = lines.size
		tick(3L)
		recording.warpChat(3L, "No valid etherwarp target", true)
		assertEquals(size, lines.size)
		assertFalse(recording.active)
	}

	@Test
	fun `a recording is full after five minutes and starts over empty`() {
		start()
		for (tick in 1L until PathRecording.MAX_TICKS) tick(tick)
		assertFalse(recording.full)
		tick(PathRecording.MAX_TICKS.toLong())
		assertTrue(recording.full)
		recording.stop("5 minutes are over", null)
		assertFalse(recording.full)
		start()
		assertFalse(recording.full)
	}

	@Test
	fun `speed, item and block are written only when they change`() {
		start()
		for (tick in 1L..3L) {
			recording.attributes(if (tick < 3) 330 else 380, 1.2, 0.08, 0.42, 0, 3.0, 1.0)
			recording.held("aspect_of_the_void", 2)
			recording.ground("stone", 0.6f)
			tick(tick)
		}
		assertEquals(
			listOf(
				"ATTR speed=330 step=1.20 gravity=0.080 jump=0.42 boost=0 safeFall=3.0 fallDamage=1.00", "HELD aspect_of_the_void slot=3",
				"GROUND stone friction=0.600", "ATTR speed=380 step=1.20 gravity=0.080 jump=0.42 boost=0 safeFall=3.0 fallDamage=1.00",
			),
			lines.filterNot { it.startsWith("MOVE") },
		)
	}

	@Test
	fun `a teleport belongs to its click with delay, distance and accuracy`() {
		start()
		tick(9L, sneak = true)
		tick(10L, sneak = true)
		recording.warpClick(11L, true, 0.0f, 0.0f, doubleArrayOf(0.5, 64.05, 30.5), 1373)
		assertEquals("WARP #1 ether from=0.000,64.000,0.000 look=0.00/0.00 sneak=2 to=0.500,64.050,30.500 d=30.50 open=0 mana=1373", lines.last())
		tick(11L, z = 1.0)
		recording.serverPosition(16L, 0.0, 64.0, 1.0, 0.5, 64.05, 30.5)
		assertEquals("SERVERPOS d=29.50 from=0.000,64.000,1.000 to=0.500,64.050,30.500 click=5 warp=#1 off=0.00", lines.last())
		tick(16L, x = 0.5, y = 64.05, z = 30.5)
		val summary = recording.stop("by command", null)!!
		assertEquals(1.0, summary.walked, 1.0E-6)
		assertEquals(29.5, summary.warped, 0.01)
		assertEquals("0:00 min, 31 blocks (1 on foot, 30 by 1 warp)", summary.text())
	}

	@Test
	fun `a small correction is a lag back, also while a warp is open`() {
		start()
		recording.warpClick(1L, true, 0.0f, 0.0f, doubleArrayOf(0.5, 64.05, 30.5), -1)
		recording.serverPosition(3L, 0.0, 64.0, 1.0, 0.0, 64.0, 0.2)
		assertEquals("SERVERPOS d=0.80 from=0.000,64.000,1.000 to=0.000,64.000,0.200 click=2 warp=- off=-", lines.last())
		recording.serverPosition(6L, 0.0, 64.0, 0.2, 0.5, 64.05, 30.5)
		assertTrue(lines.last().endsWith("click=5 warp=#1 off=0.00"))
		assertEquals(1, recording.stop("by command", null)!!.lagBacks)
	}

	@Test
	fun `a packet that does not move the player is no line`() {
		start()
		recording.serverPosition(3L, 0.0, 64.0, 1.0, 0.0, 64.0, 1.0)
		assertTrue(lines.isEmpty())
	}

	@Test
	fun `the click with the usual delay gets the teleport, an older one got none`() {
		start()
		val target = doubleArrayOf(0.5, 64.05, 30.5)
		recording.warpClick(1L, true, 0.0f, 0.0f, target, -1)
		recording.warpClick(11L, true, 0.0f, 0.0f, target, -1)
		assertTrue(last("WARP").contains(" open=1 "))
		recording.serverPosition(16L, 0.0, 64.0, 0.0, 0.5, 64.05, 30.5)
		assertTrue(last("SERVERPOS").endsWith("click=5 warp=#2 off=0.00"))
		assertEquals("WARPNONE #1 after=15", lines.last())
	}

	@Test
	fun `chained transmissions are matched in order`() {
		start()
		recording.warpClick(1L, false, 0.0f, 0.0f, doubleArrayOf(0.5, 64.0, 12.5), -1)
		recording.warpClick(5L, false, 0.0f, 0.0f, doubleArrayOf(0.5, 64.0, 12.5), -1)
		recording.serverPosition(6L, 0.0, 64.0, 0.0, 0.5, 64.0, 12.5)
		assertTrue(last("SERVERPOS").contains("click=5 warp=#1 "))
		recording.serverPosition(10L, 0.5, 64.0, 12.5, 0.5, 64.0, 24.5)
		assertTrue(last("SERVERPOS").contains("click=5 warp=#2 "))
	}

	@Test
	fun `a refused warp is closed, a shortened transmission still lands`() {
		start()
		recording.warpClick(1L, true, 0.0f, 0.0f, null, -1)
		recording.warpChat(4L, "There are blocks in the way", noMana = false)
		assertEquals("WARPCHAT #1 after=3 refused=1 There are blocks in the way", lines.last())
		recording.warpClick(20L, false, 0.0f, 0.0f, doubleArrayOf(0.5, 64.0, 12.5), -1)
		recording.warpChat(23L, "There are blocks in the way", noMana = false)
		assertTrue(lines.last().contains("refused=0"))
		recording.serverPosition(24L, 0.0, 64.0, 0.0, 0.5, 64.0, 6.5)
		assertTrue(lines.last().contains("click=4 warp=#2 off=6.00"))
		recording.warpClick(40L, false, 0.0f, 0.0f, null, 3)
		recording.warpChat(44L, "not have enough mana", noMana = true)
		assertTrue(lines.last().contains("#3 after=4 refused=1"))
	}

	@Test
	fun `a refusal closes the click it answers, not a newer one`() {
		start()
		recording.warpClick(1L, true, 0.0f, 0.0f, null, -1)
		recording.warpClick(4L, true, 0.0f, 0.0f, doubleArrayOf(0.5, 64.05, 30.5), -1)
		recording.warpChat(5L, "There are blocks in the way", noMana = false)
		assertTrue(lines.last().startsWith("WARPCHAT #1 after=4 "))
		recording.serverPosition(8L, 0.0, 64.0, 0.0, 0.5, 64.05, 30.5)
		assertTrue(last("SERVERPOS").contains("click=4 warp=#2 "))
	}

	@Test
	fun `a teleport without a click is not credited to the warps`() {
		start()
		recording.warpClick(1L, false, 0.0f, 0.0f, doubleArrayOf(0.5, 64.0, 12.5), -1)
		recording.serverPosition(5L, 0.0, 64.0, 0.0, 0.0, 64.0, 12.0)
		recording.serverPosition(50L, 0.0, 64.0, 12.0, 0.0, 64.0, 72.0)
		val summary = recording.stop("by command", null)!!
		assertEquals(12.0, summary.warped, 1.0E-6)
		assertEquals("0:00 min, 12 blocks (0 on foot, 12 by 1 warp), 60 more by other teleports", summary.text())
	}

	@Test
	fun `absorption that runs out is no damage`() {
		start()
		recording.health(1L, 40.0f, 4.0f, false, null)
		recording.health(2L, 40.0f, 0.0f, false, null)
		assertTrue(lines.isEmpty())
		recording.health(3L, 40.0f, 4.0f, false, null)
		recording.health(4L, 40.0f, 1.0f, true, null)
		assertEquals("HURT hp=44.00>41.00 bar=- drop=- landed=-", lines.last())
	}

	@Test
	fun `a click without an answer is closed after 30 ticks`() {
		start()
		recording.warpClick(1L, true, 0.0f, 0.0f, null, -1)
		tick(1L + PathRecording.NO_WARP_TICKS)
		assertFalse(lines.any { it.startsWith("WARPNONE") })
		tick(2L + PathRecording.NO_WARP_TICKS)
		assertTrue(lines.contains("WARPNONE #1 after=31"))
	}

	@Test
	fun `a health loss names the fall right before it`() {
		start()
		recording.health(1L, 40.0f, 0.0f, true, "2400/2400")
		tick(1L)
		for (tick in 2L..10L) tick(tick, y = 64.0 - (tick - 1), ground = false)
		tick(11L, y = 54.0)
		recording.health(14L, 36.5f, 0.0f, true, "2190/2400")
		assertEquals("HURT hp=40.00>36.50 bar=2190/2400 drop=10.00 landed=3", lines.last())
		recording.health(15L, 38.0f, 0.0f, true, null)
		recording.health(60L, 37.0f, 0.0f, true, null)
		assertEquals("HURT hp=38.00>37.00 bar=- drop=- landed=-", lines.last())
	}

	@Test
	fun `a teleport in the air ends the fall`() {
		start()
		tick(1L, y = 80.0, ground = false)
		recording.serverPosition(2L, 0.0, 78.0, 0.0, 0.0, 64.0, 0.0)
		tick(2L, y = 64.0)
		recording.health(3L, 40.0f, 0.0f, true, null)
		recording.health(4L, 30.0f, 0.0f, true, null)
		assertTrue(lines.last().endsWith("drop=- landed=-"))
	}

	@Test
	fun `recording names are short and plain`() {
		assertTrue(PathRecording.isValidName("hub_trip-2"))
		assertFalse(PathRecording.isValidName(""))
		assertFalse(PathRecording.isValidName("a.b"))
		assertFalse(PathRecording.isValidName("x".repeat(33)))
	}
}
