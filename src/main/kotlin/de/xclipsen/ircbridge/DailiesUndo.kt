package de.xclipsen.ircbridge

import com.google.gson.Gson

/**
 * What the player can change in the Dailies as one text per thing, e.g. `done:fetchur`: which tasks are chosen, their
 * reminders, cooldowns and progress, the own tasks and the contest goal.
 */
internal object DailiesState {
	private const val CHOSEN = "chosen:"
	private const val MUTED = "muted:"
	private const val COOLDOWN = "cooldown:"
	private const val CUSTOM = "custom:"
	private const val DONE = "done:"
	private const val GOAL = "goal:"
	private val GSON = Gson()

	fun read(config: BridgeConfig): Map<String, String> = buildMap {
		for (id in config.dailiesSelectedTasks) put(CHOSEN + id, "")
		for (id in config.dailiesMutedReminders) put(MUTED + id, "")
		for ((id, minutes) in config.dailiesCooldownOverrides) put(COOLDOWN + id, minutes.toString())
		for (task in config.dailiesCustomTasks) put(CUSTOM + task.id, GSON.toJson(task))
		for ((id, progress) in config.dailiesProgress) put(DONE + id, GSON.toJson(progress))
		put(GOAL, config.dailiesHoneyGoal)
	}

	/** Puts one thing back to [value]; null takes it away. */
	fun write(config: BridgeConfig, key: String, value: String?) {
		val id = taskOf(key)
		when (key.removeSuffix(id)) {
			CHOSEN -> config.dailiesSelectedTasks.assign(id, value != null)
			MUTED -> config.dailiesMutedReminders.assign(id, value != null)
			COOLDOWN -> config.dailiesCooldownOverrides.assign(id, value?.toInt())
			DONE -> config.dailiesProgress.assign(id, value?.let { GSON.fromJson(it, DailyProgress::class.java) })
			GOAL -> value?.let { config.dailiesHoneyGoal = it }
			CUSTOM -> {
				val task = value?.let { GSON.fromJson(it, DailyCustomTask::class.java) }
				val index = config.dailiesCustomTasks.indexOfFirst { it.id == id }
				when {
					task == null -> config.dailiesCustomTasks.removeIf { it.id == id }
					index >= 0 -> config.dailiesCustomTasks[index] = task
					else -> config.dailiesCustomTasks += task
				}
			}
		}
	}

	/** The id of the task [key] is about; empty for the contest goal. */
	fun taskOf(key: String): String = key.substringAfter(':')

	private fun MutableList<String>.assign(id: String, present: Boolean) {
		if (!present) remove(id) else if (id !in this) add(id)
	}

	private fun <T : Any> MutableMap<String, T>.assign(id: String, value: T?) {
		if (value == null) remove(id) else this[id] = value
	}
}

/**
 * Undo and redo for the Dailies. Chat messages and Hypixel's countdowns tick off tasks while the screen is open, so a step
 * is not the whole state but only what the player changed, and it leaves alone what changed again since. Client thread only.
 */
internal class DailiesUndo {
	private class Change(val before: String?, val after: String?)

	private val undone = ArrayDeque<Map<String, Change>>()
	private val done = ArrayDeque<Map<String, Change>>()
	private var lastAt = 0L

	val canUndo: Boolean get() = done.isNotEmpty()

	/** The player's edit made [after] of [before]. Typing and moving a slider ([joins]) go on with the last step. */
	fun record(before: Map<String, String>, after: Map<String, String>, now: Long, joins: Boolean = false) {
		val step = (before.keys + after.keys).filter { before[it] != after[it] }.associateWith { Change(before[it], after[it]) }
		if (step.isEmpty()) return
		undone.clear()
		val last = done.lastOrNull()
		if (joins && last != null && last.keys == step.keys && now - lastAt < JOIN_MILLIS) {
			done.removeLast()
			val joined = step.mapValues { (key, change) -> Change(last.getValue(key).before, change.after) }.filterValues { it.before != it.after }
			if (joined.isNotEmpty()) done.addLast(joined)
		} else {
			done.addLast(step)
			if (done.size > LIMIT) done.removeFirst()
		}
		lastAt = now
	}

	/** Takes back the last step in [config]; the ids of its tasks, or null when there is nothing left. */
	fun undo(config: BridgeConfig): Set<String>? = step(config, done, undone, { it.after }, { it.before })

	fun redo(config: BridgeConfig): Set<String>? = step(config, undone, done, { it.before }, { it.after })

	private fun step(
		config: BridgeConfig, from: ArrayDeque<Map<String, Change>>, to: ArrayDeque<Map<String, Change>>, expected: (Change) -> String?, wanted: (Change) -> String?,
	): Set<String>? {
		lastAt = 0L
		while (true) {
			val step = from.removeLastOrNull() ?: return null
			val state = DailiesState.read(config)
			val open = step.filter { (key, change) -> state[key] == expected(change) }
			if (open.isEmpty()) continue
			for ((key, change) in open) DailiesState.write(config, key, wanted(change))
			to.addLast(open)
			return open.keys.mapTo(HashSet(), DailiesState::taskOf)
		}
	}

	private companion object {
		const val LIMIT = 50
		const val JOIN_MILLIS = 1_500L
	}
}
