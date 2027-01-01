package de.xclipsen.ircbridge

/**
 * The targets each ESP rule had lately, so its sound plays for new ones only. A scan is [startScan] and then a [mark] per
 * target. A target is forgotten once it is gone for longer than [expiryTicks]; the targets of the last scan never are,
 * however long ago it was, as blocks are selected again only when something changed.
 */
internal class EspSeenTargets<K : Any>(private val expiryTicks: Int) {
	private val seenByRule = HashMap<String, MutableMap<K, Int>>()
	private var lastScan = Int.MIN_VALUE

	fun startScan(tick: Int) {
		val cutoff = minOf(tick - expiryTicks, lastScan)
		lastScan = tick
		seenByRule.values.removeIf { seen ->
			seen.values.removeIf { it < cutoff }
			seen.isEmpty()
		}
	}

	/** Notes that [ruleId] has [key] in the running scan; true when it is a new one. */
	fun mark(ruleId: String, key: K): Boolean = seenByRule.getOrPut(ruleId) { HashMap() }.put(key, lastScan) == null

	fun clear() {
		seenByRule.clear()
		lastScan = Int.MIN_VALUE
	}
}
