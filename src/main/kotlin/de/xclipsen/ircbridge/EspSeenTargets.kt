package de.xclipsen.ircbridge

/**
 * The targets each ESP rule had lately, so its sound plays for new ones only. A target is forgotten once the scans miss it
 * for longer than [expiryTicks]. Call [forgetOld] after the [mark]s of a scan, never between scans: blocks are
 * selected again only when something changed, and until then the ones of the last selection are still there.
 */
internal class EspSeenTargets<K : Any>(private val expiryTicks: Int) {
	private val seenByRule = HashMap<String, MutableMap<K, Int>>()

	/** Notes that [ruleId] has [key] at [tick]; true when it is a new one. */
	fun mark(ruleId: String, key: K, tick: Int): Boolean = seenByRule.getOrPut(ruleId) { HashMap() }.put(key, tick) == null

	fun forgetOld(tick: Int) {
		val cutoff = tick - expiryTicks
		seenByRule.values.removeIf { seen ->
			seen.values.removeIf { it < cutoff }
			seen.isEmpty()
		}
	}

	fun clear() = seenByRule.clear()
}
