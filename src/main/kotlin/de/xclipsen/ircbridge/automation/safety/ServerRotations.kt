package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.HotbarSwapGuard
import net.minecraft.client.Minecraft
import net.minecraft.util.Mth
import kotlin.math.abs

/**
 * Camera turns the server forced on the player: a position packet (`ClientboundPlayerPositionPacket`) or a rotation
 * packet (`ClientboundPlayerRotationPacket`) that changed the player's yaw or pitch. The packet hooks
 * (`ClientPacketListenerMixin`) read the rotation once the client thread handles the packet ([beforePacket]) and again
 * after the packet was applied ([afterPacket]); only the packet can have turned the player in between, so the turn is
 * the server's and never [de.xclipsen.ircbridge.automation.HumanRotation]'s, which turns the camera per frame. The last
 * [CAPACITY] turns are kept with a sequence number, so every [BotFailsafe] reads the ones since its own last check.
 * Observes only: nothing here sends, cancels or changes packets. Client thread only.
 */
internal object ServerRotations {
	/** Turns kept for the failsafes; a check reads them every tick, so a few cover any burst of packets. */
	const val CAPACITY = 8

	/** Below this (degrees) a packet kept the rotation (relative zero turns, float noise): not recorded. */
	private const val MIN_TURN_DEGREES = 0.01f

	private val seqs = LongArray(CAPACITY)
	private val ticks = LongArray(CAPACITY)
	private val degrees = FloatArray(CAPACITY)
	private val fromYaws = FloatArray(CAPACITY)
	private val fromPitches = FloatArray(CAPACITY)
	private val toYaws = FloatArray(CAPACITY)
	private val toPitches = FloatArray(CAPACITY)
	private val sources = arrayOfNulls<String>(CAPACITY)

	/** Sequence number of the newest turn (0: none yet). */
	var sequence = 0L
		private set

	private var pendingYaw = Float.NaN
	private var pendingPitch = Float.NaN

	/**
	 * The turn from one rotation to another as the failsafe measures it: the yaw difference wrapped into -180..180 (so
	 * 179° to -179° is 2°, not 358°) plus the pitch difference.
	 */
	fun turnDegrees(fromYaw: Float, fromPitch: Float, toYaw: Float, toPitch: Float): Float =
		abs(Mth.wrapDegrees(toYaw - fromYaw)) + abs(toPitch - fromPitch)

	/** Packet hook, on the client thread before the packet is applied: the rotation it starts from. */
	fun beforePacket() {
		val player = Minecraft.getInstance().player
		pendingYaw = player?.yRot ?: Float.NaN
		pendingPitch = player?.xRot ?: Float.NaN
	}

	/** Packet hook, after the packet was applied: records the turn it made, if any. [source] names the packet. */
	fun afterPacket(source: String) {
		val fromYaw = pendingYaw
		val fromPitch = pendingPitch
		pendingYaw = Float.NaN
		pendingPitch = Float.NaN
		val player = Minecraft.getInstance().player ?: return
		if (fromYaw.isNaN() || fromPitch.isNaN()) return
		record(source, HotbarSwapGuard.currentTick(), fromYaw, fromPitch, player.yRot, player.xRot)
	}

	/** Records one turn (the packet hooks; tests). Turns below [MIN_TURN_DEGREES] are no turn. */
	fun record(source: String, tick: Long, fromYaw: Float, fromPitch: Float, toYaw: Float, toPitch: Float) {
		val turned = turnDegrees(fromYaw, fromPitch, toYaw, toPitch)
		if (!(turned >= MIN_TURN_DEGREES)) return
		val index = ((++sequence) % CAPACITY).toInt()
		seqs[index] = sequence
		ticks[index] = tick
		degrees[index] = turned
		fromYaws[index] = fromYaw
		fromPitches[index] = fromPitch
		toYaws[index] = toYaw
		toPitches[index] = toPitch
		sources[index] = source
	}

	/**
	 * The largest recorded turn after sequence [afterSeq] for which [include] (given the turn's tick) holds, or null.
	 * Turns older than the last [CAPACITY] are gone; a failsafe reads them every tick, so none is missed in practice.
	 */
	fun largestSince(afterSeq: Long, include: (Long) -> Boolean): Turn? {
		var best = -1
		for (index in 0 until CAPACITY) {
			if (seqs[index] <= afterSeq || seqs[index] == 0L || !include(ticks[index])) continue
			if (best < 0 || degrees[index] > degrees[best]) best = index
		}
		if (best < 0) return null
		return Turn(
			sources[best].orEmpty(), ticks[best], degrees[best], fromYaws[best], fromPitches[best], toYaws[best], toPitches[best],
		)
	}

	/** Forgets every recorded turn (tests). */
	fun clear() {
		seqs.fill(0L)
		sequence = 0L
		pendingYaw = Float.NaN
		pendingPitch = Float.NaN
	}

	/** One forced turn: [degrees] as [turnDegrees] measures it, made by a [source] packet in [tick]. */
	class Turn(
		val source: String,
		val tick: Long,
		val degrees: Float,
		val fromYaw: Float,
		val fromPitch: Float,
		val toYaw: Float,
		val toPitch: Float,
	)
}
