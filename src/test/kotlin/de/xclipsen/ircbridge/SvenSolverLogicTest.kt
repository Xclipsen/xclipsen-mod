package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.SvenSolverRules.ChatSignal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SvenSolverLogicTest {
	private val warrior = SvenChief(10, 0.0, 70.0, 0.0)
	private val ranger = SvenChief(20, 10.0, 70.0, 0.0)

	private fun soulAt(chief: SvenChief) = SvenSoul(chief.x, chief.y + 0.5, chief.z)

	@Test
	fun `chief names count unless the chief is stunned`() {
		assertTrue(SvenSolverRules.isActiveChiefTag("☠ Warrior Wolf 2.5M/2.5M❤"))
		assertTrue(SvenSolverRules.isActiveChiefTag("Ranger Wolf 1.2M❤"))
		assertTrue(SvenSolverRules.isActiveChiefTag("Howling Wolf 10/20❤"), "a 0 inside a number is not zero health")
		assertTrue(SvenSolverRules.isActiveChiefTag("Explosive Wolf 100.0/500❤"))
		assertTrue(SvenSolverRules.isActiveChiefTag("Explosive Wolf 1,000/1,000❤"))
		assertFalse(SvenSolverRules.isActiveChiefTag("☠ Warrior Wolf 0/2.5M❤"))
		assertFalse(SvenSolverRules.isActiveChiefTag("Explosive Wolf 0.0/5❤"))
		assertFalse(SvenSolverRules.isActiveChiefTag("Ranger Wolf 0❤"), "a single health value of 0 is stunned too")
		assertFalse(SvenSolverRules.isActiveChiefTag("Ranger Wolf 0.0❤"))
		assertTrue(SvenSolverRules.isActiveChiefTag("Ranger Wolf 20❤"))
		assertTrue(SvenSolverRules.isActiveChiefTag("Ranger Wolf 2.0❤"))
		assertTrue(SvenSolverRules.isActiveChiefTag("Ranger Wolf 1,000❤"))
		assertTrue(SvenSolverRules.isChiefTag("Ranger Wolf 0❤"), "a stunned chief still has a chief tag")
		assertFalse(SvenSolverRules.isChiefTag("Sven Packmaster V 2M❤"))
		assertFalse(SvenSolverRules.isActiveChiefTag("Pack Enforcer 2M❤"))
		assertFalse(SvenSolverRules.isActiveChiefTag("Sven Packmaster V 2M❤"))
		assertEquals("Howling", SvenSolverRules.chiefKind("Howling Wolf 10/20❤"))
		assertEquals("?", SvenSolverRules.chiefKind("Pack Enforcer"))
	}

	@Test
	fun `boss tags are the soul, tier five, or any packmaster after a soul spawn`() {
		assertTrue(SvenSolverRules.isBossTag("☠ Sven Packmaster V 25M❤", soulSpawned = false))
		assertTrue(SvenSolverRules.isBossTag("Packmaster Soul", soulSpawned = false))
		assertFalse(SvenSolverRules.isBossTag("☠ Sven Packmaster IV 1M❤", soulSpawned = false))
		assertTrue(SvenSolverRules.isBossTag("☠ Sven Packmaster IV 1M❤", soulSpawned = true))
		assertFalse(SvenSolverRules.isBossTag("Warrior Wolf 1M❤", soulSpawned = true))
	}

	@Test
	fun `owner markers name the player who spawned the boss`() {
		assertEquals("Xclipsen", SvenSolverRules.markerOwner("Xclipsen's SLAYER BOSS"))
		assertEquals("Xclipsen", SvenSolverRules.markerOwner("[MVP+] Xclipsen's SLAYER BOSS"))
		assertEquals("Xclipsen", SvenSolverRules.markerOwner("Xclipsen's slayer boss"))
		assertEquals("Xclipsen", SvenSolverRules.markerOwner("Spawned by: [MVP+] Xclipsen"))
		assertEquals("Other_1", SvenSolverRules.markerOwner("Spawned by: Other_1"))
		assertNull(SvenSolverRules.markerOwner("Sven Packmaster V 25M❤"))
		assertNull(SvenSolverRules.markerOwner("'s SLAYER BOSS"))

		assertTrue(SvenSolverRules.isOwnedBy("Xclipsen's SLAYER BOSS", "xclipsen"))
		assertTrue(SvenSolverRules.isOwnedBy("XCLIPSEN'S SLAYER BOSS", "Xclipsen"))
		assertFalse(SvenSolverRules.isOwnedBy("Other's SLAYER BOSS", "Xclipsen"))
		assertFalse(SvenSolverRules.isOwnedBy(null, "Xclipsen"))
		assertFalse(SvenSolverRules.isOwnedBy("'s SLAYER BOSS", ""))
	}

	@Test
	fun `labels lose their formatting codes`() {
		assertEquals("☠ Sven Packmaster V 25M❤", SvenSolverRules.clean("§c☠ §fSven Packmaster V §a25M§c❤ "))
		assertEquals("", SvenSolverRules.clean(null))
	}

	@Test
	fun `slayer chat lines set the soul flag or reset the fight`() {
		assertEquals(ChatSignal.SOUL_SPAWNED, SvenSolverRules.chatSignal("  SLAYER BOSS! Your Packmaster Soul has spawned!"))
		assertEquals(ChatSignal.OTHER_SPAWNED, SvenSolverRules.chatSignal("SLAYER BOSS! Sven Packmaster has spawned!"))
		assertEquals(ChatSignal.RESET, SvenSolverRules.chatSignal("  SLAYER BOSS SLAIN!"))
		assertEquals(ChatSignal.RESET, SvenSolverRules.chatSignal("  SLAYER QUEST FAILED!"))
		assertEquals(ChatSignal.RESET, SvenSolverRules.chatSignal("  SLAYER QUEST STARTED!"))
		assertEquals(ChatSignal.RESET, SvenSolverRules.chatSignal("Your Slayer Quest has been cancelled!"))
		assertNull(SvenSolverRules.chatSignal("You have 3 unclaimed SLAYER rewards"))
		assertNull(SvenSolverRules.chatSignal("[MVP+] Someone: SLAYER QUEST STARTED!"))
	}

	@Test
	fun `the chief at the boss tag gains score each tick and decays`() {
		val scores = SvenPossessionScores()
		assertNull(scores.update(listOf(warrior, ranger), warrior.x, warrior.z, emptyList()))
		assertEquals(1.5, scores.score(warrior.id), 1e-9)
		assertNull(scores.update(listOf(warrior, ranger), warrior.x, warrior.z, emptyList()))
		assertEquals(1.5 * 0.9 + 1.5, scores.score(warrior.id), 1e-9, "2.85 is still below the threshold")
		assertEquals(warrior.id, scores.update(listOf(warrior, ranger), warrior.x, warrior.z, emptyList()))
		assertEquals(0.0, scores.score(ranger.id))
	}

	@Test
	fun `the anchor credit reaches one and a half blocks horizontally`() {
		val scores = SvenPossessionScores()
		val tagX = warrior.x + 1.5
		scores.update(listOf(warrior), tagX, warrior.z, emptyList())
		assertEquals(1.5, scores.score(warrior.id), 1e-9)

		scores.clear()
		scores.update(listOf(warrior), warrior.x + 1.6, warrior.z, emptyList())
		assertEquals(0.0, scores.score(warrior.id))
	}

	@Test
	fun `a soul particle credits only the nearest chief within two blocks of its body`() {
		val scores = SvenPossessionScores()
		val far = 100.0
		assertEquals(warrior.id, scores.update(listOf(warrior, ranger), far, far, listOf(soulAt(warrior))))
		assertEquals(4.0, scores.score(warrior.id), 1e-9)
		assertEquals(0.0, scores.score(ranger.id))

		scores.clear()
		scores.update(listOf(warrior), far, far, listOf(SvenSoul(warrior.x + 2.0, warrior.y + 0.5, warrior.z)))
		assertEquals(4.0, scores.score(warrior.id), 1e-9, "exactly two blocks counts")

		scores.clear()
		assertNull(scores.update(listOf(warrior), far, far, listOf(SvenSoul(warrior.x + 2.1, warrior.y + 0.5, warrior.z))))
		assertEquals(0.0, scores.score(warrior.id))
	}

	@Test
	fun `switching needs a lead of two points`() {
		val scores = SvenPossessionScores()
		val chiefs = listOf(warrior, ranger)
		val far = 100.0
		assertEquals(warrior.id, scores.update(chiefs, far, far, listOf(soulAt(warrior))))
		// Ranger 4.0 against Warrior 3.6: higher, but not by 2.0.
		assertEquals(warrior.id, scores.update(chiefs, far, far, listOf(soulAt(ranger))))
		assertEquals(3.6, scores.score(warrior.id), 1e-9)
		assertEquals(4.0, scores.score(ranger.id), 1e-9)
		// Ranger 3.6 + 4.0 = 7.6 against Warrior 3.24: the lead is enough.
		assertEquals(ranger.id, scores.update(chiefs, far, far, listOf(soulAt(ranger))))
	}

	@Test
	fun `the target stays while it is a chief, even below the threshold`() {
		val scores = SvenPossessionScores()
		val far = 100.0
		scores.update(listOf(warrior), far, far, listOf(soulAt(warrior)))
		repeat(10) { assertEquals(warrior.id, scores.update(listOf(warrior), far, far, emptyList())) }
		assertTrue(scores.score(warrior.id) < SvenPossessionScores.THRESHOLD)
	}

	@Test
	fun `a stunned or lost chief drops out with its score`() {
		val scores = SvenPossessionScores()
		val far = 100.0
		scores.update(listOf(warrior, ranger), far, far, listOf(soulAt(warrior)))
		assertNull(scores.update(listOf(ranger), far, far, emptyList()))
		assertEquals(0.0, scores.score(warrior.id))
		assertTrue(scores.scores().isEmpty())
		assertNull(scores.update(emptyList(), far, far, listOf(soulAt(warrior))))
	}

	@Test
	fun `clear forgets scores and target`() {
		val scores = SvenPossessionScores()
		scores.update(listOf(warrior), 100.0, 100.0, listOf(soulAt(warrior)))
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
	fun `config defaults and copy carry every Sven 5 Solver field`() {
		val defaults = BridgeConfig()
		assertFalse(defaults.svenSolverModuleEnabled)
		assertTrue(defaults.svenSolverHighlightEnabled && defaults.svenSolverBoxEnabled && defaults.svenSolverTracerEnabled)
		assertEquals("#55FF55", defaults.svenSolverColorHex)
		assertEquals("box", defaults.svenSolverBoxStyle)

		val changed = BridgeConfig().apply {
			svenSolverModuleEnabled = true
			svenSolverHighlightEnabled = false
			svenSolverBoxEnabled = false
			svenSolverTracerEnabled = false
			svenSolverColorHex = "#123456"
			svenSolverBoxStyle = EspBoxStyle.BOTH.serializedName
		}
		val copy = changed.copy()
		assertTrue(copy.svenSolverModuleEnabled)
		assertFalse(copy.svenSolverHighlightEnabled || copy.svenSolverBoxEnabled || copy.svenSolverTracerEnabled)
		assertEquals("#123456", copy.svenSolverColorHex)
		assertEquals("both", copy.svenSolverBoxStyle)
	}
}
