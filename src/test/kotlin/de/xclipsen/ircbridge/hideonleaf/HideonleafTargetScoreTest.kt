package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.travel.TravelPlan
import de.xclipsen.ircbridge.automation.travel.TravelPlanRequest
import de.xclipsen.ircbridge.automation.travel.TravelTiming
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The target choice's travel scores: built from [TravelTiming], on the scale of a plan's travel. */
class HideonleafTargetScoreTest {
	private val etherShot = TravelTiming.ETHER_CLICK + TravelTiming.TELEPORT_LATENCY + TravelTiming.GROUND
	private val aotvShot = TravelTiming.AOTV_CLICK + TravelTiming.TELEPORT_LATENCY + TravelTiming.GROUND

	@Test
	fun `a direct etherwarp is its camera turn, at least the sneak, and one shot`() {
		assertEquals(TravelTiming.SNEAK + etherShot, HideonleafTargetScore.directTicks(0.0, 1.0), 1.0E-9)
		assertEquals(TravelTiming.turnTicks(90.0) + etherShot, HideonleafTargetScore.directTicks(90.0, 1.0), 1.0E-9)
		// The turn runs at the macro's Look Speed, like the planner's turns.
		assertEquals(TravelTiming.turnTicks(90.0) / 0.5 + etherShot, HideonleafTargetScore.directTicks(90.0, 0.5), 1.0E-9)
		assertTrue(HideonleafTargetScore.directTicks(150.0, 1.0) > HideonleafTargetScore.directTicks(30.0, 1.0))
	}

	@Test
	fun `an estimated route waits for its plan, then takes a direct first hop and one hop's ticks per further hop`() {
		// One hop: the planning latency (the 250 ms budget, 5 ticks) and a direct shot with the same turn.
		assertEquals(5.0 + HideonleafTargetScore.directTicks(40.0, 1.0), HideonleafTargetScore.estimateTicks(10.0, 40.0, 1.0, true, 61.0), 1.0E-9)
		// Every further hop adds a shot and the calibrated extra, the switch's least gain.
		val oneHop = HideonleafTargetScore.estimateTicks(10.0, 40.0, 1.0, true, 61.0)
		for (distance in doubleArrayOf(30.0, 60.0, 120.0)) {
			val hops = HideonleafTargetScore.estimatedHops(distance, 61.0, true)
			assertTrue(hops > 1, "$distance blocks in $hops hops")
			assertEquals(
				oneHop + (hops - 1) * HideonleafTargetScore.SWITCH_MIN_GAIN_TICKS,
				HideonleafTargetScore.estimateTicks(distance, 40.0, 1.0, true, 61.0),
				1.0E-9,
			)
		}
		assertTrue(HideonleafTargetScore.SWITCH_MIN_GAIN_TICKS > etherShot)
		// A transmission needs no sneak: no turn, no wait before the click.
		assertEquals(5.0 + aotvShot, HideonleafTargetScore.estimateTicks(5.0, 0.0, 1.0, false, 12.0), 1.0E-9)
		// A slower Look Speed makes only the first turn slower.
		assertEquals(
			TravelTiming.turnTicks(90.0),
			HideonleafTargetScore.estimateTicks(60.0, 90.0, 0.5, true, 61.0) - HideonleafTargetScore.estimateTicks(60.0, 90.0, 1.0, true, 61.0),
			1.0E-9,
		)
	}

	@Test
	fun `the hop count steps up with the straight distance over a share of the range`() {
		assertEquals(1, HideonleafTargetScore.estimatedHops(0.0, 61.0, true))
		var previous = 1
		var distance = 0.0
		while (distance <= 200.0) {
			val hops = HideonleafTargetScore.estimatedHops(distance, 61.0, true)
			assertTrue(hops == previous || hops == previous + 1, "$distance blocks: $hops after $previous")
			previous = hops
			distance += 0.25
		}
		// About 22.6 blocks per etherwarp at range 61 (calibrated: 0.37), 7.2 per transmission at range 12 (0.6).
		assertEquals(1, HideonleafTargetScore.estimatedHops(22.5, 61.0, true))
		assertEquals(2, HideonleafTargetScore.estimatedHops(22.7, 61.0, true))
		assertEquals(1, HideonleafTargetScore.estimatedHops(7.1, 12.0, false))
		assertEquals(2, HideonleafTargetScore.estimatedHops(7.3, 12.0, false))
	}

	@Test
	fun `a plan's travel leaves out both mana prices and keeps its calibrated share`() {
		val plan = TravelPlan(1L, emptyList(), true, 0, 0L, manaSpent = 100, manaSurchargeTicks = 3.0, ticks = 50.0)
		val withoutMana = 50.0 - 3.0 - 100 * TravelPlanRequest.MANA_TICKS
		val travel = HideonleafTargetScore.planTravel(plan)
		assertTrue(travel < withoutMana && travel > withoutMana * 0.9, "travel $travel of $withoutMana")
		assertEquals(0.0, HideonleafTargetScore.planTravel(TravelPlan(2L, emptyList(), true, 0, 0L, manaSurchargeTicks = 3.0, ticks = 2.0)))
	}

	@Test
	fun `a switch needs one estimated hop or a quarter of the incumbent's score`() {
		assertEquals(HideonleafTargetScore.SWITCH_MIN_GAIN_TICKS, HideonleafTargetScore.switchGain(20.0))
		assertEquals(50.0, HideonleafTargetScore.switchGain(200.0), 1.0E-9)
	}
}
