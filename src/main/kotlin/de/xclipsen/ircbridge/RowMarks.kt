package de.xclipsen.ircbridge

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Which rows of a list are marked together (Ctrl+click, Shift+click, Ctrl+A). Rows are compared by identity. Empty while
 * at most one row is selected, so a plain selection costs nothing. All marked rows have the same [depth]: marking a group
 * while points are marked starts anew with the group.
 */
internal class RowMarks<T : Any>(private val depth: (T) -> Int) {
	private val marks: MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())
	/** Where a Shift+click range starts: the last row clicked without Shift. */
	private var anchor: T? = null

	val size: Int get() = marks.size

	operator fun contains(row: T): Boolean = row in marks

	/** The marked rows in the order of [rows]. */
	fun inOrder(rows: List<T>): List<T> = if (marks.isEmpty()) emptyList() else rows.filter { it in marks }

	/** A plain selection of [row]. */
	fun reset(row: T?) {
		marks.clear()
		anchor = row
	}

	/** Marks or unmarks [row] beside the [selected] one; returns the row that is the selected one from now on. */
	fun toggle(row: T, selected: T?): T? {
		anchor = row
		if (selected == null || selected === row && marks.isEmpty() || depth(selected) != depth(row)) {
			marks.clear()
			return row
		}
		marks += selected
		if (!marks.add(row)) marks -= row
		val next = if (row in marks) row else if (selected in marks) selected else marks.first()
		if (marks.size == 1) marks.clear()
		return next
	}

	/** Marks the rows of [rows] from the anchor (or the [selected] row) to [row] that lie on its level. */
	fun range(row: T, selected: T?, rows: List<T>): T {
		val start = anchor?.takeIf { a -> rows.any { it === a } } ?: selected
		val from = rows.indexOfFirst { it === start }
		val to = rows.indexOfFirst { it === row }
		marks.clear()
		if (from < 0 || to < 0 || depth(rows[from]) != depth(row)) {
			anchor = row
			return row
		}
		for (index in minOf(from, to)..maxOf(from, to)) if (depth(rows[index]) == depth(row)) marks += rows[index]
		if (marks.size == 1) marks.clear()
		anchor = start
		return row
	}

	/** Marks the rows of [selected]'s block (a group's points); when they are marked already, all rows on its level. */
	fun all(selected: T, rows: List<T>) {
		val at = rows.indexOfFirst { it === selected }
		if (at < 0) return
		val level = depth(selected)
		var first = at
		while (first > 0 && depth(rows[first - 1]) >= level) first--
		var last = at
		while (last < rows.lastIndex && depth(rows[last + 1]) >= level) last++
		val block = rows.subList(first, last + 1).filter { depth(it) == level }
		val wanted = if (marks.size >= block.size || block.size == 1) rows.filter { depth(it) == level } else block
		marks.clear()
		if (wanted.size > 1) marks += wanted
	}

	/** Drops marks of rows that are gone. */
	fun retain(rows: List<T>) {
		if (marks.isEmpty()) return
		val live: MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())
		live += rows
		marks.retainAll(live)
		if (marks.size == 1) marks.clear()
	}
}
