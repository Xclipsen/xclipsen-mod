package de.xclipsen.ircbridge.mobkill.crux

import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.mobkill.MobFootwork
import de.xclipsen.ircbridge.mobkill.MobHits
import de.xclipsen.ircbridge.mobkill.MobKillingRule
import de.xclipsen.ircbridge.mobkill.MobTemplate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the crux fights brought to the bot's shared parts. */
class CruxHelpersTest {
	private fun body(x: Double, z: Double, yaw: Float) = MobFootwork.Body(x, 100.0, z, 0.0, 0.0, yaw, 0.1, 0.6)

	@Test
	fun `steps lead where they are wanted whatever way the look goes`() {
		val feet = MobFootwork()
		val ground = WalkGrid.floor()
		// South is yaw 0.
		assertEquals(MobFootwork.FORWARD or MobFootwork.SPRINT, feet.toward(ground, body(0.5, 0.5, 0.0f), 0.0, 1.0))
		assertEquals(MobFootwork.BACK, feet.toward(ground, body(0.5, 0.5, 0.0f), 0.0, -1.0))
		assertEquals(MobFootwork.LEFT, feet.toward(ground, body(0.5, 0.5, 0.0f), 1.0, 0.0))
		assertEquals(MobFootwork.FORWARD or MobFootwork.RIGHT, feet.toward(ground, body(0.5, 0.5, 90.0f), -3.0, -3.0))
	}

	@Test
	fun `sprints only as far from an edge as the sprint needs`() {
		// The ground ends at z 6; the body runs towards it at a high Speed.
		val ground = WalkGrid.floor(z1 = 5)
		val seen = HashSet<Int>()
		for (step in 0..50) {
			val z = 0.5 + step * 0.1
			val keys = MobFootwork().toward(ground, MobFootwork.Body(0.5, 100.0, z, 0.0, 0.0, 0.0f, 0.5, 0.6), 0.0, 1.0)
			if (keys and MobFootwork.SPRINT != 0) assertTrue(z < 5.0, "sprints at $z")
			seen += keys
		}
		assertTrue(MobFootwork.FORWARD in seen, "$seen")
	}

	@Test
	fun `a mob that goes on as another entity is no kill`() {
		val hits = MobHits()
		val alive = MobHits.State(82.0, false, 0.0, 100.0, 0.0)
		hits.sent(7, "Shy", "rule", 10, alive)
		hits.move(7, 9)
		assertEquals(1, hits.on(9))
		assertEquals(0, hits.on(7))
		assertTrue(hits.update(12, 4) { id -> if (id == 9) alive else null }.isEmpty())
		assertEquals(listOf(9), hits.update(13, 4) { null }.map { it.id })
	}

	@Test
	fun `no step over an edge or into a wall`() {
		val feet = MobFootwork()
		val pillar = WalkGrid().set(0, 99, 0)
		assertEquals(MobFootwork.NONE, feet.toward(pillar, body(0.5, 0.5, 0.0f), 0.0, 1.0))
		val wall = WalkGrid.floor().box(-5, 100, 1, 0, 103, 1)
		val keys = feet.toward(wall, body(0.5, 0.65, 0.0f), 0.2, 1.0)
		assertTrue(keys and MobFootwork.FORWARD == 0, "$keys")
	}

	@Test
	fun `tells for how long hits do nothing, and forgets them after a phase`() {
		val hits = MobHits()
		val alive = MobHits.State(82.0, false, 0.0, 100.0, 0.0)
		for (tick in 0L..12L step 3) hits.sent(7, "Shy", "rule", tick, alive)
		assertEquals(0, hits.vainTicks(7, 20))
		hits.sent(7, "Shy", "rule", 15, alive)
		assertEquals(20, hits.vainTicks(7, 20))
		hits.renew(7)
		assertEquals(0, hits.vainTicks(7, 60))
		assertTrue(hits.update(60, 4) { alive }.none { it.outcome == MobHits.Outcome.IMMUNE })
	}

	@Test
	fun `every mob of the template has its fight, the vampires have none`() {
		val rules = ArrayList<MobKillingRule>()
		assertEquals(5, MobTemplate.RIFT_CRUXES.addTo(rules))
		assertEquals(listOf("Shy", "Shadow", "Volt", "Scribe", "Frozille"), rules.map { it.name })
		assertTrue(rules.all { it.matchMode() == EspNameMatchMode.EXACT && CruxMobs.tactic(it.name) != null })
		assertEquals(0, MobTemplate.RIFT_CRUXES.addTo(rules))
		assertNull(CruxMobs.tactic("Splatter"))
		assertNull(CruxMobs.tactic("Thrall"))
	}

	@Test
	fun `a fight is asked for anew for every mob`() {
		assertTrue(assertNotNull(CruxMobs.tactic("Volt")) !== CruxMobs.tactic("Volt"))
	}

	@Test
	fun `angles between a look and a place`() {
		assertEquals(0.0, Bearings.angle(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 5.0), 1.0E-6)
		assertEquals(180.0, Bearings.angle(180.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 5.0), 1.0E-6)
		assertEquals(90.0, Bearings.angle(0.0, -90.0, 0.0, 0.0, 0.0, 0.0, 0.0, 5.0), 1.0E-6)
		assertEquals(-170.0, Bearings.wrap(190.0), 1.0E-9)
		assertEquals(170.0, Bearings.wrap(-190.0), 1.0E-9)
	}

	@Test
	fun `the way to look is the middle of the widest gap`() {
		// One to the south and one to the east: north west.
		val away = Bearings.away(0.0, 0.0, listOf(0.0 to 5.0, 5.0 to 0.0), 0.0f)
		assertEquals(135.0f, away[0], 0.1f)
		assertEquals(0.0f, away[1])
		assertEquals(33.0f, Bearings.away(0.0, 0.0, emptyList(), 33.0f)[0])
	}
}
