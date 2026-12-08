package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.safety.BotStopCause

/**
 * The old name of [BotStopCause], which every bot shares now. Kept only for callers outside the bots that still import
 * it (`XclipsenIrcBridgeClient`); remove it once they import [BotStopCause].
 */
typealias HideonleafStopCause = BotStopCause
