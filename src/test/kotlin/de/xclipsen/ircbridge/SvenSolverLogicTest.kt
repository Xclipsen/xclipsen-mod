package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The labels and chat lines are those seen on pictures of real fights (docs/sven-solver.md). */
class SvenSolverLogicTest {
	private val warrior = SvenWolf(10, SvenWolfKind.WARRIOR, 0.0, 70.0, 0.0)
	private val ranger = SvenWolf(20, SvenWolfKind.RANGER, 10.0, 70.0, 0.0)
	private val howling = SvenWolf(30, SvenWolfKind.HOWLING, 0.0, 70.0, 10.0)
	private val explosive = SvenWolf(40, SvenWolfKind.EXPLOSIVE, -10.0, 70.0, 0.0)
	private val all = listOf(ranger, howling, warrior, explosive)

	private fun soulAt(chief: SvenWolf) = SvenSoul(chief.x, chief.y + 0.5, chief.z)

	@Test
	fun `boss tags carry tier and health`() {
		assertEquals(SvenBossTag(5, 39_600_000.0, 0.66), SvenSolverRules.bossTag("[Lv512]  ☠ Packmaster Soul 39.6M/60M❤"))
		val second = SvenSolverRules.bossTag("[Lv88] ☠ Sven Packmaster II 33.8k/500k❤")
		assertEquals(2, second?.tier)
		assertEquals(0.0676, second?.healthShare ?: 0.0, 1e-9)
		assertEquals(listOf(1, 3, 4), listOf("I", "III", "IV").map { SvenSolverRules.bossTag("☠ Sven Packmaster $it 1M/2M❤")?.tier })
		assertTrue(SvenSolverRules.bossTag("☠ Packmaster Soul 1/60M❤")?.alive == true)
		assertFalse(SvenSolverRules.bossTag("☠ Packmaster Soul 0/60M❤")?.alive ?: true)
		assertFalse(SvenSolverRules.bossTag("☠ Packmaster Soul 0❤")?.alive ?: true)
		assertNull(SvenSolverRules.bossTag("[Lv320] Follower Soul 3M/3M❤"), "a miniboss is not the boss")
		assertNull(SvenSolverRules.bossTag("Warrior Wolf 1M❤"))
		assertNull(SvenSolverRules.bossTag("Xclipsen's SLAYER BOSS"))
	}

	@Test
	fun `wolf tags name the kind and show whether it is alive`() {
		assertEquals(SvenWolfKind.EXPLOSIVE, SvenSolverRules.wolfKind("[Lv381]  ☠ Explosive Wolf 7.6M/8M❤"))
		assertEquals(SvenWolfKind.WARRIOR, SvenSolverRules.wolfKind("Warrior Wolf 125k/125k❤"))
		assertEquals(SvenWolfKind.RANGER, SvenSolverRules.wolfKind("Ranger Wolf 0/8M❤"), "a stunned chief still has a tag")
		assertNull(SvenSolverRules.wolfKind("[Lv67] Old Wolf 15k/15k❤"))
		assertNull(SvenSolverRules.wolfKind("☠ Sven Packmaster IV 2M/10M❤"))
		assertFalse(SvenSolverRules.isAlive("Ranger Wolf 0/8M❤"))
		assertFalse(SvenSolverRules.isAlive("Ranger Wolf 0❤"))
		assertTrue(SvenSolverRules.isAlive("Ranger Wolf 10/20❤"))
		assertTrue(SvenSolverRules.isAlive("Ranger Wolf"), "no health in the tag says nothing")
	}

	@Test
	fun `the timer line shows the vulnerable seconds and the protection`() {
		assertEquals(SvenTimer(0, 0), SvenSolverRules.timer("03:59"))
		assertEquals(SvenTimer(5, 0), SvenSolverRules.timer("Vulnerable (5s) 03:53"))
		assertEquals(SvenTimer(0, 100), SvenSolverRules.timer("Protected (100%) 02:10"))
		assertEquals(SvenTimer(5, 80), SvenSolverRules.timer("Vulnerable (5s) Protected (80%) \u28475 03:41"))
		assertNull(SvenSolverRules.timer("Xclipsen's SLAYER BOSS"))
		assertNull(SvenSolverRules.timer("Warrior Wolf 1M/8M❤"))
	}

	@Test
	fun `the fight log names no other player`() {
		assertEquals("own SLAYER BOSS", SvenSolverRules.logLabel("Xclipsen's SLAYER BOSS", "xclipsen"))
		assertEquals("other SLAYER BOSS", SvenSolverRules.logLabel("Derailious' SLAYER BOSS", "Xclipsen"))
		for (own in listOf("03:59", "[Lv381] ☠ Explosive Wolf 7.6M/8M❤", "☠ Packmaster Soul 1M/60M❤", "Stunned (2s)")) {
			assertEquals(own, SvenSolverRules.logLabel(own, "Xclipsen"))
		}
		assertEquals("other text (29 characters)", SvenSolverRules.logLabel("[Lv100] Someone's Golden Drag", "Xclipsen"))
		assertTrue(SvenSolverRules.isLoggedChat("SLAYER BOSS! The ☠ Packmaster Soul spawned!"))
		assertTrue(SvenSolverRules.isLoggedChat("Removed 3 Bloodfrenzy!"))
		assertFalse(SvenSolverRules.isLoggedChat("[MVP+] Someone: SLAYER BOSS! lol"))
		assertFalse(SvenSolverRules.isLoggedChat("Removed Someone from your friends list!"))
	}

	@Test
	fun `labels lose their formatting codes`() {
		assertEquals("☠ Sven Packmaster V 25M❤", SvenSolverRules.clean("§c☠ §fSven Packmaster V §a25M§c❤ "))
		assertEquals("", SvenSolverRules.clean(null))
	}

	@Test
	fun `up to two pups the boss is the target`() {
		assertEquals(SvenTarget.Boss, SvenPupPlan.target(emptyList(), 0, 1.0, null))
		assertEquals(SvenTarget.Boss, SvenPupPlan.target(listOf(warrior), 25, 0.5, null))
		assertEquals(SvenTarget.Boss, SvenPupPlan.target(listOf(warrior, ranger), 50, 0.5, warrior.id))
	}

	@Test
	fun `with three or four pups the most dangerous one comes first and stays the target`() {
		assertEquals(SvenTarget.Wolf(warrior.id), SvenPupPlan.target(listOf(ranger, howling, warrior), 75, 0.5, null))
		assertEquals(SvenTarget.Wolf(explosive.id), SvenPupPlan.target(all, 100, 0.5, null))
		assertEquals(SvenTarget.Wolf(ranger.id), SvenPupPlan.target(all, 100, 0.5, ranger.id), "no switch before it is dead")
		assertEquals(SvenTarget.Wolf(howling.id), SvenPupPlan.target(listOf(ranger, howling, explosive).filter { it != explosive }, 75, 0.5, explosive.id))
	}

	@Test
	fun `a nearly dead boss is finished unless it is immune`() {
		assertEquals(SvenTarget.Boss, SvenPupPlan.target(listOf(ranger, howling, warrior), 75, 0.1, null))
		assertEquals(SvenTarget.Wolf(explosive.id), SvenPupPlan.target(all, 100, 0.1, null))
		assertEquals(SvenTarget.None, SvenPupPlan.target(emptyList(), 100, 0.5, null), "immune, and its pups are not in sight")
	}

	@Test
	fun `the soul is hit while vulnerable and in the last phase, else its chief`() {
		val vulnerable = SvenTimer(5, 0)
		val plain = SvenTimer(0, 0)
		assertEquals(SvenTarget.Boss, SvenSoulPlan.target(false, vulnerable, 0.9, null, warrior.id))
		assertEquals(SvenTarget.Boss, SvenSoulPlan.target(false, SvenTimer(5, 80), 0.5, null, null))
		assertEquals(SvenTarget.Wolf(warrior.id), SvenSoulPlan.target(false, plain, 0.9, null, warrior.id))
		assertEquals(SvenTarget.Boss, SvenSoulPlan.target(false, plain, 0.33, null, warrior.id))
		assertEquals(SvenTarget.Boss, SvenSoulPlan.target(false, null, null, null, null))
		assertEquals(SvenTarget.None, SvenSoulPlan.target(false, SvenTimer(0, 100), 0.9, null, null))
		assertEquals(SvenTarget.Wolf(ranger.id), SvenSoulPlan.target(true, plain, 0.5, ranger.id, warrior.id))
		assertEquals(SvenTarget.None, SvenSoulPlan.target(true, plain, 0.5, null, warrior.id), "not sure: mark nothing")
	}

	@Test
	fun `the flight of the boss singles out the chief ahead`() {
		val flight = SvenFlight()
		var heading: Int? = null
		for (step in 0..20) heading = flight.update(step * 0.2, 0.0, all)
		assertEquals(ranger.id, heading)

		flight.clear()
		assertNull(flight.update(5.0, 0.0, all), "one position is no direction")
		repeat(20) { heading = flight.update(5.0, 0.0, all) }
		assertNull(heading, "a hovering boss heads nowhere")

		flight.clear()
		for (step in 0..10) heading = flight.update(-step * 0.2, step * 0.2, all)
		assertNull(heading, "between two chiefs")

		flight.clear()
		for (step in 0..6) heading = flight.update(step * 0.2, 0.0, all)
		assertNull(heading, "a moment in its direction is not enough")
	}

	@Test
	fun `the chief under the boss tag is sure after eight ticks`() {
		val scores = SvenPossessionScores()
		repeat(7) { assertNull(scores.update(all, warrior.x + 1.5, warrior.z, emptyList())) }
		assertEquals(warrior.id, scores.update(all, warrior.x + 1.5, warrior.z, emptyList()))
		assertEquals(0.0, scores.score(ranger.id))

		scores.clear()
		repeat(20) { assertNull(scores.update(all, warrior.x + 1.6, warrior.z, emptyList()), "too far beside it") }
	}

	@Test
	fun `one sign alone is not enough, two are`() {
		val far = 100.0
		val scores = SvenPossessionScores()
		assertNull(scores.update(all, far, far, listOf(soulAt(warrior))))
		assertEquals(4.0, scores.score(warrior.id), 1e-9)
		assertEquals(warrior.id, scores.update(all, far, far, emptyList(), setOf(warrior.id)))

		scores.clear()
		repeat(20) { assertNull(scores.update(all, far, far, emptyList(), setOf(ranger.id)), "acting counts once") }

		scores.clear()
		assertNull(scores.update(all, far, far, List(3) { SvenSoul(warrior.x + 2.1, warrior.y + 0.5, warrior.z) }))
		assertEquals(0.0, scores.score(warrior.id), "souls further than two blocks away are not its own")
	}

	@Test
	fun `another chief acting up does not outweigh the tag`() {
		val scores = SvenPossessionScores()
		repeat(15) { scores.update(all, warrior.x, warrior.z, emptyList()) }
		assertEquals(warrior.id, scores.update(all, warrior.x, warrior.z, emptyList(), setOf(ranger.id)))
		repeat(3) { assertEquals(warrior.id, scores.update(all, ranger.x, ranger.z, emptyList()), "a chief running past") }
		repeat(15) { scores.update(all, ranger.x, ranger.z, emptyList()) }
		assertEquals(ranger.id, scores.target, "a new possession")
	}

	@Test
	fun `the target stays without new signs and goes when the chief is stunned`() {
		val scores = SvenPossessionScores()
		repeat(10) { scores.update(all, warrior.x, warrior.z, emptyList()) }
		repeat(20) { assertEquals(warrior.id, scores.update(all, 100.0, 100.0, emptyList())) }
		assertNull(scores.update(all - warrior, 100.0, 100.0, emptyList()))
		assertEquals(0.0, scores.score(warrior.id))
		assertNull(scores.update(emptyList(), 100.0, 100.0, listOf(soulAt(warrior))))
	}

	@Test
	fun `clear forgets scores and target`() {
		val scores = SvenPossessionScores()
		repeat(10) { scores.update(all, warrior.x, warrior.z, emptyList()) }
		scores.clear()
		assertNull(scores.target)
		assertTrue(scores.scores().isEmpty())
	}

	@Test
	fun `box styles are stored by name and fall back to box`() {
		assertEquals(EspBoxStyle.BOX, EspBoxStyle.from("box"))
		assertEquals(EspBoxStyle.WIREFRAME, EspBoxStyle.from("Wireframe"))
		assertEquals(EspBoxStyle.BOTH, EspBoxStyle.from("BOTH"))
		assertEquals(EspBoxStyle.BOX, EspBoxStyle.from(null))
		assertEquals(EspBoxStyle.BOX, EspBoxStyle.from("filled"))
		assertTrue(EspBoxStyle.BOTH.fill && EspBoxStyle.BOTH.outline)
		assertFalse(EspBoxStyle.WIREFRAME.fill)
	}

	@Test
	fun `config defaults and copy carry every Sven Solver field`() {
		val defaults = BridgeConfig()
		assertFalse(defaults.svenSolverModuleEnabled)
		assertTrue(defaults.svenSolverHighlightEnabled && defaults.svenSolverBoxEnabled && defaults.svenSolverTracerEnabled)
		assertEquals("#55FF55", defaults.svenSolverColorHex)
		assertEquals("box", defaults.svenSolverBoxStyle)
		assertTrue(defaults.svenSolverOnlyTargetGlows)
		assertFalse(defaults.svenSolverFightLogEnabled)

		val changed = BridgeConfig().apply {
			svenSolverModuleEnabled = true
			svenSolverHighlightEnabled = false
			svenSolverBoxEnabled = false
			svenSolverTracerEnabled = false
			svenSolverColorHex = "#123456"
			svenSolverBoxStyle = EspBoxStyle.BOTH.serializedName
			svenSolverOnlyTargetGlows = false
			svenSolverFightLogEnabled = true
		}
		val copy = changed.copy()
		assertTrue(copy.svenSolverModuleEnabled)
		assertFalse(copy.svenSolverHighlightEnabled || copy.svenSolverBoxEnabled || copy.svenSolverTracerEnabled)
		assertEquals("#123456", copy.svenSolverColorHex)
		assertEquals("both", copy.svenSolverBoxStyle)
		assertFalse(copy.svenSolverOnlyTargetGlows)
		assertTrue(copy.svenSolverFightLogEnabled)
	}
}
