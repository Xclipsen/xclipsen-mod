package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EditStepsTest {
	private var value = "a"
	private var saved = ""
	private var steps = EditSteps({ value }, null) { saved = value }

	private fun edit(next: String, delay: Int = 1) {
		value = next
		steps.changed(delay)
	}

	@Test
	fun `edits that follow each other quickly are saved once and are one step`() {
		edit("ab", delay = 3)
		steps.tick()
		edit("abc", delay = 3)
		repeat(2) { steps.tick() }
		assertEquals("", saved)
		steps.tick()
		assertEquals("abc", saved)
		assertEquals("a", steps.step(redo = false))
		assertFalse(steps.history.canUndo)
	}

	@Test
	fun `undo takes back what is still being edited`() {
		edit("b", delay = 10)
		assertTrue(steps.canUndo)
		value = steps.step(redo = false)!!
		assertEquals("a", value)
		assertNull(steps.step(redo = false))
		assertEquals("b", steps.step(redo = true))
	}

	@Test
	fun `the steps go on after reopening while nothing else changed the config`() {
		edit("b")
		steps.flush()
		assertSame(steps.history, EditSteps({ value }, steps.history) {}.history)
		value = "other"
		assertNotSame(steps.history, EditSteps({ value }, steps.history) {}.history)
	}
}
