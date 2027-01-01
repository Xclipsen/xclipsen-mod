package de.xclipsen.ircbridge

import com.google.gson.Gson

/** What the ESP editor does to the rules and categories as a whole: undo states and moves of several rules. Pure. */
internal object EspEdits {
	private class Content(val rules: List<EspRule>, val categories: List<EspCategory>)

	private val GSON = Gson()

	/** Everything that can be undone as one text. Opening and closing a category is no edit, so it makes no difference. */
	fun stateOf(rules: List<EspRule>, categories: List<EspCategory>): String =
		GSON.toJson(Content(rules, categories.map { category -> category.copy().also { it.collapsed = false } }))

	/**
	 * Brings [rules] and [categories] back to [state]. What is the same in it keeps its object, and a category stays open
	 * or closed. Returns the rules that were not there before, e.g. deleted ones.
	 */
	fun restore(state: String, rules: MutableList<EspRule>, categories: MutableList<EspCategory>): List<EspRule> {
		val content = GSON.fromJson(state, Content::class.java)
		val before = rules.associateBy(EspRule::id)
		val next = content.rules.map { rule -> before[rule.id]?.takeIf { GSON.toJson(it) == GSON.toJson(rule) } ?: rule }
		val nextCategories = content.categories.map { category ->
			val current = EspCategory.find(categories, category.name) ?: return@map category
			if (current.name == category.name && current.enabled == category.enabled) current else category.also { it.collapsed = current.collapsed }
		}
		rules.clear()
		rules += next
		categories.clear()
		categories += nextCategories
		return next.filter { it.id !in before }
	}

	/** Moves [moving] in their order into [category] right before [before], or to the end of that category without one. */
	fun move(rules: MutableList<EspRule>, categories: List<EspCategory>, moving: List<EspRule>, category: EspCategory?, before: EspRule?) {
		rules.removeAll { rule -> moving.any { it === rule } }
		moving.forEach { it.category = category?.name.orEmpty() }
		val at = rules.indexOfFirst { it === before }
		rules.addAll(if (at >= 0) at else rules.size, moving)
		sort(rules, categories)
	}

	/** Moves [moving] right before [before], or to the end without one; their rules go with them. */
	fun moveCategories(rules: MutableList<EspRule>, categories: MutableList<EspCategory>, moving: List<EspCategory>, before: EspCategory?) {
		categories.removeAll { category -> moving.any { it === category } }
		val at = categories.indexOfFirst { it === before }
		categories.addAll(if (at >= 0) at else categories.size, moving)
		sort(rules, categories)
	}

	/** Keeps [rules] in list order, so the higher rule still wins exactly as the list shows it. */
	fun sort(rules: MutableList<EspRule>, categories: List<EspCategory>) {
		val ordered = EspCategory.ordered(rules, categories)
		rules.clear()
		rules += ordered
	}
}
