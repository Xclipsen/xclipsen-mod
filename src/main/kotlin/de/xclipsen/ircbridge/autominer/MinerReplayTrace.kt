package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.debug.CameraSamples
import de.xclipsen.ircbridge.debug.DebugUploadChannel
import de.xclipsen.ircbridge.debug.TraceFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.player.Input
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState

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

	private val camera = CameraSamples()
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

/** Pure formatting of the replay lines (unit-tested), on the shared [TraceFormat]. */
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
		camera: CameraSamples,
	) {
		out.append("CAM st=").append(state).append(" e=")
		TraceFormat.vector(out, eyeX, eyeY, eyeZ)
		out.append(" g=").append(if (onGround) '1' else '0')
		out.append(" s=").append(if (crouching) '1' else '0')
		out.append(" k=")
		TraceFormat.keys(out, keys)
		out.append(" f=")
		camera.appendTo(out)
	}
}
