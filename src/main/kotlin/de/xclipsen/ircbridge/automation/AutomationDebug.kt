package de.xclipsen.ircbridge.automation

import net.minecraft.core.BlockPos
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

	fun d3(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

	fun a1(value: Float): String = String.format(Locale.ROOT, "%.1f", value)

	fun xyz(x: Double, y: Double, z: Double): String = "(${d2(x)},${d2(y)},${d2(z)})"

	fun vec(value: DoubleArray?): String = if (value == null) "none" else xyz(value[0], value[1], value[2])

	fun rot(yaw: Float, pitch: Float): String = "${a1(yaw)}/${a1(pitch)}"

	/** A packed block position as [x,y,z], or "none" for [EtherwarpRays.NONE]. */
	fun cell(pos: Long): String =
		if (pos == EtherwarpRays.NONE) "none" else "[${BlockPos.getX(pos)},${BlockPos.getY(pos)},${BlockPos.getZ(pos)}]"
}
