package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.automation.safety.BotChat

/**
 * The chat lines the Auto Miner reacts to, pure so they are unit-tested. Colour codes and the spaces Hypixel centres
 * headlines with are ignored, and a line another player wrote ([BotChat.parsePlayerLine]) never counts.
 *
 * Seen in game (December 2026): "MITHRIL GOURMAND STARTED!", "MITHRIL GOURMAND ENDED", "Don Expresso is leaving in
 * 1 minute" and "... 20 seconds", "WOW! You found a Glacite Mineshaft portal!". The Tasty Mithril drop line is not
 * verified: any server line with "Tasty Mithril" that reads like a drop counts ([TastyMithril]).
 */
internal object AutoMinerChat {
	sealed interface Event {
		data object GourmandStarted : Event

		data object GourmandEnded : Event

		/** "Don Expresso is leaving in …": [seconds] until he leaves. */
		data class DonLeaving(val seconds: Int) : Event

		data object Portal : Event

		/** A Tasty Mithril drop of [amount] items. */
		data class TastyMithril(val amount: Int) : Event

		/** "Your Pickobulus destroyed N blocks!": Hypixel's count of the last throw. */
		data class PickobulusDestroyed(val blocks: Int) : Event
	}

	private val GOURMAND_STARTED = Regex("MITHRIL GOURMAND STARTED", RegexOption.IGNORE_CASE)
	private val GOURMAND_ENDED = Regex("MITHRIL GOURMAND ENDED", RegexOption.IGNORE_CASE)
	private val DON_LEAVING = Regex("Don Expresso is leaving in (\\d{1,3}) (minutes?|seconds?)", RegexOption.IGNORE_CASE)
	private val PORTAL = Regex("You found a Glacite Mineshaft portal", RegexOption.IGNORE_CASE)
	private val PICKOBULUS_DESTROYED = Regex("Your Pickobulus destroyed (\\d{1,4}) blocks?!", RegexOption.IGNORE_CASE)
	private val TASTY = Regex("Tasty Mithril", RegexOption.IGNORE_CASE)
	/** "RARE DROP! Tasty Mithril", "+2 Tasty Mithril", "Tasty Mithril x2", "You found Tasty Mithril": a drop, not a hint. */
	private val TASTY_DROP = Regex("drop|^\\+\\s?\\d|you found|you received|x\\s?\\d", RegexOption.IGNORE_CASE)
	private val TASTY_AMOUNT = Regex("(?:\\+\\s?(\\d{1,4})\\s*(?:x\\s*)?Tasty Mithril)|(?:Tasty Mithril\\s*x\\s?(\\d{1,4}))", RegexOption.IGNORE_CASE)
	private const val MAX_LINE_LENGTH = 256

	fun parse(line: String): Event? {
		val text = BotChat.plain(line).take(MAX_LINE_LENGTH)
		if (text.isEmpty() || BotChat.parsePlayerLine(text) != null) return null
		if (GOURMAND_STARTED.containsMatchIn(text)) return Event.GourmandStarted
		if (GOURMAND_ENDED.containsMatchIn(text)) return Event.GourmandEnded
		DON_LEAVING.find(text)?.let { match ->
			val amount = match.groupValues[1].toInt()
			return Event.DonLeaving(if (match.groupValues[2].startsWith("minute", ignoreCase = true)) amount * 60 else amount)
		}
		if (PORTAL.containsMatchIn(text)) return Event.Portal
		PICKOBULUS_DESTROYED.find(text)?.let { return Event.PickobulusDestroyed(it.groupValues[1].toInt()) }
		if (TASTY.containsMatchIn(text) && TASTY_DROP.containsMatchIn(text)) {
			val match = TASTY_AMOUNT.find(text)
			val amount = match?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull() ?: 1
			return Event.TastyMithril(amount.coerceIn(1, MAX_DROP))
		}
		return null
	}

	private const val MAX_DROP = 64
}

/**
 * Tasty Mithril of the running Mithril Gourmand, from two sources: the item count in the inventory ([onInventory],
 * sampled by the bot) and drop lines in chat ([onChat]), since a drop may only show one of them (a sack takes the item,
 * or the line text differs). A chat drop and an inventory gain within [WINDOW_TICKS] of each other are the same drop.
 * Inventory gains always count; a chat drop counts at once ([count]) and is taken back into an inventory gain that
 * follows it. Pure: ticks are passed in.
 */
internal class TastyMithrilCounter {
	private var counted = 0
	private var lastInventory = -1
	/** Inventory gains not yet matched with a chat line, and the tick of the last one. */
	private var unmatchedGain = 0
	private var gainTick = 0L
	/** Chat drops not yet matched with an inventory gain, and the tick of the last one. */
	private var unmatchedChat = 0
	private var chatTick = 0L

	/** Tasty Mithril so far: inventory gains and the chat drops no gain explained. */
	val count: Int
		get() = counted + unmatchedChat

	fun reset() {
		counted = 0
		unmatchedGain = 0
		unmatchedChat = 0
		lastInventory = -1
	}

	/** The Tasty Mithril in the inventory now; the first sample after a [reset] only sets the base. */
	fun onInventory(items: Int, tick: Long) {
		expire(tick)
		val previous = lastInventory
		lastInventory = items
		if (previous < 0 || items <= previous) return
		val gain = items - previous
		val matched = minOf(gain, unmatchedChat)
		unmatchedChat -= matched
		counted += gain
		if (gain > matched) {
			unmatchedGain += gain - matched
			gainTick = tick
		}
	}

	/** A drop line of [amount] items. */
	fun onChat(amount: Int, tick: Long) {
		expire(tick)
		val matched = minOf(amount, unmatchedGain)
		unmatchedGain -= matched
		if (amount > matched) {
			unmatchedChat += amount - matched
			chatTick = tick
		}
	}

	private fun expire(tick: Long) {
		if (unmatchedGain > 0 && tick - gainTick > WINDOW_TICKS) unmatchedGain = 0
		if (unmatchedChat > 0 && tick - chatTick > WINDOW_TICKS) {
			counted += unmatchedChat
			unmatchedChat = 0
		}
	}

	companion object {
		const val WINDOW_TICKS = 60L
	}
}
