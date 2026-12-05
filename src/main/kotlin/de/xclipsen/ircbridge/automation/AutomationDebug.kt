package de.xclipsen.ircbridge.automation

import java.util.Locale

/**
 * Optional debug trace for the shared automation helpers. The owner that wants their decisions in its own log (the
 * Hideonleaf bot while it runs) installs a [Sink]; without one nothing is formatted.
 */
internal object AutomationDebug {
	interface Sink {
		val enabled: Boolean

		fun write(message: String)

		fun writeThrottled(key: String, interval: Int, text: String)
	}

	var sink: Sink? = null

	inline fun log(message: () -> String) {
		val target = sink ?: return
		if (target.enabled) target.write(message())
	}

	inline fun throttled(key: String, interval: Int = 10, message: () -> String) {
		val target = sink ?: return
		if (target.enabled) target.writeThrottled(key, interval, message())
	}

	fun d2(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

	fun a1(value: Float): String = String.format(Locale.ROOT, "%.1f", value)
}
