package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.safety.BotFailsafe

/**
 * The Hideonleaf bot's own teleports for its [BotFailsafe]: a position jump within
 * [BotFailsafe.BOT_TELEPORT_WINDOW_TICKS] after a bot AOTV click ([HideonleafInput.lastAotvClickTick]) is that click's
 * teleport or its late server confirmation. Bullet clicks never teleport and do not count.
 */
internal object HideonleafAotvMoves : BotFailsafe.ExpectedMove {
	override fun isExpected(tick: Long): Boolean {
		val click = HideonleafInput.lastAotvClickTick
		return click >= 0 && tick - click <= BotFailsafe.BOT_TELEPORT_WINDOW_TICKS
	}

	override fun describe(tick: Long): String {
		val click = HideonleafInput.lastAotvClickTick
		return "last bot AOTV click ${if (click < 0) "never" else "${tick - click}t ago"}"
	}
}
