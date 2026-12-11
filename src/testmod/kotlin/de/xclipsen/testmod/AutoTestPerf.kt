package de.xclipsen.testmod

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.event.Event
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import java.util.Locale

/**
 * Client tick and frame times of an [AutoTest] run, logged once at its end:
 *
 * `[AutoTest] PERF ticks=<n> tickMs p50=<x> p99=<x> max=<x> over50=<n> frames=<n> frameMs p50=<x> p99=<x>
 * maxAt=<t> firstMs=<x>` (one line)
 *
 * A tick runs from the first to the last `ClientTickEvents` listener (the phases below wrap every mod's tick work and
 * vanilla's); `over50` counts ticks above the 50 ms budget, `maxAt` is the run tick of the longest one and `firstMs`
 * the tick the scenario started its bot in (setup such as a saved config included). A frame is the client's own frame
 * time (`Minecraft.getFrameTimeNs`: ticks and render, not the frame limiter's wait), sampled once per frame from the
 * HUD. Recorded only while the scenario runs, client thread, two clock reads and one array store per tick and frame.
 */
object AutoTestPerf {
	private val START_PHASE = Identifier.fromNamespaceAndPath("xclipsen_testmod", "perf_tick_start")
	private val END_PHASE = Identifier.fromNamespaceAndPath("xclipsen_testmod", "perf_tick_end")
	private val HUD_ID = Identifier.fromNamespaceAndPath("xclipsen_testmod", "perf_frame")

	/** The longest run (1800 s) at 20 ticks and up to 120 frames per second. */
	private const val MAX_TICKS = 1800 * 20
	private const val MAX_FRAMES = 1800 * 120
	private const val TICK_BUDGET_MICROS = 50_000

	private val tickMicros = IntArray(MAX_TICKS)
	private val frameMicros = IntArray(MAX_FRAMES)
	private var ticks = 0
	private var frames = 0
	private var maxAt = -1
	private var maxMicros = -1
	private var tickStart = 0L
	private var recording = false

	/** Only for AutoTest launches, so manual sessions carry no listener. */
	fun register() {
		ClientTickEvents.START_CLIENT_TICK.addPhaseOrdering(START_PHASE, Event.DEFAULT_PHASE)
		ClientTickEvents.START_CLIENT_TICK.register(START_PHASE) { tickStart = System.nanoTime() }
		ClientTickEvents.END_CLIENT_TICK.addPhaseOrdering(Event.DEFAULT_PHASE, END_PHASE)
		ClientTickEvents.END_CLIENT_TICK.register(END_PHASE) {
			if (recording && tickStart != 0L && ticks < MAX_TICKS) {
				val tick = micros(System.nanoTime() - tickStart)
				if (tick > maxMicros) {
					maxMicros = tick
					maxAt = ticks
				}
				tickMicros[ticks++] = tick
			}
		}
		HudElementRegistry.addLast(HUD_ID) { _, _ ->
			if (recording && frames < MAX_FRAMES) frameMicros[frames++] = micros(Minecraft.getInstance().frameTimeNs)
		}
	}

	fun start() {
		recording = true
	}

	fun stop() {
		recording = false
	}

	fun line(): String {
		val tickValues = tickMicros.copyOf(ticks).also { it.sort() }
		val frameValues = frameMicros.copyOf(frames).also { it.sort() }
		val over = tickValues.count { it > TICK_BUDGET_MICROS }
		return "PERF ticks=$ticks tickMs p50=${ms(tickValues, 0.5)} p99=${ms(tickValues, 0.99)} max=${ms(tickValues, 1.0)} " +
			"over50=$over frames=$frames frameMs p50=${ms(frameValues, 0.5)} p99=${ms(frameValues, 0.99)} " +
			"maxAt=$maxAt firstMs=${if (ticks > 0) "%.2f".format(Locale.ROOT, tickMicros[0] / 1000.0) else "n/a"}"
	}

	private fun micros(nanos: Long): Int = (nanos / 1000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

	/** Nearest-rank percentile of sorted microseconds, in milliseconds. */
	private fun ms(sorted: IntArray, fraction: Double): String {
		if (sorted.isEmpty()) return "n/a"
		val index = (kotlin.math.ceil(fraction * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)
		return "%.2f".format(Locale.ROOT, sorted[index] / 1000.0)
	}
}
