package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.util.Mth
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals

/** [TravelKeys]; its key push against vanilla's is in HideonleafInterceptTest, next to the chase that walks with both. */
class TravelKeysTest {
	@Test
	fun `keys follow Minecraft's camera relative movement`() {
		// Yaw 0 faces +z; the left strafe moves along +x there.
		assertEquals(listOf(1, 0), TravelKeys.keyAxes(0.0f, 0.0, 2.0, 0.15).toList())
		assertEquals(listOf(0, 1), TravelKeys.keyAxes(0.0f, 2.0, 0.0, 0.15).toList())
		assertEquals(listOf(-1, -1), TravelKeys.keyAxes(0.0f, -1.0, -1.0, 0.15).toList())
		assertEquals(listOf(1, 0), TravelKeys.keyAxes(0.0f, 0.1, 2.0, 0.15).toList(), "the side axis stays in its deadzone")
		val diagonal = TravelKeys.keyPush(0.0f, 1, 1, 0.2)
		assertEquals(0.2 / sqrt(2.0), diagonal[0], 1.0E-9)
		assertEquals(0.2 / sqrt(2.0), diagonal[1], 1.0E-9)
		val none = TravelKeys.keyPush(90.0f, 0, 0, 0.2)
		assertEquals(0.0, none[0], 1.0E-9)
		assertEquals(0.0, none[1], 1.0E-9)
	}

	@Test
	fun `the direction of the keys is the one they push`() {
		for (yaw in listOf(0.0f, 33.0f, -170.0f)) for (forward in -1..1) for (left in -1..1) {
			if (forward == 0 && left == 0) continue
			val push = TravelKeys.keyPush(yaw, forward, left, 1.0)
			val off = Mth.wrapDegrees(EtherwarpRays.yawOf(push[0], push[1]) - TravelKeys.keyDirection(yaw, forward, left))
			assertEquals(0.0f, off, 0.01f, "yaw $yaw, keys $forward/$left")
		}
	}

	@Test
	fun `the keys lead a turning camera by one tick, within bounds`() {
		assertEquals(10.0f, TravelKeys.keyYaw(10.0f, 0.0, 90.0f))
		assertEquals(30.0f, TravelKeys.keyYaw(10.0f, 400.0, 90.0f), 0.001f)
		assertEquals(-20.0f, TravelKeys.keyYaw(10.0f, -5000.0, -90.0f), 0.001f)
		assertEquals(10.0f, TravelKeys.keyYaw(10.0f, 400.0, Float.NaN))
	}

	@Test
	fun `the key lead never passes the turn left, nor leads a camera swinging away`() {
		// Easing into the target: the lead stops at it.
		assertEquals(15.0f, TravelKeys.keyYaw(10.0f, 400.0, 15.0f), 0.001f)
		// Across the ±180° seam the turn left is short.
		assertEquals(-175.0f, Mth.wrapDegrees(TravelKeys.keyYaw(175.0f, 400.0, -175.0f)), 0.001f)
		// An overshoot swinging back past the target, or a camera already on it: no lead.
		assertEquals(10.0f, TravelKeys.keyYaw(10.0f, 400.0, 0.0f))
		assertEquals(10.0f, TravelKeys.keyYaw(10.0f, -400.0, 10.0f))
	}
}
