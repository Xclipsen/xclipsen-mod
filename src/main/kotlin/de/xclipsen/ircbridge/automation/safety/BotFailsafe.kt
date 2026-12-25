package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.SkyBlockItemIds
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import org.slf4j.Logger
import java.util.Locale
import java.util.UUID
import kotlin.math.sqrt

/**
 * Failsafes of a bot that need their own per-tick bookkeeping, one instance per bot, configured with [Options]:
 * an unexpected teleport (a position jump the bot's [ExpectedMove] or an [allowTeleports] window does not explain), a
 * camera turn forced by the server ([ServerRotations]), a held-slot change the bot did not make, the hotbar (the AOTV's
 * slot, the watched slots, the weapon's item check), low health, repeated damage the bot does not expect, death, an
 * island or server change, another player staying close, and chat lines ([onChat]: staff, the player's name, extra
 * words, [ChatTrigger]s). Every guard beyond the teleport guard is off unless the bot's [Options] switch it on.
 *
 * [check] (every tick while the bot runs) and [onChat] return a stop reason; the bot then stops through its own stop
 * path as a [BotStopCause.FAILSAFE] and decides its alert ([BotFailsafeAlert]). Observes only: nothing here sends,
 * cancels or changes packets, and nothing runs per frame. The last trigger of every guard (including the ones the bot
 * checks itself, see [record]) is kept for the bot's failsafe status command ([statusLine]).
 *
 * Traces go to [trace] (`FAILSAFE …` lines); every stop is also logged to [logger] as `<logName> failsafe <guard>: …`.
 * Client thread only. `docs/bot-safety.md` describes how a bot uses it.
 */
internal class BotFailsafe(
	/** How the stop log line names the bot: "Hideonleaf" logs "Hideonleaf failsafe teleport: …". */
	private val logName: String,
	private val logger: Logger,
	private val trace: AutomationDebug.Sink,
	/** The guards until [start] passes others (the status line shows them before the first run). */
	options: Options = Options(),
) {
	/** Damage the bot expects from its own fight; it never counts towards the foreign-damage guard. */
	interface ExpectedDamage {
		/** How traces and the stop reason name the bot's own damage dealer ("the Hideonleaf"). */
		val label: String

		/** At [start]: the bookkeeping of a new run. */
		fun reset(player: LocalPlayer) {}

		/** Every checked tick, before a new hit is judged (e.g. note a projectile close by). */
		fun observe(player: LocalPlayer, tick: Long) {}

		/** Whether the new hit [source] at [tick] belongs to the bot's own fight. */
		fun isExpected(player: LocalPlayer, source: DamageSource, tick: Long): Boolean

		companion object {
			/** A bot that expects no damage at all (a miner): every hit but a fall counts. */
			val NONE: ExpectedDamage = object : ExpectedDamage {
				override val label = ""

				override fun isExpected(player: LocalPlayer, source: DamageSource, tick: Long): Boolean = false
			}
		}
	}

	/**
	 * The bot's own moves: a position jump (and a server turn of the camera that comes with it) at a tick for which
	 * [isExpected] holds is the bot's doing, e.g. within 40 ticks after its own AOTV click.
	 */
	fun interface ExpectedMove {
		fun isExpected(tick: Long): Boolean

		/** For the trace of a teleport stop: the bot's last own move ("last bot AOTV click 12t ago"), or "". */
		fun describe(tick: Long): String = ""
	}

	/** A chat line that warns once per run, or stops the bot. */
	class ChatTrigger(
		/** Guard name in the status line and the trace ("inventory"). */
		val guard: String,
		/** Text a chat line contains (case-insensitive) to trigger. */
		val text: String,
		/** True stops the bot ([ChatResult.stops]); false only warns, once per run. */
		val stops: Boolean,
		/** The stop reason, or the warning the bot announces. */
		val message: String,
		/** How the status line names the guard ("inventory-full warning"). */
		val statusName: String,
		/** How the trace names the line that triggered it ("full-inventory message"). */
		val traceName: String,
	) {
		companion object {
			/** Hypixel's full-inventory notice ("Your inventory is full!"), warning or stopping with [message]. */
			fun inventoryFull(stops: Boolean, message: String): ChatTrigger = ChatTrigger(
				"inventory", INVENTORY_FULL_TEXT, stops, message,
				if (stops) "inventory-full stop" else "inventory-full warning", "full-inventory message",
			)

			private const val INVENTORY_FULL_TEXT = "inventory is full"
		}
	}

	/** What [onChat] found: a stop reason ([stops]) or a warning to announce. */
	class ChatResult(val stops: Boolean, val message: String)

	/** What a bot guards; read on every check. Pass it to [start]. Plain values: the bot maps its own settings onto them. */
	class Options(
		/** The AOTV must stay in the hotbar, in the slot it had at the start (the Hideonleaf bot needs it for every move). */
		val requireAotv: Boolean = false,
		/** Hotbar slots (0..8) whose item must not change during a run. */
		val watchedSlots: IntArray = IntArray(0),
		/** Whether a watched slot that was empty at the start is watched too: an item landing in it is then a change. */
		val watchEmptySlots: Boolean = true,
		/** The weapon's hotbar slot (0..8) for [weaponProblem], or -1. */
		val weaponSlot: Int = -1,
		/** Why the item in [weaponSlot] cannot serve, or null when it can; the reason reads after "hotbar slot N". */
		val weaponProblem: ((ItemStack) -> String?)? = null,
		/** Health share below which [LOW_HEALTH_TICKS] ticks in a row stop the bot; 0 switches the guard off. */
		val lowHealthFraction: Double = DEFAULT_LOW_HEALTH_FRACTION,
		/**
		 * The exact SkyBlock health share (from the action bar), negative while unknown; null or unknown reads the vanilla
		 * health bar, which Hypixel scales to the same share.
		 */
		val healthFraction: (() -> Double)? = null,
		/** The bot's own damage; null switches the foreign-damage guard off, [ExpectedDamage.NONE] counts every hit. */
		val damage: ExpectedDamage? = null,
		/** The bot's own teleports (AOTV clicks, warps); null: only [allowTeleports] windows explain a jump. */
		val expectedMove: ExpectedMove? = null,
		/**
		 * A camera turn of more than this many degrees (yaw plus pitch) that a server packet made ([ServerRotations])
		 * outside the bot's own moves stops the bot; 0 switches the guard off. [DEFAULT_FORCED_ROTATION_DEGREES] suits a bot.
		 */
		val forcedRotationDegrees: Float = 0.0f,
		/** A held-slot change the bot did not request through [AutomationInput.selectHotbar] stops the bot (scroll wheel, server). */
		val heldSlot: Boolean = false,
		/**
		 * With [heldSlot]: the player may change the held slot themselves (scroll wheel, hotbar keys); only a change the
		 * server forced ([ServerHeldSlots]) stops the bot.
		 */
		val playerSlotChanges: Boolean = false,
		/** Death stops the bot. */
		val stopOnDeath: Boolean = false,
		/** Leaving the island of the start for [OFF_ISLAND_GRACE_TICKS] stops the bot. */
		val stayOnIsland: Boolean = false,
		/** A server name other than the start's for [SERVER_MISMATCH_TICKS] stops the bot (see [adoptLocation] after own warps). */
		val stayOnServer: Boolean = false,
		/** A world change outside an [allowTeleports] window stops the bot ([onWorldChange]). */
		val stopOnWorldChange: Boolean = false,
		/** Another real player within this many blocks for [nearbyPlayerMs] stops the bot; 0 switches the guard off. */
		val nearbyPlayerRadius: Double = 0.0,
		val nearbyPlayerMs: Long = DEFAULT_NEARBY_PLAYER_MS,
		/** A chat line of Hypixel staff, or a moderation message of the server, stops the bot ([BotChat.staffReason]). */
		val chatStaff: Boolean = false,
		/** Another player's chat line with the player's name, or a private message, stops the bot ([BotChat.mentionReason]). */
		val chatNameMention: Boolean = false,
		/** Another player's chat line with one of these words stops the bot ([BotChat.wordReason]); empty: off. */
		val chatWords: List<String> = emptyList(),
		val chatTriggers: List<ChatTrigger> = emptyList(),
	)

	var options = options
		private set

	// Unexpected teleport.
	private var lastX = Double.NaN
	private var lastY = Double.NaN
	private var lastZ = Double.NaN
	/** Position jumps (and forced turns and server changes) up to this tick are the bot's own moves ([allowTeleports]). */
	private var allowedUntilTick = Long.MIN_VALUE / 2

	// Forced rotation: the newest server turn already judged.
	private var seenRotationSeq = 0L

	// Held slot.
	private var lastHeldSlot = -1

	// Hotbar layout snapshot from the start.
	private var aotvSlot = -1
	/** Item ids of [Options.watchedSlots] at the start ("" for an empty slot). */
	private var slotItems = emptyArray<String>()
	private var hotbarCheckCountdown = 0

	// Health and damage.
	private var lowHealthTicks = 0
	private var lastDamage: DamageSource? = null
	private val foreignHits = ArrayDeque<Long>()

	// Island and server.
	private var expectedIsland = IslandType.NONE
	private var offIslandTicks = 0
	private var expectedServer = ""
	private var serverMismatchTicks = 0

	// Other players nearby.
	private val nearbyTimer = NearbyPlayerTimer()
	private val nearbyKeys = arrayOfNulls<Any>(NearbyPlayerTimer.MAX_TRACKED)
	private val nearbyNames = arrayOfNulls<String>(NearbyPlayerTimer.MAX_TRACKED)
	private var nearbyCountdown = 0

	// Chat.
	private var ownName = ""
	private var chatWords = BotChat.normalizeWords(options.chatWords)
	/** Chat triggers that fired in this run. */
	private var chatFired = BooleanArray(options.chatTriggers.size)

	// Diagnostics.
	private var lastTrigger = "none"
	private var lastTriggerMs = 0L
	private var triggers = 0

	/** Takes [options], snapshots the hotbar layout and location and clears all counters; call on start (after the item checks passed). */
	fun start(player: LocalPlayer, options: Options = this.options) {
		this.options = options
		aotvSlot = AotvItems.findAotvSlot(player)
		slotItems = Array(options.watchedSlots.size) { itemId(player, options.watchedSlots[it]) }
		hotbarCheckCountdown = HOTBAR_CHECK_INTERVAL_TICKS
		lowHealthTicks = 0
		lastDamage = player.lastDamageSource
		foreignHits.clear()
		options.damage?.reset(player)
		ownName = player.plainTextName
		chatWords = BotChat.normalizeWords(options.chatWords)
		chatFired = BooleanArray(options.chatTriggers.size)
		allowedUntilTick = Long.MIN_VALUE / 2
		nearbyTimer.clear()
		nearbyCountdown = 0
		adoptLocation()
		resetPosition()
	}

	/**
	 * Forgets the last position, rotation and held slot: the next tick's jump, turn or slot change is not judged (world
	 * changes, hops, warmup). Server turns recorded so far are dropped too.
	 */
	fun resetPosition() {
		lastX = Double.NaN
		lastY = Double.NaN
		lastZ = Double.NaN
		lastHeldSlot = -1
		seenRotationSeq = ServerRotations.sequence
	}

	/**
	 * Takes the current island and server as the ones to stay on ([Options.stayOnIsland], [Options.stayOnServer]): at
	 * [start], and after a warp of the bot's own. An unknown one is taken once it is known.
	 */
	fun adoptLocation() {
		expectedIsland = LocationTracker.currentIsland
		expectedServer = LocationTracker.currentServerName
		offIslandTicks = 0
		serverMismatchTicks = 0
	}

	/**
	 * The bot moves the player itself (its own trip, a warp, a lobby hop): position jumps, forced turns and server
	 * changes within the next [ticks] ticks are its own. Call it every tick while such a move runs; the window then
	 * covers the move's late server confirmation. Moves the bot's [Options.expectedMove] knows count without it.
	 */
	fun allowTeleports(ticks: Long = BOT_TELEPORT_WINDOW_TICKS) {
		allowedUntilTick = maxOf(allowedUntilTick, HotbarSwapGuard.currentTick() + ticks)
	}

	/**
	 * Per tick while running. [moveGuards] is false while the bot changes worlds or in its first tick after an arrival
	 * (warps and arrival moves are expected): it rests the teleport, rotation, held-slot, island and server guards.
	 * [nearbyPlayers] false rests the player-nearby guard (a crowded place); its time starts again from zero afterwards.
	 * Returns a stop reason or null.
	 */
	fun check(player: LocalPlayer, moveGuards: Boolean, nearbyPlayers: Boolean = true): String? {
		val tick = HotbarSwapGuard.currentTick()
		if (options.stopOnDeath && player.isDeadOrDying) return trigger("death", "health ${player.health}/${player.maxHealth}", "player died")
		teleportProblem(player, tick, moveGuards)?.let { return it }
		rotationProblem(moveGuards)?.let { return it }
		heldSlotProblem(player, tick, moveGuards)?.let { return it }
		hotbarProblem(player)?.let { return it }
		healthProblem(player)?.let { return it }
		damageProblem(player, tick)?.let { return it }
		islandProblem(moveGuards)?.let { return it }
		serverProblem(tick, moveGuards)?.let { return it }
		if (!nearbyPlayers) {
			nearbyTimer.clear()
			nearbyCountdown = 0
			return null
		}
		return nearbyPlayerProblem(player)
	}

	/**
	 * World change (not a disconnect: [BotScreenPolicy.disconnectCause] decides that): forgets the position and the players
	 * nearby, and with [Options.stopOnWorldChange] returns a stop reason unless an [allowTeleports] window covers it.
	 */
	fun onWorldChange(): String? {
		resetPosition()
		nearbyTimer.clear()
		if (!options.stopOnWorldChange || HotbarSwapGuard.currentTick() <= allowedUntilTick) return null
		return trigger(
			"world", "world change without a bot move (server ${expectedServer.ifEmpty { "unknown" }})",
			"moved to another world or server without the bot",
		)
	}

	private fun isOwnMove(tick: Long): Boolean = tick <= allowedUntilTick || options.expectedMove?.isExpected(tick) == true

	private fun teleportProblem(player: LocalPlayer, tick: Long, active: Boolean): String? {
		val previousX = lastX
		val previousY = lastY
		val previousZ = lastZ
		lastX = player.x
		lastY = player.y
		lastZ = player.z
		if (!active || previousX.isNaN()) return null
		val dx = player.x - previousX
		val dy = player.y - previousY
		val dz = player.z - previousZ
		val jump = sqrt(dx * dx + dy * dy + dz * dz)
		if (jump <= UNEXPECTED_TELEPORT_DISTANCE || isOwnMove(tick)) return null
		val own = options.expectedMove?.describe(tick).orEmpty()
		return trigger(
			"teleport",
			"moved ${AutomationDebug.d2(jump)} blocks in one tick without a bot teleport${if (own.isEmpty()) "" else " ($own)"} " +
				"from ${AutomationDebug.xyz(previousX, previousY, previousZ)} to ${AutomationDebug.xyz(player.x, player.y, player.z)}",
			"unexpected teleport (${AutomationDebug.d2(jump)} blocks) not caused by the bot",
		)
	}

	/** A camera turn a server packet made outside the bot's own moves: the server turned the player (a macro check). */
	private fun rotationProblem(active: Boolean): String? {
		val latest = ServerRotations.sequence
		if (latest == seenRotationSeq) return null
		val after = seenRotationSeq
		seenRotationSeq = latest
		val limit = options.forcedRotationDegrees
		if (limit <= 0.0f || !active) return null
		val turn = ServerRotations.largestSince(after) { !isOwnMove(it) } ?: return null
		if (turn.degrees <= limit) return null
		return trigger(
			"rotation",
			"the server turned the camera ${AutomationDebug.a1(turn.degrees)}° (${turn.source}, tick ${turn.tick}) " +
				"from ${AutomationDebug.rot(turn.fromYaw, turn.fromPitch)} to ${AutomationDebug.rot(turn.toYaw, turn.toPitch)}",
			String.format(Locale.ROOT, "the server turned the camera by %.0f°", turn.degrees),
		)
	}

	/** A held-slot change no [AutomationInput.selectHotbar] request of the bot explains (scroll wheel, the server). */
	private fun heldSlotProblem(player: LocalPlayer, tick: Long, active: Boolean): String? {
		val slot = player.inventory.selectedSlot
		val previous = lastHeldSlot
		lastHeldSlot = slot
		if (!options.heldSlot || !active || previous < 0 || slot == previous) return null
		val requested = AutomationInput.lastHotbarRequestTick
		if (isOwnSlotChange(tick, requested, AutomationInput.hasPendingHotbarSwap)) return null
		if (options.playerSlotChanges && !ServerHeldSlots.within(tick, SERVER_SLOT_CHANGE_TICKS)) return null
		return trigger(
			"held slot",
			"held slot ${previous + 1} -> ${slot + 1} without a bot swap (last request ${if (requested < 0) "never" else "${tick - requested}t ago"})",
			"the held hotbar slot changed from ${previous + 1} to ${slot + 1} without the bot",
		)
	}

	private fun hotbarProblem(player: LocalPlayer): String? {
		if (--hotbarCheckCountdown > 0) return null
		hotbarCheckCountdown = HOTBAR_CHECK_INTERVAL_TICKS
		if (options.requireAotv) {
			val slot = AotvItems.findAotvSlot(player)
			if (slot < 0) {
				return trigger("hotbar", "no AOTV in the hotbar (was slot ${aotvSlot + 1})", "no Aspect of the Void in the hotbar")
			}
			if (aotvSlot >= 0 && slot != aotvSlot) {
				return trigger(
					"hotbar", "AOTV moved from slot ${aotvSlot + 1} to ${slot + 1}",
					"hotbar layout changed: the Aspect of the Void moved from slot ${aotvSlot + 1} to ${slot + 1}",
				)
			}
		}
		val watched = options.watchedSlots
		for (index in watched.indices) {
			val slot = watched[index]
			val was = slotItems[index]
			if (was.isEmpty() && !options.watchEmptySlots) continue
			val now = itemId(player, slot)
			if (now != was) {
				return trigger(
					"hotbar", "slot ${slot + 1} changed from ${was.ifEmpty { "empty" }} to ${now.ifEmpty { "empty" }}",
					"hotbar layout changed: slot ${slot + 1} now holds ${now.ifEmpty { "nothing" }} (was ${was.ifEmpty { "empty" }})",
				)
			}
		}
		val weaponSlot = options.weaponSlot
		val problem = if (weaponSlot >= 0) options.weaponProblem?.invoke(player.inventory.getItem(weaponSlot)) else null
		if (problem != null) {
			return trigger("hotbar", "slot ${weaponSlot + 1} $problem", "hotbar slot ${weaponSlot + 1} $problem")
		}
		return null
	}

	/** Health share from [Options.healthFraction] (exact SkyBlock health), else the vanilla health bar Hypixel scales to it. */
	private fun healthFraction(player: LocalPlayer): Double {
		val exact = options.healthFraction?.invoke() ?: -1.0
		if (exact >= 0.0) return exact
		val max = player.maxHealth
		return if (max > 0.0f) (player.health / max).toDouble() else 1.0
	}

	private fun healthProblem(player: LocalPlayer): String? {
		val limit = options.lowHealthFraction
		if (limit <= 0.0) return null
		val fraction = healthFraction(player)
		lowHealthTicks = if (fraction < limit) lowHealthTicks + 1 else 0
		if (lowHealthTicks < LOW_HEALTH_TICKS) return null
		val percent = (fraction * 100.0).toInt()
		val exact = options.healthFraction?.invoke() ?: -1.0
		return trigger(
			"health",
			"health at $percent % for ${lowHealthTicks}t (${if (exact >= 0.0) "exact ${AutomationDebug.d2(exact)}, " else ""}vanilla ${player.health}/${player.maxHealth})",
			"health is low ($percent %)",
		)
	}

	/**
	 * Counts hits the bot does not expect ([Options.damage]): [FOREIGN_HITS_LIMIT] of them within [FOREIGN_HIT_WINDOW_MS]
	 * stop the bot. Fall damage is the bot's own fall handling and is not counted.
	 */
	private fun damageProblem(player: LocalPlayer, tick: Long): String? {
		val rule = options.damage ?: return null
		rule.observe(player, tick)
		val source = player.lastDamageSource
		if (source == null || source === lastDamage) return null
		lastDamage = source
		val expected = rule.isExpected(player, source, tick)
		val fall = source.`is`(DamageTypeTags.IS_FALL)
		val type = source.typeHolder().unwrapKey().map { it.identifier().path }.orElse("unknown")
		val now = System.currentTimeMillis()
		if (expected || fall) {
			log { "FAILSAFE damage $type ${if (fall) "(fall, not counted)" else "(from ${rule.label})"} health=${percentText(player)}" }
			return null
		}
		foreignHits.addLast(now)
		while (foreignHits.isNotEmpty() && now - foreignHits.first() > FOREIGN_HIT_WINDOW_MS) foreignHits.removeFirst()
		val direct = source.directEntity
		val cause = source.entity
		val who = (cause ?: direct)?.let { BuiltInRegistries.ENTITY_TYPE.getKey(it.type).path } ?: "no entity"
		val notFrom = if (rule.label.isEmpty()) "" else " not from ${rule.label}"
		log { "FAILSAFE damage $type from $who$notFrom (${foreignHits.size}/$FOREIGN_HITS_LIMIT in ${FOREIGN_HIT_WINDOW_MS / 1000} s) health=${percentText(player)}" }
		if (foreignHits.size < FOREIGN_HITS_LIMIT) return null
		foreignHits.clear()
		return trigger(
			"damage", "$FOREIGN_HITS_LIMIT hits within ${FOREIGN_HIT_WINDOW_MS / 1000} s$notFrom (last: $type from $who)",
			if (rule.label.isEmpty()) "taking damage ($type from $who)" else "taking damage from something other than ${rule.label} ($type from $who)",
		)
	}

	private fun islandProblem(active: Boolean): String? {
		if (!options.stayOnIsland) return null
		val island = LocationTracker.currentIsland
		if (!isKnown(expectedIsland)) {
			if (isKnown(island)) expectedIsland = island
			return null
		}
		if (!active || island == expectedIsland) {
			offIslandTicks = 0
			return null
		}
		if (++offIslandTicks <= OFF_ISLAND_GRACE_TICKS) return null
		return trigger(
			"island", "off ${expectedIsland.name} for ${offIslandTicks}t (now ${island.name})",
			"left ${expectedIsland.name.lowercase(Locale.ROOT).replace('_', ' ')}",
		)
	}

	private fun serverProblem(tick: Long, active: Boolean): String? {
		if (!options.stayOnServer) return null
		val server = LocationTracker.currentServerName
		if (server.isEmpty()) return null
		if (expectedServer.isEmpty() || tick <= allowedUntilTick) {
			expectedServer = server
			serverMismatchTicks = 0
			return null
		}
		if (!active || server == expectedServer) {
			serverMismatchTicks = 0
			return null
		}
		if (++serverMismatchTicks <= SERVER_MISMATCH_TICKS) return null
		return trigger(
			"server", "server $expectedServer -> $server for ${serverMismatchTicks}t without a bot move",
			"server changed from $expectedServer to $server without the bot",
		)
	}

	private fun isKnown(island: IslandType): Boolean = island != IslandType.NONE && island != IslandType.UNKNOWN && island != IslandType.ANY

	/** Every [NEARBY_SCAN_INTERVAL_TICKS]: the real players within [Options.nearbyPlayerRadius] into [nearbyTimer]. */
	private fun nearbyPlayerProblem(player: LocalPlayer): String? {
		val radius = options.nearbyPlayerRadius
		if (radius <= 0.0 || --nearbyCountdown > 0) return null
		nearbyCountdown = NEARBY_SCAN_INTERVAL_TICKS
		val level = Minecraft.getInstance().level ?: return null
		val limit = radius * radius
		var count = 0
		for (other in level.players()) {
			if (count >= nearbyKeys.size) break
			if (!isOtherRealPlayer(player, other) || other.distanceToSqr(player) > limit) continue
			nearbyKeys[count] = other.uuid
			nearbyNames[count] = other.plainTextName
			count++
		}
		val now = System.currentTimeMillis()
		nearbyTimer.update(now, nearbyKeys, nearbyNames, count)
		nearbyKeys.fill(null, 0, count)
		nearbyNames.fill(null, 0, count)
		val longest = nearbyTimer.longest(now) ?: return null
		if (longest.ms < options.nearbyPlayerMs) return null
		val seconds = longest.ms / 1000
		return trigger(
			"player nearby", "${longest.name} within ${AutomationDebug.d2(radius)} blocks for $seconds s (${nearbyTimer.count} near)",
			String.format(Locale.ROOT, "%s stayed within %.0f blocks for %d s", longest.name, radius, seconds),
		)
	}

	/**
	 * Another real player: an online-mode UUID (Hypixel's NPCs and fake players use version 2), alive, no spectator, and
	 * neither the player nor a copy of them (same UUID or name, as some islands show the player's own model).
	 */
	private fun isOtherRealPlayer(player: LocalPlayer, other: Player): Boolean =
		other !== player && other.uuid != player.uuid && isRealPlayer(other.uuid) && !other.isSpectator &&
			other.isAlive && !other.plainTextName.equals(ownName, ignoreCase = true)

	/**
	 * Chat check for each chat line while the bot runs (game messages, not the action bar): the staff, name and word
	 * guards stop the bot; then the first [ChatTrigger] whose text the line contains (a warning fires once per run).
	 */
	fun onChat(text: String): ChatResult? {
		if (options.chatStaff) BotChat.staffReason(text, ownName)?.let { return ChatResult(true, trigger("staff", "chat: $text", it)) }
		if (options.chatNameMention) BotChat.mentionReason(text, ownName)?.let { return ChatResult(true, trigger("mention", "chat: $text", it)) }
		if (chatWords.isNotEmpty()) BotChat.wordReason(text, ownName, chatWords)?.let { return ChatResult(true, trigger("chat word", "chat: $text", it)) }
		val chatTriggers = options.chatTriggers
		for (index in chatTriggers.indices) {
			val chatTrigger = chatTriggers[index]
			if (chatFired.getOrElse(index) { true } || !text.contains(chatTrigger.text, ignoreCase = true)) continue
			chatFired[index] = true
			val detail = "${chatTrigger.traceName}: $text"
			if (chatTrigger.stops) return ChatResult(true, trigger(chatTrigger.guard, detail, chatTrigger.message))
			record(chatTrigger.guard, detail, "warned")
			return ChatResult(false, chatTrigger.message)
		}
		return null
	}

	private fun trigger(guard: String, detail: String, reason: String): String {
		record(guard, detail, "stop")
		return reason
	}

	/** Records a guard trigger (also from guards the bot checks itself) for the status line and the debug trace. */
	fun record(guard: String, detail: String, action: String) {
		triggers++
		lastTrigger = "$guard: $detail -> $action"
		lastTriggerMs = System.currentTimeMillis()
		log { "FAILSAFE $guard triggered ($action): $detail" }
		if (action == "stop") logger.info("{} failsafe {}: {}", logName, guard, detail)
	}

	private inline fun log(message: () -> String) {
		if (trace.enabled) trace.write(message())
	}

	private fun itemId(player: LocalPlayer, slot: Int): String {
		val stack = player.inventory.getItem(slot)
		if (stack.isEmpty) return ""
		return SkyBlockItemIds.of(stack).ifEmpty { BuiltInRegistries.ITEM.getKey(stack.item).toString() }
	}

	private fun percentText(player: LocalPlayer): String = "${(healthFraction(player) * 100.0).toInt()}%"

	/**
	 * The guards for the bot's failsafe status command: each with whether it is armed, then [extra] (the bot's own state,
	 * e.g. spot cooldowns), the guards the bot checks itself ([botGuards]) and the last trigger. [hopping]: the bot is
	 * changing worlds, which rests the position, rotation, health and damage guards.
	 */
	fun statusLine(running: Boolean, hopping: Boolean, botGuards: List<String>, extra: String = ""): String {
		val armed = running && !hopping
		val guards = ArrayList<String>()
		if (options.stopOnDeath) guards += "death=${onOff(running)}"
		guards += String.format(
			Locale.ROOT, "teleport>%.0f blocks without a bot move in %dt=%s",
			UNEXPECTED_TELEPORT_DISTANCE, BOT_TELEPORT_WINDOW_TICKS, onOff(armed && !lastX.isNaN()),
		)
		if (options.forcedRotationDegrees > 0.0f) {
			guards += String.format(Locale.ROOT, "server rotation>%.0f°=%s", options.forcedRotationDegrees, onOff(armed))
		}
		if (options.heldSlot) {
			val what = if (options.playerSlotChanges) "held slot forced by the server" else "held slot without a bot swap"
			guards += "$what=${onOff(armed && lastHeldSlot >= 0)}"
		}
		val slots = ArrayList<String>()
		if (options.requireAotv) slots += "aotv slot ${aotvSlot + 1}"
		for (index in options.watchedSlots.indices) {
			slots += "slot ${options.watchedSlots[index] + 1} '${slotItems.getOrElse(index) { "" }.ifEmpty { "empty" }}'"
		}
		if (slots.isNotEmpty() || options.weaponProblem != null) guards += "hotbar(${slots.joinToString(", ")})=${onOff(running)}"
		if (options.lowHealthFraction > 0.0) {
			guards += "health<${(options.lowHealthFraction * 100).toInt()}% for ${LOW_HEALTH_TICKS}t=${onOff(armed)}"
		}
		if (options.damage != null) guards += "foreign damage ${FOREIGN_HITS_LIMIT}x in ${FOREIGN_HIT_WINDOW_MS / 1000} s=${onOff(armed)}"
		if (options.stayOnIsland) guards += "island ${expectedIsland.name} (${OFF_ISLAND_GRACE_TICKS}t)=${onOff(armed)}"
		if (options.stayOnServer) guards += "server ${expectedServer.ifEmpty { "unknown" }} (${SERVER_MISMATCH_TICKS}t)=${onOff(armed)}"
		if (options.stopOnWorldChange) guards += "world change without a bot move=${onOff(running)}"
		if (options.nearbyPlayerRadius > 0.0) {
			guards += String.format(
				Locale.ROOT, "player within %.0f blocks for %d s=%s (%d near)",
				options.nearbyPlayerRadius, options.nearbyPlayerMs / 1000, onOff(running), nearbyTimer.count,
			)
		}
		if (options.chatStaff) guards += "staff chat=${onOff(running)}"
		if (options.chatNameMention) guards += "name in chat=${onOff(running)}"
		if (chatWords.isNotEmpty()) guards += "chat words(${chatWords.size})=${onOff(running)}"
		for (index in options.chatTriggers.indices) {
			val chatTrigger = options.chatTriggers[index]
			val fired = chatFired.getOrElse(index) { false }
			guards += "${chatTrigger.statusName}=${if (fired) (if (chatTrigger.stops) "fired" else "sent") else onOff(running)}"
		}
		if (extra.isNotEmpty()) guards += extra
		val ago = if (lastTriggerMs == 0L) "" else " (${(System.currentTimeMillis() - lastTriggerMs) / 1000} s ago)"
		return "running=$running, guards: ${guards.joinToString(", ")}; bot guards: ${botGuards.joinToString(", ")}; " +
			"triggers=$triggers, last=$lastTrigger$ago"
	}

	private fun onOff(on: Boolean): String = if (on) "on" else "off"

	companion object {
		/**
		 * Whether a held-slot change in [tick] is the bot's own swap: one is pending, or the bot requested one at
		 * [lastRequestTick] (-1: never) within [OWN_SLOT_CHANGE_TICKS].
		 */
		fun isOwnSlotChange(tick: Long, lastRequestTick: Long, pending: Boolean): Boolean =
			pending || (lastRequestTick >= 0 && tick - lastRequestTick <= OWN_SLOT_CHANGE_TICKS)

		/** A held-slot change this many ticks after the server's held-slot packet is the server's ([Options.playerSlotChanges]). */
		const val SERVER_SLOT_CHANGE_TICKS = 2L
		/** One-tick position jump that counts as a teleport (terminal falling speed is about 3.9 blocks per tick). */
		const val UNEXPECTED_TELEPORT_DISTANCE = 6.0
		/** A jump this many ticks after a bot AOTV click is the bot's own teleport (or its late server confirmation); other clicks do not count. */
		const val BOT_TELEPORT_WINDOW_TICKS = 40L
		const val HOTBAR_CHECK_INTERVAL_TICKS = 10
		const val DEFAULT_LOW_HEALTH_FRACTION = 0.35
		const val LOW_HEALTH_TICKS = 10
		const val FOREIGN_HITS_LIMIT = 3
		const val FOREIGN_HIT_WINDOW_MS = 10_000L
		/** A forced-rotation limit for a bot: turns by its own camera never count, so a small one suits every bot. */
		const val DEFAULT_FORCED_ROTATION_DEGREES = 25.0f
		/** A held-slot change this many ticks after the bot's own swap request is that swap (its key press comes a tick later). */
		const val OWN_SLOT_CHANGE_TICKS = 10L
		/** Ticks off the island before it counts (island detection lags behind a world change). */
		const val OFF_ISLAND_GRACE_TICKS = 80
		/** Ticks a different server name must last (the scoreboard updates late). */
		const val SERVER_MISMATCH_TICKS = 40
		/** The player-nearby scan runs every this many ticks: [NearbyPlayerTimer] keeps time between scans. */
		const val NEARBY_SCAN_INTERVAL_TICKS = 10
		/** A suggestion for [Options.nearbyPlayerRadius]. */
		const val DEFAULT_NEARBY_PLAYER_RADIUS = 16.0
		const val DEFAULT_NEARBY_PLAYER_MS = 10_000L
		/** Online-mode player UUIDs; Hypixel's NPCs and fake players use version 2. */
		private const val REAL_PLAYER_UUID_VERSION = 4

		/** Whether [id] is a real player's, not one of Hypixel's NPCs or mobs that are player entities. */
		fun isRealPlayer(id: UUID): Boolean = id.version() == REAL_PLAYER_UUID_VERSION
	}
}
