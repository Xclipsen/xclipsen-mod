package de.xclipsen.testmod

import de.xclipsen.ircbridge.IslandType
import net.minecraft.core.BlockPos
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The islands' lists of fixed travel trips and the player profiles they run with. */
class TripListTest {
	private val hub = "island | hub | HUB | -2,69,-70 | overworld"

	private fun parse(vararg lines: String) = TripList.parse("hub", listOf(hub) + lines).trips

	@Test
	fun `the first line says what the island is`() {
		val island = TripList.parse("crimson", listOf("# comment", "island | crimson | CRIMSON_ISLE | -360,80,-430 | the_nether"))
		assertEquals("CRIMSON_ISLE", island.type)
		assertEquals(BlockPos(-360, 80, -430), island.spawn)
		assertEquals("the_nether", island.dimension)
		assertTrue(island.trips.isEmpty())
		assertFailsWith<IllegalArgumentException>("another island") { TripList.parse("rift", listOf(hub)) }
		assertFailsWith<IllegalArgumentException>("no island line") { TripList.parse("hub", listOf("hub | 1 | Name | 0,1,2 | 3,4,5 | x | - | -")) }
		assertFailsWith<IllegalArgumentException>("two") { parse(hub) }
		assertFailsWith<IllegalArgumentException>("dimension") { TripList.parse("hub", listOf("island | hub | HUB | 0,1,2 | nether")) }
	}

	@Test
	fun `what the island line sets holds for all its trips, before the trip's own settings`() {
		val rift = TripList.parse("rift", listOf("island | rift | THE_RIFT | 0,1,2 | the_end | foot jumpBoost=0", "rift | 1 | Name | 0,1,2 | 3,4,5 | x | jumpBoost=2 | -", "rift | 2 | Name | 0,1,2 | 3,4,5 | x | - | -"))
		assertTrue(rift.trips.all { it.foot })
		assertEquals(listOf(listOf("jumpBoost" to "0", "jumpBoost" to "2"), listOf("jumpBoost" to "0")), rift.trips.map { it.settings })
		assertFailsWith<IllegalArgumentException>("the island line comes first") { TripList.parse("hub", listOf("hub | 1 | Name | 0,1,2 | 3,4,5 | x | - | -", hub)) }
	}

	@Test
	fun `a pad is touched by a body that stands on it or in it`() {
		val pad = TripList.parse("hub", listOf(hub, "pad | exit | 85,71,-155 | 88,71,-152 | THE_FARMING_ISLANDS")).pads.single()
		assertEquals("exit", pad.kind)
		assertEquals("THE_FARMING_ISLANDS", pad.leadsTo)
		assertTrue(pad.touches(87.0, 72.0, -153.0))
		assertTrue(pad.touches(89.2, 72.0, -153.0), "with one side of the body")
		assertTrue(pad.touches(87.0, 71.0, -153.0), "in it, like a portal")
		assertFalse(pad.touches(89.4, 72.0, -153.0), "beside it")
		assertFalse(pad.touches(87.0, 72.5, -153.0), "in the air above it")
		assertFalse(pad.touches(87.0, 69.1, -153.0), "below it")
		assertFailsWith<IllegalArgumentException> { parse("pad | exit | 88,71,-155 | 85,71,-152 | X") }
		assertFailsWith<IllegalArgumentException> { parse("pad | door | 85,71,-155 | 88,71,-152 | X") }
	}

	@Test
	fun `a line holds the way, the disturbances and the rules`() {
		val trip = parse("# comment", "", "hub | 19b | A door | -47,69,-73 | -47,69,-59 | stops | foot body=-47,69,-65 pushSpeed=0.8 | outcome=stops giveup<=240").single()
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
		assertNull(trip.stand)
		assertTrue(trip.settings.isEmpty())
	}

	@Test
	fun `a stand to fish has a yaw`() {
		assertEquals(-90f, parse("hub | 48 | Fish | 0,1,2 | 3,4,5 | x | stand=-90 | held>=60").single().stand)
		assertFailsWith<IllegalArgumentException> { parse("hub | 48 | Fish | 0,1,2 | 3,4,5 | x | stand=east | -") }
	}

	@Test
	fun `an unreadable or repeated line is an error`() {
		assertFailsWith<IllegalArgumentException> { parse("hub | 1 | Name | 0,1 | 3,4,5 | x | - | -") }
		assertFailsWith<IllegalArgumentException> { parse("galatea | 1 | Name | 0,1,2 | 3,4,5 | x | - | -") }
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
		)
		fun ids(vararg wanted: String) = TripList.select(trips, wanted.toList()).map { it.id }
		assertEquals(listOf("4a", "4b", "14"), ids())
		assertEquals(listOf("4a", "4b"), ids("4"))
		assertEquals(listOf("4b", "14"), ids("4b", "14"))
	}

	@Test
	fun `every checked-in list reads, with an island and settings that exist and no trip that begins or ends on a pad`() {
		val folder = File("src/testmod/resources/xclipsen_testmod_trips")
		val lists = (folder.listFiles()!! + File(folder, "waiting").listFiles()!!).filter { it.name.endsWith(".txt") }
		assertTrue(lists.map { it.name }.containsAll(listOf("hub.txt", "glacite.txt", "galatea.txt", "crimson.txt", "rift.txt")), "$lists")
		for (list in lists) {
			val name = list.name.removeSuffix(".txt")
			val island = TripList.parse(name, list.readLines())
			assertTrue(IslandType.entries.any { it.name == island.type }, "$name: ${island.type}")
			assertTrue(island.trips.isNotEmpty(), name)
			for (trip in island.trips) {
				for ((key, _) in trip.settings) assertNotNull(SimSettings.byKey(key), "$name ${trip.id}: $key")
				for (place in listOf(trip.start, trip.goal)) assertNull(island.pads.firstOrNull { it.touches(place.x + 0.5, place.y.toDouble(), place.z + 0.5) }?.leadsTo, "$name ${trip.id}: $place")
			}
		}
		assertNotNull(TripList.load("hub"))
		assertNull(TripList.load("lotus_atoll"), "waits for its terrain")
		assertNull(TripList.load("atlantis"))
		assertNull(TripList.load("../hub"))
	}

	@Test
	fun `every profile is there and la's has the measured values`() {
		for (number in 0..12) assertNotNull(SimSettings.preset("p$number"), "p$number")
		fun value(profile: String, setting: SimSettings.Setting<*>): Any =
			SimSettings.preset(profile)!!.assignments.firstOrNull { it.setting === setting }?.value ?: setting.default
		assertEquals(400, value("p1", SimSettings.SPEED))
		assertEquals(1.2, value("p1", SimSettings.STEP_HEIGHT))
		assertEquals(4, value("p1", SimSettings.JUMP_BOOST))
		assertEquals(400, value("p1b", SimSettings.SPEED))
		assertEquals(0, value("p1b", SimSettings.JUMP_BOOST))
		assertEquals(0.08, value("p1", SimSettings.GRAVITY))
		assertEquals(listOf<Any>(100, 200, 300, 500), listOf("p4", "p5", "p6", "p7").map { value(it, SimSettings.SPEED) })
		assertEquals(4, value("p4", SimSettings.JUMP_BOOST))
		assertEquals(4, value("p2", SimSettings.JUMP_BOOST))
		assertEquals(0.6, value("p2", SimSettings.STEP_HEIGHT))
		assertEquals(0, value("p8", SimSettings.JUMP_BOOST))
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
