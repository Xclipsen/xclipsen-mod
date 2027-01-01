package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfileEditsTest {
	private val order = listOf("HUB", "GARDEN", "THE_PARK")

	private fun edits(vararg names: String, change: BridgeConfig.() -> Unit = {}) = ProfileEdits(
		BridgeConfig().apply {
			activityProfiles = names.mapTo(mutableListOf()) { name -> ActivityProfile().also { it.id = name; it.name = name } }
			change()
		},
	)

	private fun command(key: String, command: String) = ProfileCommandBinding().also {
		it.key = key
		it.command = command
	}

	@Test
	fun `an island belongs to one profile and keeps the order of the list`() {
		val edits = edits("A", "B")
		val (a, b) = edits.profiles
		order.reversed().forEach { edits.setIsland(a, it, true, order) }
		assertEquals(order, a.autoIslands)
		edits.setIsland(b, "GARDEN", true, order)
		assertEquals(listOf("HUB", "THE_PARK"), a.autoIslands)
		assertSame(b, edits.islandOwner("GARDEN"))
		edits.setIsland(a, "GARDEN", false, order)
		assertSame(b, edits.islandOwner("GARDEN"))
		edits.setIsland(b, "GARDEN", false, order)
		assertNull(edits.islandOwner("GARDEN"))
	}

	@Test
	fun `a macro starts with one profile, which is written back`() {
		val edits = edits("A", "B") { MacroStart.DIVAN.setProfileId(this, "A") }
		val (a, b) = edits.profiles
		assertSame(a, edits.macroOwner(MacroStart.DIVAN))
		edits.setMacro(b, MacroStart.DIVAN, true)
		edits.setMacro(a, MacroStart.DIVAN, false)
		assertSame(b, edits.macroOwner(MacroStart.DIVAN))
		val config = BridgeConfig().also(edits::writeTo)
		assertEquals("B", MacroStart.DIVAN.profileId(config))
		assertEquals("", MacroStart.EXPERIMENTS.profileId(config))
	}

	@Test
	fun `undo brings a deleted profile back with its macros and as the active one`() {
		val edits = edits("A", "B") {
			activeActivityProfileId = "A"
			MacroStart.MOB_KILLING.setProfileId(this, "A")
		}
		val kept = edits.profiles[1]
		val before = edits.state()
		edits.delete(edits.profiles[0])
		assertEquals("", edits.activeId)
		assertNull(edits.macroOwner(MacroStart.MOB_KILLING))
		edits.restore(before)
		assertEquals(listOf("A", "B"), edits.profiles.map { it.name })
		assertSame(kept, edits.profiles[1])
		assertEquals("A", edits.activeId)
		assertSame(edits.profiles[0], edits.macroOwner(MacroStart.MOB_KILLING))
		assertEquals(before, edits.state())
	}

	@Test
	fun `a dragged key moves and replaces, with Alt it stays`() {
		val edits = edits("A", "B")
		val (a, b) = edits.profiles
		edits.setLoadoutKey(a, 3, "r")
		edits.setLoadoutKey(b, 3, "x")
		edits.giveLoadoutKey(3, a, b, copy = false)
		assertEquals("", ProfileEdits.loadoutKey(a, 3))
		assertEquals("r", ProfileEdits.loadoutKey(b, 3))

		val warp = command("g", "/warp hub")
		a.commandBindings += warp
		assertTrue(edits.giveCommand(warp, a, b, copy = true))
		assertSame(warp, a.commandBindings.single())
		assertEquals("/warp hub", b.commandBindings.single().command)
		assertTrue(edits.giveCommand(warp, a, b, copy = false))
		assertTrue(a.commandBindings.isEmpty())
		repeat(ProfilesFeature.MAX_COMMAND_BINDINGS) { b.commandBindings += command("g", "x") }
		a.commandBindings += warp
		assertFalse(edits.giveCommand(warp, a, b, copy = false))
		assertSame(warp, a.commandBindings.single())
	}

	@Test
	fun `a copy stands below its original under a free name and leaves the islands there`() {
		val edits = edits("A", "B")
		val a = edits.profiles[0]
		edits.setIsland(a, "HUB", true, order)
		val copy = edits.duplicate(a)
		val second = edits.duplicate(a)
		assertEquals(listOf("A", "A Copy 2", "A Copy", "B"), edits.profiles.map { it.name })
		assertTrue(copy.autoIslands.isEmpty())
		assertNotEquals(copy.id, second.id)
		assertEquals("Profile 5", edits.create().name)
	}

	@Test
	fun `a profile that became active by itself stays active in every step`() {
		val edits = edits("A", "B") { activeActivityProfileId = "A" }
		val history = UndoHistory(edits.state())
		edits.setIsland(edits.profiles[0], "HUB", true, order)
		history.record(edits.state())
		edits.profiles[0].name = "still typing"
		edits.follow("B")
		history.rewrite { ProfileEdits.withActive(it, "B") }
		assertEquals("B", edits.activeId)
		assertNotEquals(edits.state(), history.current)
		edits.restore(history.undo()!!)
		assertEquals("B", edits.activeId)
		assertTrue(edits.profiles[0].autoIslands.isEmpty())
		edits.restore(history.redo()!!)
		assertEquals(edits.state(), history.current)
		assertEquals("", ProfileEdits(BridgeConfig()).apply { restore(ProfileEdits.withActive(state(), "B")) }.activeId)
	}

	@Test
	fun `a config with one island on two profiles keeps it on the first`() {
		val config = BridgeConfig().apply {
			activityProfiles = listOf("A", "B").mapTo(mutableListOf()) { name ->
				ActivityProfile().also {
					it.name = name
					it.autoIslands = mutableListOf("GARDEN", "HUB".takeIf { name == "B" } ?: "GARDEN")
				}
			}
		}
		ProfilesFeature.normalizeConfig(config)
		assertEquals(listOf(listOf("GARDEN"), listOf("HUB")), config.activityProfiles.map { it.autoIslands })
	}
}
