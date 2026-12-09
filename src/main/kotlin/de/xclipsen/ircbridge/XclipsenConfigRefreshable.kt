package de.xclipsen.ircbridge

/** A ClickGUI screen that reloads its working copy when a sub-screen saved the config behind its back. */
interface XclipsenConfigRefreshable {
	fun refreshAfterExternalConfigChange()
}
