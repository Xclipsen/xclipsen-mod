package de.xclipsen.testmod

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.event.Event
import net.minecraft.resources.Identifier
import java.util.Locale

/**
 * How long the client's ticks take on the wall clock, all of a tick from the first listener to the last: a bot's searches and scans
 * run in there. Client thread.
 */
internal object TickTimes {
	private val FIRST = Identifier.fromNamespaceAndPath("xclipsen_testmod", "first")
	private val LAST = Identifier.fromNamespaceAndPath("xclipsen_testmod", "last")
	private val nanos = ArrayList<Long>()
	private var since = 0L
	var records = false

	fun register() {
		ClientTickEvents.START_CLIENT_TICK.addPhaseOrdering(FIRST, Event.DEFAULT_PHASE)
		ClientTickEvents.START_CLIENT_TICK.register(FIRST) { since = System.nanoTime() }
		ClientTickEvents.END_CLIENT_TICK.addPhaseOrdering(Event.DEFAULT_PHASE, LAST)
		ClientTickEvents.END_CLIENT_TICK.register(LAST) { if (records) nanos += System.nanoTime() - since }
	}

	fun line(): String {
		val sorted = nanos.sorted()
		fun share(part: Double) = String.format(Locale.ROOT, "%.2f", (sorted.getOrNull(((sorted.size - 1) * part).toInt()) ?: 0L) / 1.0E6)
		return "ticks=${sorted.size} p50=${share(0.5)} p99=${share(0.99)} max=${share(1.0)}"
	}
}
