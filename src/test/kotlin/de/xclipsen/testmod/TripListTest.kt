package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The list of the fixed travel trips and the player profiles they run with. */
class TripListTest {
	private fun parse(vararg lines: String) = TripList.parse(lines.toList())

	@Test
	fun `a line holds the way, the disturbances and the rules`() {
		val trip = parse("# comment", "", "hub | 19b | A door | -47,69,-73 | -47,69,-59 | stops | foot body=-47,69,-65 pushSpeed=0.8 | outcome=stops giveup<=240").single()
		assertEquals("hub", trip.island)
		assertEquals("19b", trip.id)
		assertEquals("19", trip.number)
		assertEquals(BlockPos(-47, 69, -73), trip.start)
		assertEquals(BlockPos(-47, 69, -59), trip.goal)
		assertTrue(trip.foot)
		assertEquals(BlockPos(-47, 69, -65), trip.body)
		assertEquals(listOf("pushSpeed" to "0.8"), trip.settings)
		assertEquals("outcome=stops giveup<=240", trip.rules)
	}

	@Test
	fun `a dash means nothing special`() {
		val trip = parse("hub | 11 | Far | 0,1,2 | 3,4,5 | far | - | still<=10").single()
		assertEquals(false, trip.foot)
		assertNull(trip.body)
		assertTrue(trip.settings.isEmpty())
	}

	@Test
	fun `an unreadable or repeated line is an error`() {
		assertFailsWith<IllegalArgumentException> { parse("hub | 1 | Name | 0,1 | 3,4,5 | x | - | -") }
		assertFailsWith<IllegalArgumentException> { parse("hub | 1 | Name | 0,1,2 | 3,4,5 | x | foot") }
		assertFailsWith<IllegalArgumentException> { parse("hub | one | Name | 0,1,2 | 3,4,5 | x | - | -") }
		assertFailsWith<IllegalArgumentException> { parse("hub | 1 | Name | 0,1,2 | 3,4,5 | x | feet | -") }
		val line = "hub | 1 | Name | 0,1,2 | 3,4,5 | x | - | -"
		assertFailsWith<IllegalArgumentException> { parse(line, line) }
	}

	@Test
	fun `a number selects all its trips of the island, a letter one`() {
		val trips = parse(
			"hub | 4a | Up | 0,1,2 | 3,4,5 | x | - | -", "hub | 4b | Down | 0,1,2 | 3,4,5 | x | - | -", "hub | 14 | Wall | 0,1,2 | 3,4,5 | x | - | -",
			"glacite | 4a | Up | 0,1,2 | 3,4,5 | x | - | -",
		)
		fun ids(vararg wanted: String) = TripList.select(trips, "hub", wanted.toList()).map { it.id }
		assertEquals(listOf("4a", "4b", "14"), ids())
		assertEquals(listOf("4a", "4b"), ids("4"))
		assertEquals(listOf("4b", "14"), ids("4b", "14"))
	}

	@Test
	fun `the checked-in list reads, on all four islands, with settings that exist`() {
		val trips = TripList.load()
		assertEquals(setOf("hub", "glacite", "galatea", "crimson"), trips.map { it.island }.toSet())
		val numbers = trips.map { it.number.toInt() }.toSet()
		// 23 needs `/warp` as a step of the route, which the walker does not have yet.
		assertEquals((1..24).toSet() - 23, numbers)
		for (trip in trips) for ((key, _) in trip.settings) assertNotNull(SimSettings.byKey(key), "${trip.island} ${trip.id}: $key")
	}

	@Test
	fun `every profile is there and la's has the measured values`() {
		for (number in 0..12) assertNotNull(SimSettings.preset("p$number"), "p$number")
		fun value(profile: String, setting: SimSettings.Setting<*>): Any =
			SimSettings.preset(profile)!!.assignments.firstOrNull { it.setting === setting }?.value ?: setting.default
		assertEquals(330, value("p1", SimSettings.SPEED))
		assertEquals(1.2, value("p1", SimSettings.STEP_HEIGHT))
		assertEquals(4, value("p1", SimSettings.JUMP_BOOST))
		assertEquals(330, value("p1b", SimSettings.SPEED))
		assertEquals(0, value("p1b", SimSettings.JUMP_BOOST))
		assertEquals(0.08, value("p1", SimSettings.GRAVITY))
		assertEquals(500, value("p7", SimSettings.SPEED))
		assertEquals(4, value("p8", SimSettings.JUMP_BOOST))
		assertEquals(0.6, value("p8", SimSettings.STEP_HEIGHT))
		assertEquals(15, value("p10", SimSettings.SERVER_TPS))
		assertEquals(0.05, value("p12", SimSettings.WARP_REFUSE_CHANCE))
	}

	@Test
	fun `the travel disturbances are off by default`() {
		assertEquals(0, SimSettings.POSITION_DELAY.default)
		assertEquals(0.0, SimSettings.WARP_REFUSE_CHANCE.default)
		assertEquals(0.0, SimSettings.WARP_REFUSE_SPOTS.default)
		assertEquals(0, SimSettings.WARP_REFUSE_NEXT.default)
		assertEquals(0, SimSettings.NO_WARP_RADIUS.default)
		assertEquals(0.0, SimSettings.LAG_BACK_BLOCKS.default)
		assertEquals(0.0, SimSettings.PUSH_SPEED.default)
		assertEquals(20, SimSettings.SERVER_TPS.default)
		assertEquals(0, SimSettings.JUMP_BOOST.default)
		assertEquals(0, SimSettings.AUTOSTEP_RETURN_DELAY.default)
	}

	@Test
	fun `places that refuse warps stay the same for a seed and are about the wanted share`() {
		assertTrue((0..200).none { TravelSimulation.refusingSpot(it, 7, 1, 0.0) })
		assertTrue((0..200).all { TravelSimulation.refusingSpot(it, 7, 1, 1.0) })
		val spots = (0 until 3000).map { TravelSimulation.refusingSpot(it * 3, -40, 1, 0.1) }
		assertEquals(spots, (0 until 3000).map { TravelSimulation.refusingSpot(it * 3 + 2, -40, 1, 0.1) }, "one place is three blocks wide")
		assertTrue(spots.count { it } in 200..400, "${spots.count { it }} of 3000")
		assertTrue(spots != (0 until 3000).map { TravelSimulation.refusingSpot(it * 3, -40, 2, 0.1) })
	}
}
