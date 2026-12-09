package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.hideonleaf.HideonleafBot

/**
 * Runtime state written while a ClickGUI is open must not be reverted: the Dailies screen edits task selection,
 * muted reminders, cooldowns, custom tasks and progress on the live config, the macro learns Hideonleaf spawn
 * points, and the features keep Visitor Logbook progress, minigame progress, the Silent Disconnect status and the
 * HUD layout there, so a save from a ClickGUI takes them from there instead of writing back its stale copy.
 */
internal fun adoptLiveRuntimeState(target: BridgeConfig) {
	DailiesFeature.adoptLiveState(target)
	HideonleafBot.adoptLiveState(target)
	val live = XclipsenIrcBridgeClient.instance?.config() ?: return
	if (live === target) return
	target.visitorLogbookProgress = live.visitorLogbookProgress.toMutableMap()
	target.visitorSpokenTo = live.visitorSpokenTo.toMutableList()
	target.minigameProgress = live.minigameProgress.copy()
	target.silentDisconnectLastStatus = live.silentDisconnectLastStatus
	target.silentDisconnectRestorePending = live.silentDisconnectRestorePending
	target.hudElements = live.hudElements.mapValues { entry -> entry.value.copy() }.toMutableMap()
}
