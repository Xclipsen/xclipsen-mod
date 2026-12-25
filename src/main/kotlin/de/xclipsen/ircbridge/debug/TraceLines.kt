package de.xclipsen.ircbridge.debug

import net.minecraft.world.entity.player.Input
import kotlin.math.abs

/**
 * The camera samples since the last per-tick trace line, in reused arrays (pure, unit-tested). Shared by the miner's
 * `CAM` lines ([de.xclipsen.ircbridge.autominer.MinerReplayTrace]) and the path recording's `MOVE` lines ([PathRecording]).
 */
internal class CameraSamples {
	private val ms = IntArray(MAX_SAMPLES)
	private val yaw = FloatArray(MAX_SAMPLES)
	private val pitch = FloatArray(MAX_SAMPLES)
	private var baseNs = 0L
	private var lastFrameNs = 0L
	var size = 0
		private set

	fun start(nowNs: Long) {
		size = 0
		baseNs = nowNs
		lastFrameNs = nowNs - MIN_FRAME_GAP_NS
	}

	/** One frame, at most one per [MIN_FRAME_GAP_NS]; past [MAX_SAMPLES] only the tick's own sample still fits. */
	fun frame(nowNs: Long, yaw: Float, pitch: Float) {
		if (nowNs - lastFrameNs < MIN_FRAME_GAP_NS || size >= MAX_SAMPLES - 1) return
		lastFrameNs = nowNs
		add(nowNs, yaw, pitch)
	}

	/** The state at the tick itself, always the last sample of its line. */
	fun tick(nowNs: Long, yaw: Float, pitch: Float) = add(nowNs, yaw, pitch)

	/** The line is written: the next one counts from its last sample, whole milliseconds, so the sum never drifts. */
	fun next() {
		if (size > 0) baseNs += ms[size - 1] * NS_PER_MS
		size = 0
	}

	private fun add(nowNs: Long, yaw: Float, pitch: Float) {
		ms[size] = ((nowNs - baseNs) / NS_PER_MS).toInt()
		this.yaw[size] = yaw
		this.pitch[size] = pitch
		size++
	}

	/** `<ms since the last line>:<yaw>/<pitch>,...`. */
	fun appendTo(out: StringBuilder) {
		for (index in 0 until size) {
			if (index > 0) out.append(',')
			out.append(ms[index]).append(':')
			TraceFormat.fixed(out, yaw[index].toDouble(), 2)
			out.append('/')
			TraceFormat.fixed(out, pitch[index].toDouble(), 2)
		}
	}

	companion object {
		/** A long stall must not make a line longer than the upload takes ([DebugUploadFormat]). */
		const val MAX_SAMPLES = 64
		private const val NS_PER_MS = 1_000_000L
		const val MIN_FRAME_GAP_NS = 12 * NS_PER_MS
	}
}

/** Pure formatting shared by the per-tick trace lines (unit-tested); numbers never follow the system locale. */
internal object TraceFormat {
	/** [value] rounded to [decimals] places with a dot, without String.format's garbage; never `-0.00`. */
	fun fixed(out: StringBuilder, value: Double, decimals: Int): StringBuilder {
		var scale = 1L
		repeat(decimals) { scale *= 10 }
		val scaled = Math.round(value * scale)
		if (scaled < 0) out.append('-')
		val magnitude = abs(scaled)
		out.append(magnitude / scale).append('.')
		var digit = scale / 10
		while (digit > 0) {
			out.append((magnitude / digit) % 10)
			digit /= 10
		}
		return out
	}

	/** `x,y,z` with three decimals. */
	fun vector(out: StringBuilder, x: Double, y: Double, z: Double): StringBuilder {
		fixed(out, x, 3).append(',')
		fixed(out, y, 3).append(',')
		return fixed(out, z, 3)
	}

	/** The movement keys of one tick: `F` `B` `L` `R` `J`, `S` = sprint, `-` = none. */
	fun keys(out: StringBuilder, keys: Input): StringBuilder {
		val before = out.length
		if (keys.forward()) out.append('F')
		if (keys.backward()) out.append('B')
		if (keys.left()) out.append('L')
		if (keys.right()) out.append('R')
		if (keys.jump()) out.append('J')
		if (keys.sprint()) out.append('S')
		if (out.length == before) out.append('-')
		return out
	}
}
