package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.debug.DebugUploadChannel
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.player.Input
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs

/**
 * What a replay of a miner run needs on top of the decisions in the trace ([AutoMinerDebug], the same lines and upload):
 * `REPLAY` once at the start, `CAM` every tick (body and the camera path between two ticks) and `BLK` for every ore or
 * bedrock change near the player. The line format is described in docs/testing.md ("Replay lines") and read by the
 * replay viewer, so a change needs a new `REPLAY` version.
 *
 * Client thread only. Off, every hook is one boolean check; on, a frame allocates nothing.
 */
internal object MinerReplayTrace {
	private const val BLOCK_RADIUS = 24.0

	private val camera = MinerReplayCamera()
	private val line = StringBuilder(256)

	/** A run is being recorded: set with the `REPLAY` line, cleared as the run or the trace ends. */
	private var recording = false

	fun onStart(module: String) {
		recording = false
		if (AutoMinerDebug.enabled) begin(module)
	}

	fun onStop() {
		recording = false
	}

	/** Per frame, after the bot turned the camera. */
	fun onFrame(player: LocalPlayer) {
		if (recording) camera.frame(System.nanoTime(), player.yRot, player.xRot)
	}

	/** End of a tick the miner ran in; the trace may be switched on or off in the middle of a run. */
	fun onTick(player: LocalPlayer, module: String, state: String) {
		if (!AutoMinerDebug.enabled) {
			recording = false
			return
		}
		if (!recording) begin(module)
		camera.tick(System.nanoTime(), player.yRot, player.xRot)
		line.setLength(0)
		MinerReplayFormat.cam(line, state, player.x, player.eyeY, player.z, player.onGround(), player.isCrouching, player.input.keyPresses, camera)
		camera.next()
		AutoMinerDebug.write(line.toString())
	}

	/** Every client-side block change while the miner runs. */
	fun onBlockChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (!recording) return
		val player = Minecraft.getInstance().player ?: return
		if (player.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) > BLOCK_RADIUS * BLOCK_RADIUS) return
		if (!isShown(oldState) && !isShown(newState)) return
		AutoMinerDebug.write("BLK ${pos.x},${pos.y},${pos.z} ${BuiltInRegistries.BLOCK.getKey(newState.block).path}")
	}

	private fun isShown(state: BlockState): Boolean = state.`is`(Blocks.BEDROCK) || HypixelOres.family(state) != null

	private fun begin(module: String) {
		recording = true
		camera.start(System.nanoTime())
		AutoMinerDebug.write(MinerReplayFormat.header(module, DebugUploadChannel.modVersion, MiningSpreadFeature.miningSpeed(null)))
	}
}

/** The camera samples since the last `CAM` line, in reused arrays (pure, unit-tested). */
internal class MinerReplayCamera {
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

	fun appendTo(out: StringBuilder) {
		for (index in 0 until size) {
			if (index > 0) out.append(',')
			out.append(ms[index]).append(':')
			MinerReplayFormat.fixed(out, yaw[index].toDouble(), 2)
			out.append('/')
			MinerReplayFormat.fixed(out, pitch[index].toDouble(), 2)
		}
	}

	companion object {
		/** A long stall must not make a line longer than the upload takes ([de.xclipsen.ircbridge.debug.DebugUploadFormat]). */
		const val MAX_SAMPLES = 64
		private const val NS_PER_MS = 1_000_000L
		const val MIN_FRAME_GAP_NS = 12 * NS_PER_MS
	}
}

/** Pure formatting of the replay lines (unit-tested); numbers never follow the system locale. */
internal object MinerReplayFormat {
	const val VERSION = 1

	fun header(module: String, modVersion: String, miningSpeed: Double?): String =
		"REPLAY v$VERSION module=$module mod=$modVersion speed=${miningSpeed?.let { Math.round(it) } ?: "?"}"

	fun cam(
		out: StringBuilder,
		state: String,
		eyeX: Double,
		eyeY: Double,
		eyeZ: Double,
		onGround: Boolean,
		crouching: Boolean,
		keys: Input,
		camera: MinerReplayCamera,
	) {
		out.append("CAM st=").append(state).append(" e=")
		fixed(out, eyeX, 3)
		out.append(',')
		fixed(out, eyeY, 3)
		out.append(',')
		fixed(out, eyeZ, 3)
		out.append(" g=").append(if (onGround) '1' else '0')
		out.append(" s=").append(if (crouching) '1' else '0')
		out.append(" k=")
		val before = out.length
		if (keys.forward()) out.append('F')
		if (keys.backward()) out.append('B')
		if (keys.left()) out.append('L')
		if (keys.right()) out.append('R')
		if (keys.jump()) out.append('J')
		if (keys.sprint()) out.append('S')
		if (out.length == before) out.append('-')
		out.append(" f=")
		camera.appendTo(out)
	}

	/** [value] rounded to [decimals] places with a dot, without String.format's garbage; never `-0.00`. */
	fun fixed(out: StringBuilder, value: Double, decimals: Int) {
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
	}
}
