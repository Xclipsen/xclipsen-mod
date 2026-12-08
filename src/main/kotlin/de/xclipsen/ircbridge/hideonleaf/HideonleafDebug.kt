package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.HotbarSwapGuard
import net.minecraft.client.player.LocalPlayer
import org.slf4j.LoggerFactory
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Runtime debug trace of the Hideonleaf bot: INFO lines prefixed `[HLDBG t=<client tick>]` so a failed test can be
 * reconstructed from `latest.log`. On by default (the bot is a dev feature and real-server failures need the trace),
 * toggled with `/xclipsen dev hideonleaf debug`, never persisted. Every call site checks [enabled] (or uses the inline [log]) so nothing is formatted while it is off.
 */
internal object HideonleafDebug {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")
	private const val RESPONSE_WINDOW_TICKS = 20

	/** Null follows the default (on); set by the command until the client restarts. */
	private var manual: Boolean? = null

	val enabled: Boolean
		get() = manual ?: true

	fun set(on: Boolean) {
		manual = on
	}

	/**
	 * This log as a [AutomationDebug.Sink]: routes the shared automation helpers' trace (rotation, hotbar swaps) into it
	 * while the bot runs, and is the travel executor's log (throttle and change keys shared with the bot's own lines).
	 */
	val automationSink = object : AutomationDebug.Sink {
		override val enabled: Boolean
			get() = this@HideonleafDebug.enabled

		override fun write(message: String) = this@HideonleafDebug.write(message)

		override fun writeThrottled(key: String, interval: Int, text: String) = this@HideonleafDebug.writeThrottled(key, interval, text)

		override fun isDue(key: String, interval: Int): Boolean = this@HideonleafDebug.isDue(key, interval)

		override fun isChanged(key: String, value: String): Boolean = this@HideonleafDebug.isChanged(key, value)
	}

	fun statusText(): String = "${if (enabled) "on" else "off"}/${if (manual == null) "auto" else "manual"}"

	val tick: Long
		get() = HotbarSwapGuard.currentTick()

	inline fun log(message: () -> String) {
		if (enabled) write(message())
	}

	@PublishedApi
	internal fun write(message: String) {
		val tick = HotbarSwapGuard.currentTick()
		LOGGER.info("[HLDBG t={}] {}", tick, message)
		HideonleafDebugUpload.capture("HLDBG", tick, message)
	}

	// ── Rate limiting for continuous values ───────────────────────────

	private val lastByKey = HashMap<String, Long>()
	private val lastTextByKey = HashMap<String, String>()

	/** Logs [message] for [key] only when its text changed, at most once per [interval] ticks (it is built only then). */
	inline fun throttled(key: String, interval: Int = 10, message: () -> String) {
		if (enabled && isDue(key, interval)) writeThrottled(key, interval, message())
	}

	/** [interval] ticks have passed since the last line of [key] (always before its first): [writeThrottled] may write. */
	@PublishedApi
	internal fun isDue(key: String, interval: Int): Boolean {
		val last = lastByKey[key] ?: return true
		return tick - last >= interval
	}

	@PublishedApi
	internal fun writeThrottled(key: String, interval: Int, text: String) {
		val now = tick
		if (lastTextByKey[key] == text) return
		val last = lastByKey[key]
		if (last != null && now - last < interval) return
		lastByKey[key] = now
		lastTextByKey[key] = text
		write(text)
	}

	/** Logs [text] for [key] whenever it differs from the previous value (state changes such as open/closed). */
	inline fun changed(key: String, value: Any?, message: () -> String) {
		if (enabled && isChanged(key, value.toString())) write(message())
	}

	@PublishedApi
	internal fun isChanged(key: String, value: String): Boolean {
		if (lastTextByKey[key] == value) return false
		lastTextByKey[key] = value
		return true
	}

	fun resetKeys() {
		lastByKey.clear()
		lastTextByKey.clear()
	}

	// ── Click / server response correlation ───────────────────────────

	private var clickSeq = 0
	private var clickTick = Long.MIN_VALUE
	private var clickLabel = ""
	private var clickX = 0.0
	private var clickY = 0.0
	private var clickZ = 0.0
	private var clickPredicted: DoubleArray? = null
	private var clickResolved = true

	/** Registers a use click so server messages and the position change in the next ticks are tied to it; returns its number. */
	fun onClick(label: String, player: LocalPlayer, predicted: DoubleArray?): Int {
		clickSeq++
		clickTick = tick
		clickLabel = label
		clickX = player.x
		clickY = player.y
		clickZ = player.z
		clickPredicted = predicted
		clickResolved = false
		return clickSeq
	}

	fun onMessage(text: String, overlay: Boolean) {
		if (!enabled) return
		val age = tick - clickTick
		if (age < 0 || age > RESPONSE_WINDOW_TICKS) return
		write("RESP click#$clickSeq($clickLabel) +${age}t ${if (overlay) "bar" else "chat"}: ${text.replace('\n', ' ').take(200)}")
	}

	/** Once per tick while the bot runs: reports the observed teleport (or its absence) after the last click. */
	fun onTick(player: LocalPlayer) {
		if (!enabled || clickResolved) return
		val age = tick - clickTick
		val dx = player.x - clickX
		val dy = player.y - clickY
		val dz = player.z - clickZ
		val moved = sqrt(dx * dx + dy * dy + dz * dz)
		if (moved > 0.75) {
			clickResolved = true
			val predicted = clickPredicted
			val deviation = predicted?.let {
				val px = player.x - it[0]
				val py = player.y - it[1]
				val pz = player.z - it[2]
				" dPred=${d2(sqrt(px * px + py * py + pz * pz))}"
			} ?: " dPred=n/a"
			write("RESP click#$clickSeq($clickLabel) +${age}t moved ${d2(moved)} to ${xyz(player.x, player.y, player.z)}$deviation")
		} else if (age > RESPONSE_WINDOW_TICKS) {
			clickResolved = true
			write("RESP click#$clickSeq($clickLabel) no teleport within $RESPONSE_WINDOW_TICKS ticks (moved ${d2(moved)})")
		}
	}

	// ── Etherwarp diagnosis ───────────────────────────────────────────

	/**
	 * Debug-only re-walk of the [EtherwarpRays.etherwarpTarget] voxel ray that explains its result: the hit, or why
	 * there is none ("ray ended after N cells without a solid block", "unloaded", "blocked clearance at ...").
	 */
	fun explainEtherwarp(cells: WarpCells, x0: Double, y0: Double, z0: Double, dx: Double, dy: Double, dz: Double, range: Double): String {
		val x1 = x0 + dx * range
		val y1 = y0 + dy * range
		val z1 = z0 + dz * range
		var x = floor(x0).toInt()
		var y = floor(y0).toInt()
		var z = floor(z0).toInt()
		val endX = floor(x1).toInt()
		val endY = floor(y1).toInt()
		val endZ = floor(z1).toInt()
		val dirX = x1 - x0
		val dirY = y1 - y0
		val dirZ = z1 - z0
		val stepX = sign(dirX).toInt()
		val stepY = sign(dirY).toInt()
		val stepZ = sign(dirZ).toInt()
		val invX = if (dirX != 0.0) 1.0 / dirX else Double.MAX_VALUE
		val invY = if (dirY != 0.0) 1.0 / dirY else Double.MAX_VALUE
		val invZ = if (dirZ != 0.0) 1.0 / dirZ else Double.MAX_VALUE
		val deltaX = abs(invX * stepX)
		val deltaY = abs(invY * stepY)
		val deltaZ = abs(invZ * stepZ)
		var maxX = abs((x + max(stepX, 0) - x0) * invX)
		var maxY = abs((y + max(stepY, 0) - y0) * invY)
		var maxZ = abs((z + max(stepZ, 0) - z0) * invZ)
		for (index in 0 until 1000) {
			val flags = cells.flags(x, y, z)
			val here = "[$x,$y,$z]"
			if (flags and WarpBlocks.UNKNOWN != 0) return "unknown/unloaded cell $here after ${index + 1} cells"
			if (flags and WarpBlocks.ETHER_PASS == 0) {
				if (flags and WarpBlocks.NO_TARGET != 0) return "interactable block $here (bot never targets it)"
				val feetY = y + if (flags and WarpBlocks.TALL != 0) 2 else 1
				val clearance = cells.flags(x, feetY, z) or cells.flags(x, feetY + 1, z)
				if (clearance and (WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.UNKNOWN) != 0) {
					return "hit $here but blocked clearance at [$x,$feetY..${feetY + 1},$z]"
				}
				val cx = x + 0.5 - x0
				val cy = y + 0.5 - y0
				val cz = z + 0.5 - z0
				return "hit $here dist=${d2(sqrt(cx * cx + cy * cy + cz * cz))} land=${xyz(x + 0.5, feetY.toDouble(), z + 0.5)} cells=${index + 1}"
			}
			if (x == endX && y == endY && z == endZ) return "ray ended after ${index + 1} cells at $here without a solid block"
			when {
				maxX <= maxY && maxX <= maxZ -> {
					maxX += deltaX
					x += stepX
				}
				maxY <= maxZ -> {
					maxY += deltaY
					y += stepY
				}
				else -> {
					maxZ += deltaZ
					z += stepZ
				}
			}
		}
		return "no end cell after 1000 cells"
	}

	// ── Formatting ─────────────────────────────────────────────────────

	// The shared automation formats (one implementation for every bot trace).

	fun d2(value: Double): String = AutomationDebug.d2(value)

	fun a1(value: Float): String = AutomationDebug.a1(value)

	fun xyz(x: Double, y: Double, z: Double): String = AutomationDebug.xyz(x, y, z)

	fun vec(value: DoubleArray?): String = AutomationDebug.vec(value)

	fun rot(yaw: Float, pitch: Float): String = AutomationDebug.rot(yaw, pitch)

	fun cell(pos: Long): String = AutomationDebug.cell(pos)
}
