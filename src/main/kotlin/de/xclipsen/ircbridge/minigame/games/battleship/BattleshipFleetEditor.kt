package de.xclipsen.ircbridge.minigame.games.battleship

import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.CELLS
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.SIZE
import de.xclipsen.ircbridge.minigame.games.battleship.logic.Ship

/**
 * The setup-phase fleet editor: where each fleet slot (index into `FLEET`) lies, and the ship "in hand" that follows
 * the cursor. Pure state, so it is unit tested; the board draws it and maps input onto these operations.
 *
 * The ship in hand hangs on its grab point, the ship cell under the cursor. Rotating keeps that cell fixed, and a
 * ghost that would stick out of the board is pushed back inside, so every cursor position shows a usable spot.
 */
internal class BattleshipFleetEditor {
	private val placed = arrayOfNulls<Ship>(FLEET.size)

	/** Where the ship in hand was picked up from; it goes back there when the player takes another ship instead. */
	private var heldFrom: Ship? = null
	private var grab = FLEET[0] / 2

	/** The slot in hand, or -1. */
	var held: Int = 0
		private set
	private var horizontal = true

	/** Increases with every change, so texts derived from the editor know when to refresh. */
	var version: Int = 0
		private set

	val isComplete: Boolean get() = placed.all { it != null }

	val placedCount: Int get() = placed.count { it != null }

	fun ship(slot: Int): Ship? = placed.getOrNull(slot)

	/** The placed ships in slot order; a complete list is a valid `place` fleet. */
	fun ships(): List<Ship> = placed.filterNotNull()

	fun slotAt(cell: Int): Int = placed.indexOfFirst { it != null && it.covers(cell % SIZE, cell / SIZE) }

	/** The ship in hand with its grab point on [cell], pushed inside the board; null when nothing is held. */
	fun ghostAt(cell: Int): Ship? {
		if (held < 0 || cell !in 0 until CELLS) return null
		val length = FLEET[held]
		val x = cell % SIZE
		val y = cell / SIZE
		return if (horizontal) {
			Ship((x - grab).coerceIn(0, SIZE - length), y, length, true)
		} else {
			Ship(x, (y - grab).coerceIn(0, SIZE - length), length, false)
		}
	}

	/** True when [ship] lies on the board without overlapping a placed ship other than [ignoring]'s. */
	fun fits(ship: Ship, ignoring: Int = held): Boolean =
		ship.fitsOnBoard() && placed.indices.none { slot -> slot != ignoring && placed[slot]?.let { overlaps(it, ship) } == true }

	/** Drops the ship in hand at [cell] and takes the next unplaced one; returns the placed slot, or -1 on overlap. */
	fun placeAt(cell: Int): Int {
		val ship = ghostAt(cell) ?: return -1
		if (!fits(ship)) return -1
		val slot = held
		placed[slot] = ship
		heldFrom = null
		holdNextFree(after = slot)
		changed()
		return slot
	}

	/** Picks up the placed ship covering [cell], grabbing it at that cell; returns its slot or -1. */
	fun pickUpAt(cell: Int): Int {
		val slot = slotAt(cell)
		if (slot < 0) return -1
		val ship = placed[slot]!!
		release()
		placed[slot] = null
		take(slot, ship, offsetIn(ship, cell))
		return slot
	}

	/**
	 * Takes [slot] into hand, lifting it off the board when it was placed. Selecting the ship already in hand puts
	 * it back where it was picked up from.
	 */
	fun select(slot: Int) {
		if (slot !in FLEET.indices) return
		if (slot == held) {
			if (heldFrom != null) {
				release()
				changed()
			}
			return
		}
		release()
		val origin = placed[slot]
		placed[slot] = null
		take(slot, origin, FLEET[slot] / 2)
	}

	fun rotateHeld(): Boolean {
		if (held < 0) return false
		horizontal = !horizontal
		changed()
		return true
	}

	/** Turns a placed ship around [cell] (which stays covered); false when the turned ship would not fit. */
	fun rotatePlacedAt(cell: Int): Boolean {
		val slot = slotAt(cell)
		if (slot < 0) return false
		val ship = placed[slot]!!
		val offset = offsetIn(ship, cell)
		val x = cell % SIZE
		val y = cell / SIZE
		val turned = if (ship.horizontal) {
			Ship(x, (y - offset).coerceIn(0, SIZE - ship.length), ship.length, false)
		} else {
			Ship((x - offset).coerceIn(0, SIZE - ship.length), y, ship.length, true)
		}
		if (!fits(turned, ignoring = slot)) return false
		placed[slot] = turned
		changed()
		return true
	}

	/** Replaces the whole fleet, e.g. with `BattleshipRules.randomFleet`; ships fill the slots of their length. */
	fun replaceWith(fleet: List<Ship>) {
		placed.fill(null)
		val slots = BattleshipView.positionalSlots(fleet.map(Ship::length))
		fleet.forEachIndexed { index, ship -> if (slots[index] >= 0) placed[slots[index]] = ship }
		heldFrom = null
		held = -1
		holdNextFree(after = FLEET.size - 1)
		changed()
	}

	fun clear() {
		placed.fill(null)
		heldFrom = null
		horizontal = true
		take(0, null, FLEET[0] / 2)
	}

	private fun take(slot: Int, origin: Ship?, grabPoint: Int) {
		held = slot
		heldFrom = origin
		if (origin != null) horizontal = origin.horizontal
		grab = grabPoint.coerceIn(0, FLEET[slot] - 1)
		changed()
	}

	/** Returns a picked-up ship to its old spot (when still free) and empties the hand. */
	private fun release() {
		val slot = held
		val origin = heldFrom
		if (slot >= 0 && origin != null && fits(origin, ignoring = slot)) placed[slot] = origin
		held = -1
		heldFrom = null
	}

	private fun holdNextFree(after: Int) {
		val next = (1..FLEET.size).map { (after + it) % FLEET.size }.firstOrNull { placed[it] == null }
		held = next ?: -1
		grab = next?.let { FLEET[it] / 2 } ?: 0
	}

	private fun changed() {
		version++
	}

	private fun offsetIn(ship: Ship, cell: Int): Int = if (ship.horizontal) cell % SIZE - ship.x else cell / SIZE - ship.y

	private fun overlaps(first: Ship, second: Ship): Boolean = first.cells().any { second.covers(it % SIZE, it / SIZE) }
}
