package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.fairysouls.FairySoulProfile
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot

/**
 * Runtime state written while a ClickGUI is open must not be reverted: the Dailies screen edits task selection,
 * muted reminders, cooldowns, custom tasks and progress on the live config, the macro learns Hideonleaf spawn
 * points, and the features keep Visitor Logbook progress, the Silent Disconnect status, the HUD layout and the progress of
 * [adoptRuntimeProgress] there, so a save from a ClickGUI takes them from there instead of writing back its stale copy.
 */
internal fun adoptLiveRuntimeState(target: BridgeConfig) {
	DailiesFeature.adoptLiveState(target)
	HideonleafBot.adoptLiveState(target)
	val live = XclipsenIrcBridgeClient.instance?.config() ?: return
	if (live === target) return
	target.visitorLogbookProgress = live.visitorLogbookProgress.toMutableMap()
	target.visitorSpokenTo = live.visitorSpokenTo.toMutableList()
	adoptRuntimeProgress(target, live)
	target.silentDisconnectLastStatus = live.silentDisconnectLastStatus
	target.silentDisconnectRestorePending = live.silentDisconnectRestorePending
	target.hudElements = live.hudElements.mapValues { entry -> entry.value.copy() }.toMutableMap()
}

/**
 * What only the running game changes and no screen edits: minigame progress (match results, opponents, solo bests), what
 * the travel learned about the warps, and the found Fairy Souls. Every save takes it from the [live] config instead of the
 * copy a screen took when it opened.
 */
internal fun adoptRuntimeProgress(target: BridgeConfig, live: BridgeConfig) {
	target.minigameProgress = live.minigameProgress.copy()
	target.travelWarpsLocked = live.travelWarpsLocked.toMutableMap()
	target.travelWarpsLearned = live.travelWarpsLearned.mapValues { it.value.copy() }.toMutableMap()
	target.fairySoulProgress = FairySoulProfile.copyAll(live.fairySoulProgress)
}
