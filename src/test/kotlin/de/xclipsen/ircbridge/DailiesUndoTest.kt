package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DailiesUndoTest {
	private val config = BridgeConfig()
	private val undo = DailiesUndo()

	private fun edit(now: Long = 0L, joins: Boolean = false, change: () -> Unit) {
		val before = DailiesState.read(config)
		change()
		undo.record(before, DailiesState.read(config), now, joins)
	}

	private fun progress(at: Long) = DailyProgress().also {
		it.completedAtMs = at
		it.progress = 1
	}

	@Test
	fun `a deleted task comes back with everything about it`() {
		val id = DailiesCatalog.CUSTOM_PREFIX + "1"
		config.dailiesCustomTasks.add(DailyCustomTask().also { it.id = id; it.name = "Mine" })
		config.dailiesSelectedTasks.add(id)
		config.dailiesMutedReminders.add(id)
		config.dailiesProgress[id] = progress(5)
		edit {
			config.dailiesCustomTasks.clear()
			config.dailiesSelectedTasks.remove(id)
			config.dailiesMutedReminders.remove(id)
			config.dailiesProgress.remove(id)
		}
		assertEquals(setOf(id), undo.undo(config))
		assertEquals("Mine", config.dailiesCustomTasks.single().name)
		assertTrue(id in config.dailiesSelectedTasks && id in config.dailiesMutedReminders)
		assertEquals(5L, config.dailiesProgress[id]?.completedAtMs)
		assertEquals(setOf(id), undo.redo(config))
		assertTrue(config.dailiesCustomTasks.isEmpty() && id !in config.dailiesSelectedTasks && id !in config.dailiesProgress)
	}

	@Test
	fun `what the mod ticked off meanwhile stays`() {
		edit { config.dailiesProgress["fetchur"] = progress(1) }
		config.dailiesProgress["puzzler"] = progress(2)
		undo.undo(config)
		assertEquals(setOf("puzzler"), config.dailiesProgress.keys)

		edit { config.dailiesCooldownOverrides["ubik"] = 30 }
		edit { config.dailiesProgress["fetchur"] = progress(3) }
		config.dailiesProgress["fetchur"] = progress(4)
		// The step about Fetchur no longer fits, so the one before it is taken back.
		assertEquals(setOf("ubik"), undo.undo(config))
		assertEquals(4L, config.dailiesProgress["fetchur"]?.completedAtMs)
		assertNull(undo.undo(config))
	}

	@Test
	fun `a slider is one step and a pause starts another`() {
		for (minutes in 1..4) edit(now = minutes * 100L, joins = true) { config.dailiesCooldownOverrides["ubik"] = minutes }
		edit(now = 10_000L, joins = true) { config.dailiesCooldownOverrides["ubik"] = 9 }
		undo.undo(config)
		assertEquals(4, config.dailiesCooldownOverrides["ubik"])
		undo.undo(config)
		assertNull(config.dailiesCooldownOverrides["ubik"])
		assertFalse(undo.canUndo)
	}

	@Test
	fun `a slider that ends where it began is no step`() {
		edit(now = 100L, joins = true) { config.dailiesCooldownOverrides["ubik"] = 5 }
		edit(now = 200L, joins = true) { config.dailiesCooldownOverrides.remove("ubik") }
		assertFalse(undo.canUndo)
	}

	@Test
	fun `an edit that changes nothing is no step and a new one ends redo`() {
		edit { }
		assertFalse(undo.canUndo)
		val before = config.dailiesHoneyGoal
		edit { config.dailiesHoneyGoal = "RARE" }
		undo.undo(config)
		assertEquals(before, config.dailiesHoneyGoal)
		edit { config.dailiesSelectedTasks.add("ubik") }
		assertNull(undo.redo(config))
	}
}
