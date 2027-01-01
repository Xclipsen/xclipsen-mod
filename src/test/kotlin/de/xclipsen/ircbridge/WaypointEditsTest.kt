package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WaypointEditsTest {
	private fun group(name: String, vararg points: String) = XclipsenWaypointGroup().also { group ->
		group.name = name
		group.waypoints = points.map { point -> XclipsenWaypoint().also { it.name = point } }.toMutableList()
	}

	private fun XclipsenWaypointGroup.names() = waypoints.joinToString("") { it.name }

	private fun XclipsenWaypointGroup.points(names: String) = waypoints.filter { it.name in names }

	@Test
	fun `a waypoint type that looked like another one is read as that one`() {
		val read = listOf("waypoint", "highlight", "outlined_waypoint", "OUTLINED_HIGHLIGHT", "Outline", "", null, "beam").map(XclipsenWaypointType::from)
		val (filled, outlined, outline) = XclipsenWaypointType.entries
		assertEquals(listOf(filled, filled, outlined, outlined, outline, filled, filled, filled), read)
	}

	@Test
	fun `undo and redo step through the states and a new change drops the redo`() {
		val history = UndoHistory(0, limit = 2)
		assertNull(history.undo())
		(1..3).forEach(history::record)
		assertEquals(2, history.undo())
		assertEquals(1, history.undo())
		assertNull(history.undo())
		assertEquals(2, history.redo())
		history.record(9)
		assertFalse(history.canRedo)
		assertEquals(2, history.undo())
	}

	@Test
	fun `what the mod changes itself joins the last step and a step without an effect goes`() {
		val history = UndoHistory("a")
		history.record("b")
		history.amend("c")
		assertEquals("a", history.undo())
		assertEquals("c", history.redo())
		history.record("d")
		history.amend("c")
		assertEquals("a", history.undo())
		assertFalse(history.canUndo)
	}

	@Test
	fun `a change to every step keeps undo and redo and drops steps without an effect`() {
		val history = UndoHistory("a1")
		listOf("a2", "b2", "b3").forEach(history::record)
		assertEquals("b2", history.undo())
		history.rewrite { "x" + it[1] }
		assertEquals("x2", history.current)
		assertEquals("x3", history.redo())
		assertEquals("x2", history.undo())
		assertEquals("x1", history.undo())
		assertFalse(history.canUndo)
	}

	@Test
	fun `restoring brings back values, order and deleted groups in the same objects`() {
		val first = group("A", "1", "2", "3")
		val second = group("B", "4")
		val groups = mutableListOf(first, second)
		val before = WaypointState.of(groups)
		val moved = first.waypoints[0]
		first.waypoints = mutableListOf(first.waypoints[2], first.waypoints[1])
		moved.x = 50
		second.waypoints += moved
		second.name = "C"
		val after = WaypointState.of(groups, before)
		groups.remove(first)
		assertFalse(before.matches(groups))

		before.restore(groups)
		assertTrue(before.matches(groups))
		assertSame(first, groups[0])
		assertSame(moved, first.waypoints[0])
		assertEquals(0, moved.x)
		assertEquals("B", second.name)
		assertEquals("123", first.names())

		after.restore(groups)
		assertEquals("32", first.names())
		assertEquals("41", second.names())
		assertEquals(50, moved.x)
	}

	@Test
	fun `a state does not follow later edits`() {
		val groups = mutableListOf(group("A", "1"))
		val state = WaypointState.of(groups)
		groups[0].waypoints[0].name = "x"
		val next = WaypointState.of(groups, state)
		assertFalse(state.matches(groups))
		assertTrue(next.matches(groups))
	}

	@Test
	fun `points move within and between groups, also before one of themselves`() {
		val a = group("A", "1", "2", "3", "4", "5")
		val b = group("B", "6", "7")
		val groups = listOf(a, b)
		assertTrue(WaypointMoves.move(groups, a.points("24"), a, a.waypoints[1]))
		assertEquals("12435", a.names())
		assertTrue(WaypointMoves.move(groups, a.points("15"), b, b.waypoints[1]))
		assertEquals("243", a.names())
		assertEquals("6157", b.names())
		assertTrue(WaypointMoves.move(groups, a.points("2") + b.points("6"), a, null))
		assertEquals("4326", a.names())
		assertEquals("157", b.names())
	}

	@Test
	fun `a full group takes no points from outside but can still be sorted`() {
		val full = group("A", *Array(WaypointFeature.MAX_WAYPOINTS_PER_GROUP) { "p" })
		val other = group("B", "1")
		val groups = listOf(full, other)
		assertFalse(WaypointMoves.move(groups, other.waypoints.toList(), full, null))
		assertEquals(1, other.waypoints.size)
		val first = full.waypoints[0]
		assertTrue(WaypointMoves.move(groups, listOf(first), full, null))
		assertSame(first, full.waypoints.last())
	}

	@Test
	fun `copies go to their place and leave the originals alone`() {
		val a = group("A", "1", "2", "3")
		val copies = WaypointMoves.copy(a.points("13"), a, a.waypoints[1])
		assertEquals("11323", a.names())
		copies[0].name = "x"
		assertEquals("1x323", a.names())
	}

	@Test
	fun `a block steps past its neighbour and stops at the ends`() {
		val a = group("A", "1", "2", "3", "4", "5")
		assertTrue(WaypointMoves.step(a, a.points("24"), -1))
		assertEquals("24135", a.names())
		assertFalse(WaypointMoves.step(a, a.points("24"), -1))
		assertTrue(WaypointMoves.step(a, a.points("24"), 1))
		assertEquals("12435", a.names())
		assertFalse(WaypointMoves.step(a, a.points("5"), 1))
	}
}
