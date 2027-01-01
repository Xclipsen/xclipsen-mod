package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RowMarksTest {
	private class Row(val name: String, val depth: Int)

	private val rows = listOf(Row("A", 0), Row("a1", 1), Row("a2", 1), Row("a3", 1), Row("B", 0), Row("b1", 1), Row("b2", 1))
	private val marks = RowMarks<Row>(Row::depth)

	private fun row(name: String) = rows.first { it.name == name }

	private fun names() = marks.inOrder(rows).map { it.name }

	@Test
	fun `ctrl click adds and removes rows and a single one is no mark`() {
		marks.reset(row("a1"))
		assertSame(row("a3"), marks.toggle(row("a3"), row("a1")))
		assertEquals(listOf("a1", "a3"), names())
		assertSame(row("a1"), marks.toggle(row("a3"), row("a3")))
		assertEquals(0, marks.size)
	}

	@Test
	fun `taking out the selected row hands the selection to another marked one`() {
		marks.reset(row("a1"))
		marks.toggle(row("a2"), row("a1"))
		marks.toggle(row("a3"), row("a2"))
		val next = marks.toggle(row("a3"), row("a3"))
		assertTrue(next === row("a1") || next === row("a2"))
		assertEquals(listOf("a1", "a2"), names())
	}

	@Test
	fun `a group never joins marked points`() {
		marks.reset(row("a1"))
		marks.toggle(row("a2"), row("a1"))
		assertSame(row("B"), marks.toggle(row("B"), row("a2")))
		assertEquals(0, marks.size)
	}

	@Test
	fun `shift click marks the range from the anchor on the same level and can shrink again`() {
		marks.reset(row("a2"))
		marks.range(row("b1"), row("a2"), rows)
		assertEquals(listOf("a2", "a3", "b1"), names())
		marks.range(row("a1"), row("b1"), rows)
		assertEquals(listOf("a1", "a2"), names())
		marks.range(row("a2"), row("a1"), rows)
		assertEquals(0, marks.size)
	}

	@Test
	fun `select all takes the block first and then the whole level`() {
		marks.reset(row("a2"))
		marks.all(row("a2"), rows)
		assertEquals(listOf("a1", "a2", "a3"), names())
		marks.all(row("a2"), rows)
		assertEquals(listOf("a1", "a2", "a3", "b1", "b2"), names())
		marks.reset(row("A"))
		marks.all(row("A"), rows)
		assertEquals(listOf("A", "B"), names())
	}

	@Test
	fun `marks of rows that are gone are dropped`() {
		marks.reset(row("a1"))
		marks.toggle(row("a2"), row("a1"))
		marks.toggle(row("b1"), row("a2"))
		marks.retain(rows.take(5))
		assertEquals(listOf("a1", "a2"), names())
		marks.retain(rows.take(2))
		assertEquals(0, marks.size)
	}
}
