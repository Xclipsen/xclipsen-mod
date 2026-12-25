package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.MiningDiagnostics
import de.xclipsen.ircbridge.automation.AutomationDebug
import net.fabricmc.loader.api.FabricLoader
import org.slf4j.LoggerFactory

/**
 * Debug trace of the Auto Miner: INFO lines prefixed `[AMDBG t=<client tick>]`, so a run can be reconstructed from
 * `latest.log`. Off by default in a normal client and on in the development environment (the offline sim), toggled
 * with `/xclipsen dev miner debug on|off`, never persisted. While the bot runs it also receives the shared automation
 * helpers' trace (hotbar swaps, held keys). While the mining diagnostic uploads (`/xclipsen dev miner diag on`), the
 * trace is on as well (unless turned off by the command) and goes into the same upload, on the same tick count. Builds
 * from the privat channel upload the trace of every run on their own; then it stays out of `latest.log`.
 */
internal object AutoMinerDebug {
	private const val TAG = "AMDBG"
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/autominer")

	/** Null follows the default; set by the command until the client restarts. */
	private var manual: Boolean? = null

	val enabled: Boolean
		get() = manual ?: (DEFAULT || MiningDiagnostics.upload.capturing)

	private val DEFAULT: Boolean by lazy { FabricLoader.getInstance().isDevelopmentEnvironment }

	/** Asked for by command or in the sim; otherwise the trace only runs for the upload of a recorded run. */
	private val wanted: Boolean
		get() = manual ?: (DEFAULT || MiningDiagnostics.enabled)

	fun set(on: Boolean) {
		manual = on
	}

	fun statusText(): String = "${if (enabled) "on" else "off"}/${if (manual == null) "auto" else "manual"}"

	val sink = object : AutomationDebug.Sink {
		override val enabled: Boolean
			get() = this@AutoMinerDebug.enabled

		override fun write(message: String) = this@AutoMinerDebug.write(message)

		override fun writeThrottled(key: String, interval: Int, text: String) = this@AutoMinerDebug.writeThrottled(key, interval, text)
	}

	inline fun log(message: () -> String) {
		if (enabled) write(message())
	}

	@PublishedApi
	internal fun write(message: String) {
		val tick = HotbarSwapGuard.currentTick()
		if (wanted) LOGGER.info("[AMDBG t={}] {}", tick, message)
		MiningDiagnostics.upload.capture(TAG, tick, message)
	}

	private val lastByKey = HashMap<String, Long>()
	private val lastTextByKey = HashMap<String, String>()

	/** Logs [text] for [key] only when it changed, at most once per [interval] ticks. */
	fun writeThrottled(key: String, interval: Int, text: String) {
		if (!enabled || lastTextByKey[key] == text) return
		val now = HotbarSwapGuard.currentTick()
		val last = lastByKey[key]
		if (last != null && now - last < interval) return
		lastByKey[key] = now
		lastTextByKey[key] = text
		write(text)
	}

	fun resetKeys() {
		lastByKey.clear()
		lastTextByKey.clear()
	}
}
