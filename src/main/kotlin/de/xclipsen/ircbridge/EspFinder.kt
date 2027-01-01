package de.xclipsen.ircbridge

import java.util.Locale

/**
 * The search behind the ESP editor's "Add" field: which names match what the player typed, best first. Pure; the screen
 * reads the registries and the world.
 */
internal object EspFinder {
	/** The groups of results, in the order they are shown. */
	enum class Section(val title: String, val hint: String = "") {
		AROUND("Around you now", "nearest first, what you look at on top"),
		SKYBLOCK("SkyBlock"),
		MOBS("Mobs"),
		BLOCKS("Blocks"),
		ITEMS("Dropped items"),
		SKINS("Skins nearby"),
		ANY("Any"),
		RULES("Your rules"),
	}

	/** An entry of a game registry with its English name, both lower case for the search. */
	class Named(val id: String, val name: String) {
		val searchName = name.lowercase(Locale.ROOT)
		val searchId = id.substringAfter(':').replace('_', ' ')
	}

	fun words(query: String): List<String> = query.trim().lowercase(Locale.ROOT).split(' ', '_').filter(String::isNotEmpty)

	/** Every word of the query is in one of [texts]. */
	fun matches(words: List<String>, vararg texts: String): Boolean = words.all { word -> texts.any { it.contains(word, ignoreCase = true) } }

	/** The [limit] best names: the exact one, those that begin with the query, a word that does, the rest; short ones first. */
	fun rank(names: List<Named>, query: String, limit: Int): List<Named> {
		val words = words(query)
		if (words.isEmpty()) return emptyList()
		val text = words.joinToString(" ")
		return names.filter { matches(words, it.searchName, it.searchId) }
			.sortedWith(compareBy({ score(it, text) }, { it.name.length }, { it.name }))
			.take(limit)
	}

	private fun score(named: Named, text: String): Int = minOf(score(named.searchName, text), score(named.searchId, text))

	private fun score(name: String, text: String): Int = when {
		name == text -> 0
		name.startsWith(text) -> 1
		name.contains(" $text") -> 2
		else -> 3
	}

	/**
	 * What is around: what the player looks at first, then the nearest. While the pointer is on the list, [previous] (the
	 * keys as shown) keeps its order and new things go to the end, so no row moves away from under the pointer.
	 */
	fun <T> aroundOrder(things: List<T>, lookedAt: (T) -> Boolean, distance: (T) -> Double, key: (T) -> Any, previous: List<Any>? = null): List<T> {
		val sorted = things.sortedWith(compareBy({ !lookedAt(it) }, { distance(it) }))
		if (previous == null) return sorted
		val positions = previous.withIndex().associate { (index, value) -> value to index }
		return sorted.sortedBy { positions[key(it)] ?: Int.MAX_VALUE }
	}
}
