package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.DailiesCatalog.Reset
import de.xclipsen.ircbridge.DailiesCatalog.Task
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.TextColor
import net.minecraft.network.chat.HoverEvent
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Daily task tracker for all of SkyBlock: which dailies are done, when cooldown tasks are ready again, and ready
 * reminders. Tasks start disabled; the user enables the ones they do. Completion is account data, the task selection
 * and timers are shared settings.
 */
object DailiesFeature {
	private val logger = LoggerFactory.getLogger("XclipsenDailies")
	private val saveExecutor = ThreadPoolExecutor(
		1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
		{ runnable -> Thread(runnable, "xclipsen-dailies-save").apply { isDaemon = true } },
		ThreadPoolExecutor.AbortPolicy(),
	)

	private const val CHECK_INTERVAL_TICKS = 20
	private const val SAVE_INTERVAL_TICKS = 40
	/** A task that became ready while you were offline or in a lobby is not announced later than this. */
	private const val REMINDER_GRACE_MS = 2 * 60_000L
	private const val STARLYN_DEDUPE_MS = 60_000L
	private const val MAX_MESSAGE_LENGTH = 200
	private const val MAX_REMINDER_NAMES = 4
	private const val MINUTE_MS = 60_000L
	private const val REMINDER_TITLE_STAY_TICKS = 50
	/** Countdowns that agree with the stored timer within this margin do not rewrite the progress file. */
	private const val HOLOGRAM_TOLERANCE_MS = 5_000L
	private const val HONEYHIVE_LOOT_MESSAGE = "You stick your hand into the honeyhive and feel around..."
	private const val LOOT_COUNTDOWN_WAIT_MS = 10_000L
	/** A Pest Traps timer that ran out this recently only was a little short; the traps are about to fill. */
	private const val PEST_TRAP_OVERDUE_MS = 10 * MINUTE_MS
	private const val PEST_TRAP_RECHECK_MS = MINUTE_MS
	private val pestTrapReleasePattern = Regex("""^You released all Pests from Trap #\d{1,2}!$""")
	private val honeyTreeLatherPattern = Regex("""^You lathered the .{1,40} with .{0,40}Honeycomb!.{0,80}$""")
	const val OPEN_COMMAND = "/xclipsen dailies"

	private val starlynResultPattern = Regex("""^\[NPC] (?:Agatha|Miria): .*You earned a total of [\d,]+ points!.*$""")
	private val factionCompletePattern = Regex("""You completed your .+ quest! Visit the Town Board to claim the rewards""", RegexOption.IGNORE_CASE)
	private val fetchurCompletePattern = Regex("""(thanks thats probably what i needed|come back another time|see you tomorrow|already gave you)""", RegexOption.IGNORE_CASE)
	private val ubikWaitPattern = Regex("""^SPLIT! You need to wait (.{1,24}) before you can play again\.?$""")
	private val commissionCompletePattern = Regex("""^.{3,64}? Commission Complete!.*$""")

	/** Bumped on every change that affects what the screens and the HUD show. */
	var revision = 0L
		private set

	private var ticks = 0
	private var progressDirty = false
	private var settingsDirty = false
	private var lastStarlynResultAt = 0L
	private var lastEvent = "none"
	private val notified = HashMap<String, Long>()
	/** Position key of the hive or tree whose countdown set each bundled task's timer this session. */
	private val longestSpot = HashMap<String, String>()
	private var honeyhiveLootAt = 0L
	/** End of the contest the last "lather now" note was for; reminder keys in [notified] expire within a contest. */
	private var honeyAdviceContestEnd = 0L
	/** When the Pest Traps timer first ran out while the tab widget still showed traps filling; 0 while it is on time. */
	private var pestTrapOverdueSince = 0L
	/** The widget showed the traps as due since the last release, so "not full" afterwards means they were emptied or rebaited. */
	private var pestTrapsSeenDue = false

	private var cachedTasksKey: List<DailyCustomTask>? = null
	private var cachedTasksSize = -1
	private var cachedTasksRevision = -1L
	private var cachedTasks: List<Task> = emptyList()
	private var cachedTasksById: Map<String, Task> = emptyMap()

	@Volatile
	private var hudLines: List<HudLine> = emptyList()
	private var hudOpenCount = 0

	data class HudLine(val text: String, val color: Int, val value: String = "", val valueColor: Int = color)

	private fun config(): BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()

	fun isEnabled(config: BridgeConfig): Boolean = config.dailiesModuleEnabled

	// ── Catalog ──────────────────────────────────────────────────────────────

	/** Built-in tasks followed by the user's custom tasks, cached until the custom list or [revision] changes. */
	fun allTasks(): List<Task> {
		val config = config() ?: return DailiesCatalog.builtIns
		val customs = config.dailiesCustomTasks
		if (customs !== cachedTasksKey || customs.size != cachedTasksSize || cachedTasksRevision != revision) {
			cachedTasks = DailiesCatalog.builtIns + customs.map(DailiesCatalog::customDefinition)
			cachedTasksById = cachedTasks.associateBy(Task::id)
			cachedTasksKey = customs
			cachedTasksSize = customs.size
			cachedTasksRevision = revision
		}
		return cachedTasks
	}

	fun task(id: String): Task? {
		allTasks()
		return cachedTasksById[id]
	}

	fun selectedTasks(): List<Task> {
		val selected = config()?.dailiesSelectedTasks?.toHashSet() ?: return emptyList()
		return allTasks().filter { it.id in selected }
	}

	fun isSelected(id: String): Boolean = config()?.dailiesSelectedTasks?.contains(id) == true

	fun setSelected(id: String, selected: Boolean) {
		val config = config() ?: return
		if (task(id) == null) return
		val list = config.dailiesSelectedTasks
		val changed = if (selected) !list.contains(id) && list.add(id) else list.remove(id)
		if (changed) settingsChanged()
	}

	fun setSelected(ids: Collection<String>, selected: Boolean) {
		val config = config() ?: return
		val list = config.dailiesSelectedTasks
		var changed = false
		for (id in ids) {
			if (task(id) == null) continue
			changed = if (selected) (!list.contains(id) && list.add(id)) || changed else list.remove(id) || changed
		}
		if (changed) settingsChanged()
	}

	fun cooldownMs(task: Task): Long {
		if (!task.reset.isCooldown) return 0L
		val override = config()?.dailiesCooldownOverrides?.get(task.id)
		return override?.let { it.toLong() * MINUTE_MS } ?: task.defaultCooldownMs
	}

	/** Stores a cooldown in whole minutes; the task's default removes the override. */
	fun setCooldown(task: Task, durationMs: Long?) {
		val config = config() ?: return
		if (!task.reset.isCooldown) return
		val minutes = durationMs?.let { ((it + MINUTE_MS / 2) / MINUTE_MS).toInt().coerceIn(DailiesCatalog.MIN_COOLDOWN_MINUTES, DailiesCatalog.MAX_COOLDOWN_MINUTES) }
		val overrides = config.dailiesCooldownOverrides
		val changed = if (minutes == null || minutes.toLong() * MINUTE_MS == task.defaultCooldownMs) {
			overrides.remove(task.id) != null
		} else {
			overrides.put(task.id, minutes) != minutes
		}
		if (changed) settingsChanged()
	}

	fun reminderEnabled(id: String): Boolean = config()?.dailiesMutedReminders?.contains(id) != true

	fun setReminderEnabled(id: String, enabled: Boolean) {
		val config = config() ?: return
		val muted = config.dailiesMutedReminders
		val changed = if (enabled) muted.remove(id) else !muted.contains(id) && muted.add(id)
		if (changed) settingsChanged()
	}

	// ── Custom tasks ─────────────────────────────────────────────────────────

	fun customTask(id: String): DailyCustomTask? = config()?.dailiesCustomTasks?.firstOrNull { it.id == id }

	/** Creates an enabled custom task, or returns null when the name is empty or the limit is reached. */
	fun createCustom(name: String): DailyCustomTask? {
		val config = config() ?: return null
		val cleanName = DailiesCatalog.sanitizeName(name)
		if (cleanName.isBlank() || config.dailiesCustomTasks.size >= DailiesCatalog.MAX_CUSTOM_TASKS) return null
		val custom = DailyCustomTask().also {
			it.id = DailiesCatalog.CUSTOM_PREFIX + UUID.randomUUID().toString().replace("-", "").take(16)
			it.name = cleanName
			it.group = DailiesCatalog.Group.CUSTOM.name
			it.reset = Reset.DAILY_UTC.name
			it.cooldownMinutes = 24 * 60
			it.icon = DailiesCatalog.CustomIcon.PAPER.name
		}
		config.dailiesCustomTasks.add(custom)
		config.dailiesSelectedTasks.add(custom.id)
		settingsChanged()
		return custom
	}

	/** Replaces the stored custom task with the same id; the cooldown field is the custom task's own default. */
	fun saveCustom(updated: DailyCustomTask) {
		val config = config() ?: return
		val index = config.dailiesCustomTasks.indexOfFirst { it.id == updated.id }
		if (index < 0) return
		val clean = updated.copy().also {
			it.name = DailiesCatalog.sanitizeName(it.name).ifBlank { config.dailiesCustomTasks[index].name }
			it.group = DailiesCatalog.enumOrDefault(it.group, DailiesCatalog.Group.CUSTOM).name
			it.reset = DailiesCatalog.enumOrDefault(it.reset, Reset.DAILY_UTC).name
			it.cooldownMinutes = it.cooldownMinutes.coerceIn(DailiesCatalog.MIN_COOLDOWN_MINUTES, DailiesCatalog.MAX_COOLDOWN_MINUTES)
			it.icon = DailiesCatalog.enumOrDefault(it.icon, DailiesCatalog.CustomIcon.PAPER).name
		}
		val previousReset = config.dailiesCustomTasks[index].reset
		config.dailiesCustomTasks[index] = clean
		config.dailiesCooldownOverrides.remove(clean.id)
		if (previousReset != clean.reset && config.dailiesProgress.remove(clean.id) != null) progressChanged()
		settingsChanged()
	}

	fun deleteCustom(id: String) {
		val config = config() ?: return
		if (!id.startsWith(DailiesCatalog.CUSTOM_PREFIX)) return
		if (!config.dailiesCustomTasks.removeIf { it.id == id }) return
		config.dailiesSelectedTasks.remove(id)
		config.dailiesMutedReminders.remove(id)
		config.dailiesCooldownOverrides.remove(id)
		if (config.dailiesProgress.remove(id) != null) progressChanged()
		settingsChanged()
	}

	// ── Completion ───────────────────────────────────────────────────────────

	fun progress(id: String): DailyProgress? = config()?.dailiesProgress?.get(id)

	/** When a completed task is available again: the cooldown end, or the reset after the completion. */
	fun readyAgainAt(task: Task, state: DailyProgress): Long =
		if (task.reset.isCooldown) state.completedAtMs + cooldownMs(task) else DailiesCatalog.nextResetAt(task.reset, state.completedAtMs)

	fun setHoneyGoal(bracket: DailiesHoneyTrees.Bracket) {
		val config = config() ?: return
		if (bracket == DailiesHoneyTrees.Bracket.NONE || config.dailiesHoneyGoal == bracket.name) return
		config.dailiesHoneyGoal = bracket.name
		settingsChanged()
	}

	fun isComplete(task: Task, now: Long = System.currentTimeMillis()): Boolean {
		val state = progress(task.id) ?: return false
		return state.progress >= task.target && now < readyAgainAt(task, state)
	}

	/** Progress counted in the current period; a finished period or an expired cooldown counts as zero. */
	fun currentProgress(task: Task, now: Long = System.currentTimeMillis()): Int {
		val state = progress(task.id) ?: return 0
		val current = if (task.reset.isCooldown) {
			state.progress < task.target || now < readyAgainAt(task, state)
		} else {
			state.periodKey == DailiesCatalog.periodKey(task.reset, now)
		}
		return if (current) state.progress.coerceAtMost(task.target) else 0
	}

	/** Milliseconds until a completed task is open again, or null while it is open. */
	fun remainingMs(task: Task, now: Long = System.currentTimeMillis()): Long? {
		val state = progress(task.id) ?: return null
		if (state.progress < task.target) return null
		val readyAt = readyAgainAt(task, state)
		return (readyAt - now).takeIf { it > 0L }
	}

	fun toggleComplete(task: Task, now: Long = System.currentTimeMillis()) {
		if (isComplete(task, now)) clearProgress(task) else setProgress(task, task.target, automatic = false, now = now)
	}

	fun clearProgress(task: Task) {
		val config = config() ?: return
		if (config.dailiesProgress.remove(task.id) != null) progressChanged()
	}

	fun setProgress(task: Task, value: Int, automatic: Boolean = false, now: Long = System.currentTimeMillis()) {
		val config = config() ?: return
		val clamped = value.coerceIn(0, task.target)
		if (clamped == 0) {
			clearProgress(task)
			return
		}
		config.dailiesProgress[task.id] = DailyProgress().also {
			it.completedAtMs = now
			it.periodKey = DailiesCatalog.periodKey(task.reset, now)
			it.progress = clamped
			it.automatic = automatic
		}
		progressChanged()
	}

	/** Cooldown tasks only: marks the task done so that it is ready again in [remainingMs]. */
	fun setRemaining(task: Task, remainingMs: Long, now: Long = System.currentTimeMillis()) {
		if (!task.reset.isCooldown) return
		// Not clamped to the cooldown: Hypixel's countdown wins when it is longer than the configured cooldown.
		val cooldown = cooldownMs(task)
		val remaining = remainingMs.coerceIn(0L, DailiesCatalog.MAX_COOLDOWN_MINUTES * MINUTE_MS)
		if (remaining == 0L) {
			clearProgress(task)
			return
		}
		setProgress(task, task.target, automatic = false, now = now + remaining - cooldown)
	}

	private fun increment(id: String, now: Long) {
		val task = task(id) ?: return
		if (isComplete(task, now)) return
		setProgress(task, currentProgress(task, now) + 1, automatic = true, now = now)
		lastEvent = "detected:$id"
	}

	private fun complete(id: String, now: Long) {
		val task = task(id) ?: return
		if (isComplete(task, now)) return
		setProgress(task, task.target, automatic = true, now = now)
		lastEvent = "detected:$id"
	}

	// ── Lifecycle ────────────────────────────────────────────────────────────

	fun onTick(client: Minecraft) {
		val config = config() ?: return
		ticks++
		if (ticks % SAVE_INTERVAL_TICKS == 0) {
			saveProgress()
			// Settings changed outside the dailies screens (a learned attract time) are written once no screen is open.
			if (settingsDirty && client.gui.screen() == null) flushSettings()
		}
		if (!config.dailiesModuleEnabled) {
			if (hudLines.isNotEmpty()) hudLines = emptyList()
			return
		}
		if (ticks % CHECK_INTERVAL_TICKS != 0) return
		val now = System.currentTimeMillis()
		if (LocationTracker.isOnHypixelSkyBlock && client.player != null) {
			readHoneyHolograms(client, now)
			syncPestTraps(client, now)
			checkReminders(client, config, now)
			checkHoneyTreeAdvice(client, config, now)
		}
		rebuildHud(config, now)
	}

	fun onIncomingGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val config = config() ?: return
		if (!config.dailiesModuleEnabled || !LocationTracker.isOnHypixelSkyBlock) return
		val text = plainText(message.string).take(MAX_MESSAGE_LENGTH)
		if (honeyTreeLatherPattern.matches(text)) {
			Minecraft.getInstance().execute { DailiesHoneyTrees.onLathered(System.currentTimeMillis()) }
			return
		}
		val id = when {
			text == "You claimed the Superpairs rewards!" -> DailiesCatalog.EXPERIMENT
			commissionCompletePattern.matches(text) -> DailiesCatalog.COMMISSIONS
			text == "Puzzler gave you 2,500 Mithril Powder for solving the puzzle!" -> DailiesCatalog.PUZZLER
			starlynResultPattern.matches(text) -> DailiesCatalog.STARLYN
			text.startsWith("TREE GIFT") -> DailiesCatalog.TREE_GIFTS
			factionCompletePattern.containsMatchIn(text) -> DailiesCatalog.FACTION_MISSIONS
			text == "Find a way to reach the top of the stomach!" -> DailiesCatalog.MATRIARCH
			text.startsWith("[NPC] Fetchur:") && fetchurCompletePattern.containsMatchIn(text) -> DailiesCatalog.FETCHUR
			text == HONEYHIVE_LOOT_MESSAGE -> DailiesCatalog.HONEYHIVES
			pestTrapReleasePattern.matches(text) -> DailiesCatalog.PEST_TRAPS
			else -> {
				val wait = ubikWaitPattern.matchEntire(text)?.groupValues?.get(1)?.let(DurationText::parse) ?: return
				Minecraft.getInstance().execute { syncRemaining(DailiesCatalog.UBIK, wait) }
				return
			}
		}
		Minecraft.getInstance().execute {
			val now = System.currentTimeMillis()
			when (id) {
				DailiesCatalog.COMMISSIONS -> {
					increment(DailiesCatalog.COMMISSIONS, now)
					currentGrindTask()?.let { complete(it, now) }
				}
				DailiesCatalog.STARLYN -> if (now - lastStarlynResultAt >= STARLYN_DEDUPE_MS) {
					lastStarlynResultAt = now
					increment(id, now)
				}
				DailiesCatalog.TREE_GIFTS, DailiesCatalog.FACTION_MISSIONS -> increment(id, now)
				// The looted hive shows its "Refill in" countdown right away; the loot only matters if it does not.
				DailiesCatalog.HONEYHIVES -> honeyhiveLootAt = now
				DailiesCatalog.PEST_TRAPS -> task(id)?.let {
					DailiesPestTraps.onRelease(now)
					pestTrapOverdueSince = 0L
					pestTrapsSeenDue = false
					setRemaining(it, cooldownMs(it), now)
				}
				else -> complete(id, now)
			}
		}
	}

	/**
	 * Reads Hypixel's own countdowns on Galatea and Torrhus Canyon through [DailiesHoneyTrees]: the Honeyhive
	 * "Refill in" countdowns of every hive location and the Honey Tree "Critter in" countdowns. Both tasks follow
	 * the longest timer, so one trip covers every hive and every critter.
	 */
	private fun readHoneyHolograms(client: Minecraft, now: Long) {
		if (!LocationTracker.isOnGalatea) return
		val trees = isSelected(DailiesCatalog.HONEY_TREES)
		val hives = isSelected(DailiesCatalog.HONEYHIVES)
		if (!trees && !hives) return
		DailiesHoneyTrees.update(client, now, trees, hives)
		if (trees) {
			// The countdown right after lathering is the pot's attract time (12m with the Beekeeper buff, 15m Jumbo);
			// setCooldown rounds it to the nearest minute. A pot slower than a contest (30m Family, 60m Fun-Sized) can
			// never land a critter in the running one, so it would only switch the advice off: set those by hand.
			DailiesHoneyTrees.takeLearnedAttractMs()?.let { learned ->
				val task = task(DailiesCatalog.HONEY_TREES)
				if (task != null && learned in MINUTE_MS..20 * MINUTE_MS && kotlin.math.abs(learned - cooldownMs(task)) > MINUTE_MS / 2) {
					setCooldown(task, learned)
					lastEvent = "learned-attract:${DurationText.formatMinutes(learned)}"
				}
			}
			syncLongest(DailiesCatalog.HONEY_TREES, DailiesHoneyTrees.treeReadyTimes(), now)
		}
		if (hives) {
			syncLongest(DailiesCatalog.HONEYHIVES, DailiesHoneyTrees.hiveReadyTimes(), now)
			// A loot without a visible countdown (hologram out of range) falls back to the full cooldown.
			if (honeyhiveLootAt > 0L && now - honeyhiveLootAt > LOOT_COUNTDOWN_WAIT_MS) {
				honeyhiveLootAt = 0L
				task(DailiesCatalog.HONEYHIVES)?.let { task ->
					if ((remainingMs(task, now) ?: 0L) < cooldownMs(task) - LOOT_COUNTDOWN_WAIT_MS * 2) setRemaining(task, cooldownMs(task), now)
				}
			}
		}
	}

	/**
	 * On the own Garden the Pest Traps tab widget is the truth: traps that are all full (or out of bait) make the task
	 * ready at once, and traps that are still filling keep it on cooldown when the timer ran out too early.
	 */
	private fun syncPestTraps(client: Minecraft, now: Long) {
		if (!isSelected(DailiesCatalog.PEST_TRAPS)) return
		val reading = DailiesPestTraps.update(client, now) ?: return
		val task = task(DailiesCatalog.PEST_TRAPS) ?: return
		val remaining = remainingMs(task, now)
		if (reading.needsVisit) {
			pestTrapOverdueSince = 0L
			pestTrapsSeenDue = true
			if (remaining == null) return
			// Completed exactly one cooldown ago: open, and the ready reminder fires like for an expired timer.
			setProgress(task, task.target, automatic = true, now = now - cooldownMs(task))
			lastEvent = "traps-full"
			return
		}
		if (remaining != null) return
		val readyAt = progress(task.id)?.takeIf { it.progress >= task.target }?.let { readyAgainAt(task, it) }
		val overdueSince = pestTrapOverdueSince.takeIf { it > 0L } ?: readyAt
		if (!pestTrapsSeenDue && overdueSince != null && now - overdueSince <= PEST_TRAP_OVERDUE_MS) {
			pestTrapOverdueSince = overdueSince
			setRemaining(task, PEST_TRAP_RECHECK_MS, now)
			lastEvent = "traps-filling"
		} else {
			// Emptied or rebaited without a release message (or never tracked): full a whole cooldown from now at the latest.
			pestTrapOverdueSince = 0L
			pestTrapsSeenDue = false
			setRemaining(task, cooldownMs(task), now)
			lastEvent = "traps-not-full"
		}
	}

	/**
	 * Sets a bundled task to its longest countdown. A longer one always wins; a shorter one only replaces the timer
	 * when the spot that set it was seen again this session (it refilled early), so visiting a second Honeyhive
	 * location with fresher hives never shortens the trip.
	 */
	private fun syncLongest(id: String, readyTimes: Map<String, Long>, now: Long) {
		val task = task(id) ?: return
		if (!task.reset.isCooldown || readyTimes.isEmpty()) return
		val (longestKey, longestAt) = readyTimes.maxBy { it.value }
		val target = (longestAt - now).coerceAtLeast(0L)
		val current = remainingMs(task, now) ?: 0L
		val defining = longestSpot[id]
		when {
			target > current + HOLOGRAM_TOLERANCE_MS -> {
				setRemaining(task, target, now)
				longestSpot[id] = longestKey
				if (id == DailiesCatalog.HONEYHIVES) honeyhiveLootAt = 0L
				lastEvent = "countdown:$id"
			}
			target < current - HOLOGRAM_TOLERANCE_MS && defining != null && defining in readyTimes -> {
				setRemaining(task, target, now)
				longestSpot[id] = longestKey
				lastEvent = "countdown-shorter:$id"
			}
			kotlin.math.abs(target - current) <= HOLOGRAM_TOLERANCE_MS && target > 0L -> longestSpot[id] = longestKey
		}
	}

	fun honeyTreeAttractMs(): Long = task(DailiesCatalog.HONEY_TREES)?.let(::cooldownMs) ?: 15 * MINUTE_MS

	/** One chat note and title per contest once lathering lands a critter in it and the goal is still open. */
	private fun checkHoneyTreeAdvice(client: Minecraft, config: BridgeConfig, now: Long) {
		if (!config.dailiesReminderEnabled || !isSelected(DailiesCatalog.HONEY_TREES) || !reminderEnabled(DailiesCatalog.HONEY_TREES)) return
		if (!LocationTracker.isOnGalatea) return
		val attract = honeyTreeAttractMs()
		if (DailiesHoneyTrees.advice(config, attract, now) != DailiesHoneyTrees.Advice.LATHER_NOW) return
		val contest = DailiesHoneyTrees.activeContest(now) ?: return
		// The estimated and the read end of one contest differ by seconds; two contests differ by a whole period.
		if (kotlin.math.abs(contest.endsAt - honeyAdviceContestEnd) < 10 * MINUTE_MS) return
		honeyAdviceContestEnd = contest.endsAt
		val left = DurationText.format(DailiesHoneyTrees.latherDeadlineMs(attract, now) ?: 0L)
		val goal = DailiesHoneyTrees.goal(config)
		val message = Component.literal("[Xclipsen] ").withStyle(ChatFormatting.DARK_AQUA)
			.append(Component.literal("Lather your Honey Trees now: ").withStyle(ChatFormatting.GRAY))
			.append(Component.literal("$left left").withStyle(ChatFormatting.GREEN))
			.append(Component.literal(" for critters in ${contest.host}'s contest (goal ${goal.label}").withStyle(ChatFormatting.GRAY))
			.append(Component.literal(if (contest.nextNeed > 0) ", next bracket needs +${contest.nextNeed})" else ")").withStyle(ChatFormatting.GRAY))
		client.player?.sendSystemMessage(message)
		if (config.dailiesReminderTitleEnabled) {
			client.gui.hud.setTimes(5, REMINDER_TITLE_STAY_TICKS, 10)
			client.gui.hud.setSubtitle(Component.literal("$left left in ${contest.host}'s contest").withStyle(ChatFormatting.WHITE))
			client.gui.hud.setTitle(Component.literal("LATHER HONEY TREES").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
		}
		SoundCatalog.playMaster(config.dailiesReminderSoundId, config.dailiesReminderSoundPitch, config.dailiesReminderSoundVolume)
		lastEvent = "honey-advice"
	}

	/** Sets a cooldown task's remaining time from a countdown Hypixel shows, unless it already matches. */
	private fun syncRemaining(id: String, remainingMs: Long, now: Long = System.currentTimeMillis()) {
		val task = task(id) ?: return
		if (!task.reset.isCooldown) return
		val current = remainingMs(task, now) ?: 0L
		if (kotlin.math.abs(current - remainingMs) <= HOLOGRAM_TOLERANCE_MS) return
		setRemaining(task, remainingMs, now)
		lastEvent = "countdown:$id"
	}

	fun onConfigChanged() {
		revision++
	}

	fun onWorldChange() {
		saveProgress()
		DailiesHoneyTrees.onWorldChange()
		DailiesPestTraps.onWorldChange()
		lastStarlynResultAt = 0L
	}

	fun shutdown() {
		flushSettings()
		saveProgress()
		saveExecutor.shutdown()
	}

	/**
	 * Screens that save a config copy taken earlier call this first: the dailies screens, chat detection and
	 * countdowns change these fields on the live config in the meantime.
	 */
	fun adoptLiveState(target: BridgeConfig) {
		val live = config() ?: return
		if (live === target) return
		target.dailiesSelectedTasks = live.dailiesSelectedTasks.toMutableList()
		target.dailiesMutedReminders = live.dailiesMutedReminders.toMutableList()
		target.dailiesCooldownOverrides = live.dailiesCooldownOverrides.toMutableMap()
		target.dailiesHoneyGoal = live.dailiesHoneyGoal
		target.dailiesCustomTasks = live.dailiesCustomTasks.map { it.copy() }.toMutableList()
		target.dailiesProgress = live.dailiesProgress.mapValues { it.value.copy() }.toMutableMap()
	}

	/** Called by the dailies screens when they close; writes the shared selection and timers once. */
	fun flushSettings() {
		if (!settingsDirty) return
		val bridge = XclipsenIrcBridgeClient.instance ?: return
		try {
			bridge.saveCurrentConfig()
			settingsDirty = false
			progressDirty = false
		} catch (exception: IOException) {
			logger.error("Failed to save daily task settings", exception)
		}
	}

	fun openScreen(client: Minecraft, parent: Screen?): String? {
		val config = config() ?: return "Xclipsen is not ready yet."
		openBlockedReason(config)?.let { return it }
		val bridge = XclipsenIrcBridgeClient.instance ?: return "Xclipsen is not ready yet."
		client.gui.setScreen(DailiesScreen(parent, bridge))
		return null
	}

	/** Why the Dailies cannot open now, or null. */
	internal fun openBlockedReason(config: BridgeConfig): String? = when {
		!config.dailiesModuleEnabled -> "Enable the Dailies module in SkyBlock first."
		Minecraft.getInstance().player == null -> "Join a world before opening the Dailies."
		else -> null
	}

	/** An undo put settings or progress back in the config. */
	internal fun onRestored() {
		settingsChanged()
		progressChanged()
	}

	private fun settingsChanged() {
		settingsDirty = true
		revision++
	}

	private fun progressChanged() {
		progressDirty = true
		revision++
	}

	private fun saveProgress() {
		if (!progressDirty) return
		val bridge = XclipsenIrcBridgeClient.instance ?: return
		val profileId = bridge.activePlayerProfileId() ?: return
		val config = bridge.config()
		val snapshot = config.dailiesProgress.mapValues { it.value.copy() }
		try {
			saveExecutor.execute {
				try {
					bridge.persistDailiesProgress(profileId, snapshot)
				} catch (exception: Exception) {
					logger.error("Failed to save daily task progress", exception)
					Minecraft.getInstance().execute {
						if (bridge.activePlayerProfileId() == profileId && bridge.config() === config) progressDirty = true
					}
				}
			}
			progressDirty = false
		} catch (_: RejectedExecutionException) {
			// Keep the dirty flag and retry on a later tick rather than growing a work queue.
		}
	}

	// ── Reminders ────────────────────────────────────────────────────────────

	private fun checkReminders(client: Minecraft, config: BridgeConfig, now: Long) {
		notified.entries.removeIf { now - it.value > REMINDER_GRACE_MS * 2 }
		if (!config.dailiesReminderEnabled) return
		val muted = config.dailiesMutedReminders.toHashSet()
		val ready = selectedTasks().filter { task ->
			if (task.id in muted) return@filter false
			val state = config.dailiesProgress[task.id] ?: return@filter false
			if (state.progress < task.target) return@filter false
			val readyAt = readyAgainAt(task, state)
			if (readyAt > now || now - readyAt > REMINDER_GRACE_MS) return@filter false
			notified.putIfAbsent("${task.id}@$readyAt", now) == null
		}
		if (ready.isEmpty()) return
		lastEvent = "reminder:${ready.size}"
		val names = ready.take(MAX_REMINDER_NAMES).joinToString(", ") { it.name } +
			if (ready.size > MAX_REMINDER_NAMES) " +${ready.size - MAX_REMINDER_NAMES} more" else ""
		val message = Component.literal("[Xclipsen] ").withStyle(ChatFormatting.DARK_AQUA)
			.append(Component.literal(if (ready.size == 1) "Daily ready: " else "${ready.size} dailies ready: ").withStyle(ChatFormatting.GRAY))
			.append(Component.literal(names).withStyle(ChatFormatting.AQUA))
			.append(Component.literal(" [Open]").withStyle { style ->
				style.withColor(ChatFormatting.YELLOW)
					.withClickEvent(ClickEvent.RunCommand(OPEN_COMMAND))
					.withHoverEvent(HoverEvent.ShowText(Component.literal("Open the Dailies overview")))
			})
		client.player?.sendSystemMessage(message)
		if (config.dailiesReminderTitleEnabled) {
			client.gui.hud.setTimes(5, REMINDER_TITLE_STAY_TICKS, 10)
			client.gui.hud.setSubtitle(Component.literal(names).withStyle(ChatFormatting.WHITE))
			client.gui.hud.setTitle(Component.literal(if (ready.size == 1) "DAILY READY" else "DAILIES READY").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
		}
		SoundCatalog.playMaster(config.dailiesReminderSoundId, config.dailiesReminderSoundPitch, config.dailiesReminderSoundVolume)
	}

	// ── HUD ──────────────────────────────────────────────────────────────────

	fun isHudVisible(config: BridgeConfig): Boolean =
		config.dailiesModuleEnabled && config.dailiesHudEnabled && LocationTracker.isOnHypixelSkyBlock &&
			hudLines.isNotEmpty() && !(config.dailiesHudHideWhenDone && hudOpenCount == 0)

	fun hudLines(example: Boolean): List<HudLine> = if (example) EXAMPLE_HUD else hudLines

	private fun rebuildHud(config: BridgeConfig, now: Long) {
		if (!config.dailiesHudEnabled) {
			hudLines = emptyList()
			return
		}
		val selected = selectedTasks()
		if (selected.isEmpty()) {
			hudLines = emptyList()
			hudOpenCount = 0
			return
		}
		// Honey Trees only matter while a contest can still use a critter, so they get their own line below.
		val open = selected.filterNot { it.id == DailiesCatalog.HONEY_TREES || isComplete(it, now) }
		val honey = if (selected.any { it.id == DailiesCatalog.HONEY_TREES } && LocationTracker.isOnGalatea) {
			DailiesHoneyTrees.hudValue(config, honeyTreeAttractMs(), now)
		} else {
			null
		}
		hudOpenCount = open.size + if (honey != null) 1 else 0
		val maxLines = config.dailiesHudMaxLines.coerceIn(DailiesCatalog.MIN_HUD_LINES, DailiesCatalog.MAX_HUD_LINES)
		val lines = ArrayList<HudLine>(maxLines + 1)
		lines += if (open.isEmpty()) {
			HudLine("Dailies: ", HUD_LABEL, "all done", HUD_READY)
		} else {
			HudLine("Dailies: ", HUD_LABEL, "${open.size} open", HUD_VALUE)
		}
		val body = ArrayList<HudLine>()
		if (honey != null) body += HudLine(" Honey Trees: ", HUD_TEXT, honey.first, ClientColor.argb(TextColor.fromLegacyFormat(honey.second)?.value ?: 0x55FFFF, 255))
		open.sortedWith(compareBy<Task> { it.group.ordinal }.thenBy { it.name }).forEach { task ->
			val count = if (task.target > 1) " ${currentProgress(task, now)}/${task.target}" else ""
			body += HudLine(" ${task.name}", HUD_TEXT, count, HUD_MUTED)
		}
		if (config.dailiesHudShowTimers) {
			val timers = selected.asSequence()
				.filter { it.reset.isCooldown && it.id != DailiesCatalog.HONEY_TREES }
				.mapNotNull { task -> remainingMs(task, now)?.let { task.name to it } }
				.toMutableList()
			// Without advice to show, Honey Trees still tell when the next bundled trip is due.
			if (honey == null && selected.any { it.id == DailiesCatalog.HONEY_TREES }) {
				DailiesHoneyTrees.nextTrip(config, now)?.let { timers += "Honey Trees trip" to (it.at - now).coerceAtLeast(0L) }
			}
			timers.sortBy { it.second }
			timers.forEach { (name, remaining) ->
				body += if (remaining <= 0L) HudLine(" $name ", HUD_MUTED, "now", HUD_READY) else HudLine(" $name ", HUD_MUTED, DurationText.format(remaining), HUD_VALUE)
			}
		}
		if (body.size > maxLines) {
			lines += body.take(maxLines - 1)
			lines += HudLine(" +${body.size - maxLines + 1} more", HUD_MUTED)
		} else {
			lines += body
		}
		hudLines = lines
	}

	private val HUD_LABEL = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.YELLOW)?.value ?: 0xFFFF55, 255)
	private val HUD_VALUE = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.AQUA)?.value ?: 0x55FFFF, 255)
	private val HUD_READY = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.GREEN)?.value ?: 0x55FF55, 255)
	private val HUD_TEXT = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.WHITE)?.value ?: 0xFFFFFF, 255)
	private val HUD_MUTED = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.GRAY)?.value ?: 0xAAAAAA, 255)

	private val EXAMPLE_HUD = listOf(
		HudLine("Dailies: ", HUD_LABEL, "3 open", HUD_VALUE),
		HudLine(" Mining Commissions", HUD_TEXT, " 2/4", HUD_MUTED),
		HudLine(" Fetchur", HUD_TEXT),
		HudLine(" Faction Daily Quests", HUD_TEXT, " 1/5", HUD_MUTED),
		HudLine(" Honey Trees: ", HUD_TEXT, "lather now (2m left)", HUD_READY),
		HudLine(" Greenhouse Growth ", HUD_MUTED, "41m", HUD_VALUE),
	)

	// ── Diagnostics ──────────────────────────────────────────────────────────

	fun statusLine(): String {
		val config = config() ?: return "enabled=false"
		val now = System.currentTimeMillis()
		val selected = selectedTasks()
		return "enabled=${config.dailiesModuleEnabled}, selected=${selected.size}, open=${selected.count { !isComplete(it, now) }}, " +
			"custom=${config.dailiesCustomTasks.size}, timers=${config.dailiesCooldownOverrides.size}, reminders=${config.dailiesReminderEnabled}, " +
			"muted=${config.dailiesMutedReminders.size}, hud=${config.dailiesHudEnabled}, island=${LocationTracker.currentIsland}, " +
			"grind=${currentGrindTask() ?: "none"}, ${DailiesHoneyTrees.statusLine(config, honeyTreeAttractMs())}, ${DailiesPestTraps.statusLine(now)}, progressDirty=$progressDirty, settingsDirty=$settingsDirty, lastEvent=$lastEvent"
	}

	private fun currentGrindTask(): String? = when {
		LocationTracker.currentIsland == IslandType.CRYSTAL_HOLLOWS -> DailiesCatalog.GRIND_CRYSTAL
		LocationTracker.currentIsland == IslandType.MINESHAFT -> DailiesCatalog.GRIND_GLACITE
		LocationTracker.currentIsland == IslandType.DWARVEN_MINES ->
			if (LocationTracker.currentZone.contains("Glacite", ignoreCase = true)) DailiesCatalog.GRIND_GLACITE else DailiesCatalog.GRIND_DWARVEN
		else -> null
	}

	private fun plainText(raw: String): String = ChatFormatting.stripFormatting(raw).orEmpty().filterNot(Char::isISOControl).trim()
}

/** Movable plain-text list of open dailies and running cooldowns. */
object DailiesHudElement : XclipsenHudElement(
	id = "dailies",
	displayName = "Dailies",
) {
	override fun isEnabled(config: BridgeConfig): Boolean = config.dailiesModuleEnabled && config.dailiesHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = DailiesFeature.isHudVisible(config)

	override fun defaultY(context: GuiGraphicsExtractor): Float = 120f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		var width = 0
		var y = 0
		for (line in DailiesFeature.hudLines(example)) {
			context.text(font, line.text, 0, y, line.color, true)
			val valueX = font.width(line.text)
			if (line.value.isNotEmpty()) context.text(font, line.value, valueX, y, line.valueColor, true)
			width = maxOf(width, valueX + font.width(line.value))
			y += font.lineHeight + 1
		}
		return width.toFloat() to (y - 1).coerceAtLeast(font.lineHeight).toFloat()
	}
}
