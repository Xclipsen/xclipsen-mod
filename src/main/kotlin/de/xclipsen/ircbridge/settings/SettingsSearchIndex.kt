package de.xclipsen.ircbridge.settings

import java.util.Locale

/**
 * The ClickGUI search over module labels and descriptions and every declared setting label, group and description.
 * It is built once per screen open; [filter] runs only when the query changes. [K] is the module key.
 */
class SettingsSearchIndex<K>(modules: List<Module<K>>) {
	class Module<K>(val key: K, val label: String, val description: String, val settings: List<Entry>)

	/** One searchable setting; [path] is what the result shows, e.g. `Alert › Alert Sound`. */
	class Entry(val group: String, val label: String, val description: String?, val setting: Setting?) {
		val path: String = if (group.isBlank()) label else "$group › $label"
		internal val haystack: String = listOfNotNull(group, label, description).joinToString("\n").lowercase(Locale.ROOT)
	}

	/** A module that matches by its own text ([moduleMatches]) or through at least one of [settings]. */
	class Match<K>(val key: K, val moduleMatches: Boolean, val settings: List<Entry>)

	private class Indexed<K>(val module: Module<K>, val haystack: String)

	private val indexed = modules.map { Indexed(it, (it.label + "\n" + it.description).lowercase(Locale.ROOT)) }

	/** Matches in module order; a blank query matches nothing (the screen then shows the categories). */
	fun filter(query: String): List<Match<K>> {
		val needle = query.trim().lowercase(Locale.ROOT)
		if (needle.isEmpty()) return emptyList()
		val result = ArrayList<Match<K>>()
		for (entry in indexed) {
			val moduleMatches = needle in entry.haystack
			val settings = entry.module.settings.filter { needle in it.haystack }
			if (moduleMatches || settings.isNotEmpty()) result += Match(entry.module.key, moduleMatches, settings)
		}
		return result
	}

	companion object {
		/** The index entries of a module's settings: each setting with its group name as the path prefix. */
		internal fun entriesOf(module: ModuleSettings): List<Entry> = module.groups.flatMap { group ->
			group.settings.map { Entry(group.label, it.label, it.description, it) }
		}
	}
}
