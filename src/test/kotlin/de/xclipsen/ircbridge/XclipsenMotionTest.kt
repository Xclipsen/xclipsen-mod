package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class XclipsenMotionTest {
	@Test
	fun `progress is clamped and an unset start counts as finished`() {
		assertEquals(1f, XclipsenMotion.progress(0L, 200L, 1_000L))
		assertEquals(0f, XclipsenMotion.progress(1_000L, 200L, 900L))
		assertEquals(0.5f, XclipsenMotion.progress(1_000L, 200L, 1_100L))
		assertEquals(1f, XclipsenMotion.progress(1_000L, 200L, 5_000L))
		assertTrue(XclipsenMotion.isRunning(1_000L, 200L, 1_050L))
	}

	@Test
	fun `easings start at 0 and end at 1`() {
		for (ease in listOf(XclipsenMotion::easeOutCubic, XclipsenMotion::easeInOutQuad, XclipsenMotion::easeOutBack)) {
			assertEquals(0f, ease(0f), 1e-5f)
			assertEquals(1f, ease(1f), 1e-5f)
		}
		assertEquals(0.5f, XclipsenMotion.easeInOutQuad(0.5f), 1e-5f)
		assertTrue((1..9).any { XclipsenMotion.easeOutBack(it / 10f) > 1f }, "easeOutBack overshoots")
	}

	@Test
	fun `pulse goes from 0 to 1 and back within a period`() {
		val period = XclipsenMotion.PULSE_PERIOD_MILLIS
		assertEquals(0f, XclipsenMotion.pulse(0L, period), 1e-5f)
		assertEquals(1f, XclipsenMotion.pulse(period / 2, period), 1e-5f)
		assertEquals(0f, XclipsenMotion.pulse(period, period), 1e-5f)
	}

	@Test
	fun `step cycles through its count`() {
		assertEquals(listOf(0, 1, 2, 0), listOf(0L, 400L, 800L, 1_200L).map { XclipsenMotion.step(it, 400L, 3) })
	}

	@Test
	fun `colours interpolate per channel and fade only touches alpha`() {
		assertEquals(0xFF000000.toInt(), XclipsenMotion.lerpColor(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0f))
		assertEquals(0xFFFFFFFF.toInt(), XclipsenMotion.lerpColor(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 1f))
		assertEquals(0x80804020.toInt(), XclipsenMotion.lerpColor(0x00000000, 0xFFFF8040.toInt(), 0.5f))
		assertEquals(0x80123456.toInt(), XclipsenMotion.fade(0xFF123456.toInt(), 0.5f))
		assertEquals(5, XclipsenMotion.lerp(0, 10, 0.5f))
	}
}
