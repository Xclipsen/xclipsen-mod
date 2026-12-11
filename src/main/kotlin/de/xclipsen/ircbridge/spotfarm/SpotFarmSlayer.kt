package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.automation.MenuClicks
import de.xclipsen.ircbridge.loot.LootTracker
import de.xclipsen.ircbridge.loot.PurseLines
import de.xclipsen.ircbridge.slayer.MaddoxFlow
import de.xclipsen.ircbridge.slayer.MaddoxTexts
import de.xclipsen.ircbridge.slayer.RevenantNames
import de.xclipsen.ircbridge.slayer.RevenantTracker
import de.xclipsen.ircbridge.slayer.SlayerChat
import de.xclipsen.ircbridge.slayer.SlayerChatLine
import de.xclipsen.ircbridge.slayer.SlayerQuestState
import de.xclipsen.ircbridge.slayer.SlayerQuestTracker
import de.xclipsen.ircbridge.slayer.SlayerTiers
import de.xclipsen.ircbridge.slayer.SlayerType
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * The Spot Farming bot's Revenant slayer (decisions 26–35 of docs/spot-farming.md): reads the shared quest state
 * ([SlayerQuestTracker]) and the Revenant bosses around the player ([RevenantTracker]), hands the scanner the own boss
 * and minibosses as synthetic rules and excludes other players' ones ([SpotFarmScanner.Override]), picks the boss weapon
 * by measured damage ([SpotFarmBossWeapons]), dodges the T5 boss's TNT circle and Thermonuclear ([SpotFarmSlayerDodge])
 * and starts the next quest ([MaddoxFlow]). The bot keeps the fight, the movement and the state machine; everything here
 * resets on start, stop, world change, warp and hop, except the quest state itself (the server's) and the call that
 * reached Maddox (kept for the run).
 */
internal class SpotFarmSlayer {
	private val logger = LoggerFactory.getLogger("xclipsen_mod/spotfarm")
	val tracker = RevenantTracker()
	val flow = MaddoxFlow()
	val weapons = SpotFarmBossWeapons()

	/** The own boss's rule: always first (priority above every farm rule), multi-hit, chased beyond the area. */
	val bossRule = SpotFarmMobRule().also {
		it.id = BOSS_RULE_ID
		it.label = "Revenant Horror"
		it.priority = BOSS_PRIORITY
		it.weaponOverride = true
	}

	/** The own minibosses' rule: before every farm mob, after the boss; the Miniboss Weapon when one is set. */
	val miniRule = SpotFarmMobRule().also {
		it.id = MINI_RULE_ID
		it.label = "Revenant Miniboss"
		it.priority = MINI_PRIORITY
	}

	/** Whether the slayer runs this run (on in the settings, and no other slayer's quest at the start). */
	var enabled = false
		private set
	/** Two failed quests in a row: the bot stops with the alarm. */
	var failStreak = 0
		private set
	var bossKills = 0
		private set
	var miniKills = 0
		private set
	/** Ticks the bot stood still to wait out a TNT circle in its way or a Thermonuclear blast ([onHold]). */
	var holdTicks = 0
		private set
	private var seenStarts = 0
	private var seenCompletes = 0
	private var seenFailures = 0
	private var seenAutoSlayerMs = 0L
	private var startedAtMs = 0L
	private var idleSinceMs = 0L
	private var lastMenuStep = ""
	private var lastAnnounced = ""
	private var bossSeenId = -1
	private var lastBossHealthScan = -1L
	private var costBooked = false
	private val ownIds = HashMap<Int, SpotFarmMobRule>()
	private var foreign: Set<Int> = emptySet()
	private val extras = ArrayList<LivingEntity>()

	/** The scanner's view of the slayer's mobs, rebuilt every slayer scan. */
	val override = object : SpotFarmScanner.Override {
		override fun extra(): Collection<LivingEntity> = extras
		override fun ruleFor(id: Int): SpotFarmMobRule? = ownIds[id]
		override fun excluded(id: Int): Boolean = id in foreign
	}

	private val state: SlayerQuestState get() = SlayerQuestTracker.state

	/**
	 * A run starts: the slayer is on when the setting is, unless another slayer's quest runs (never cancelled; the bot
	 * farms without slayer logic and says so once). Returns the line to announce, or null.
	 */
	fun start(config: BridgeConfig, nowMs: Long): String? {
		reset()
		flow.reset()
		seenStarts = state.starts
		seenCompletes = state.completes
		seenFailures = state.failures
		seenAutoSlayerMs = state.autoSlayerAtMs
		startedAtMs = nowMs
		failStreak = 0
		bossKills = 0
		miniKills = 0
		holdTicks = 0
		lastAnnounced = ""
		if (!config.spotFarmSlayerEnabled) {
			enabled = false
			return null
		}
		val type = state.activeType(nowMs)
		if (type != null && type != SlayerType.REVENANT) {
			enabled = false
			logger.info("[SpotFarm] SLAYER off: a {} quest runs", type.label)
			return "a ${type.label} quest runs: farming without the Revenant slayer (it is never cancelled)."
		}
		enabled = true
		logger.info("[SpotFarm] SLAYER on (quest {}, tier for a fresh quest {})", if (state.revenantActive(nowMs)) "running" else "none", tierToStart(config))
		return null
	}

	/** Stop, world change, warp and hop: the boss, minis, dodges, measurements and a running restart are forgotten. */
	fun reset() {
		tracker.reset()
		weapons.reset()
		ownIds.clear()
		foreign = emptySet()
		extras.clear()
		bossSeenId = -1
		lastBossHealthScan = -1L
		idleSinceMs = 0L
		costBooked = false
	}

	/** The bot stops or leaves the world: a restart ends, a menu of ours is closed. */
	fun abort(reason: String, nowMs: Long) {
		if (flow.abort(reason, nowMs) == MaddoxFlow.Action.Close) closeOurMenu()
		reset()
	}

	/**
	 * One tick of a running bot. Returns a reason to stop the bot (two failed quests in a row), else null; [announce]
	 * takes the lines to say once.
	 */
	fun tick(client: Minecraft, level: ClientLevel, player: LocalPlayer, config: BridgeConfig, tick: Long, nowMs: Long, standing: Boolean, announce: (String) -> Unit): String? {
		val questActive = enabled && state.revenantActive(nowMs)
		tracker.tick(level, player, client.user.name, questActive, tick, nowMs)
		if (tracker.scans != lastBossHealthScan) {
			lastBossHealthScan = tracker.scans
			rebuildOverride(config)
		}
		bookAutoSlayer()
		if (!enabled) return null
		handleQuestEvents(config, nowMs)?.let { return it }
		if (state.starts != seenStarts) {
			seenStarts = state.starts
			idleSinceMs = 0L
			logger.info("[SpotFarm] SLAYER quest started")
		}
		maybeBeginRestart(config, nowMs)
		val purse = PurseLines.find(LocationTracker.sidebarLines(client))
		apply(client, flow.tick(nowMs, standing, state.starts, purse))
		if (flow.phase == MaddoxFlow.Phase.DONE && !costBooked && flow.cost != null) {
			costBooked = true
			flow.cost?.let { if (LootTracker.bookCost(it)) logger.info("[SpotFarm] SLAYER quest cost {} booked", it.toLong()) }
		}
		if (flow.phase == MaddoxFlow.Phase.UNAVAILABLE) sayOnce("Revenant slayer: ${flow.problem}; farming on without a new quest.", announce)
		readMenu(client, nowMs)
		return null
	}

	/** A chat line while the bot runs: Maddox's answers, the menu link, the miniboss line. */
	fun onChat(message: Component, text: String, nowMs: Long, announce: (String) -> Unit) {
		if (!enabled) return
		SlayerChat.parse(text)?.let { line ->
			if (line.kind == SlayerChatLine.Kind.MINIBOSS_SPAWNED) tracker.onMinibossChat(nowMs)
		}
		val reply = MaddoxTexts.reply(text)
		if (reply != null) {
			lastMenuStep = "reply ${reply.name.lowercase(Locale.ROOT)}"
			apply(Minecraft.getInstance(), flow.onReply(reply, nowMs))
		}
		val link = runCommand(message) ?: return
		val action = flow.onLink(link, nowMs)
		if (action is MaddoxFlow.Action.Command) {
			lastMenuStep = "menu link followed (/${flow.workingCall ?: "call"} answered)"
			logger.info("[SpotFarm] SLAYER {} reached Maddox; following the menu link", flow.workingCall)
			apply(Minecraft.getInstance(), action)
		}
	}

	/** Whether [screen] is the Maddox menu the restart expects now (the screen policy's exemption). */
	fun acceptsScreen(screen: Screen, nowMs: Long): Boolean =
		enabled && screen is AbstractContainerScreen<*> && flow.acceptsScreen(title(screen), nowMs)

	/** Decision 35: while the own boss lives or the restart drives the player or a menu, breaks, limits and hops wait. */
	fun busy(): Boolean = SpotFarmSlayerGate.waits(enabled, tracker.attribution.last.ownBoss != null, flow.busy)

	/** The restart needs the player standing still with no target (the bot's SLAYER state). */
	fun holdsPlayer(): Boolean = enabled && flow.busy

	fun isSlayerRule(rule: SpotFarmMobRule?): Boolean = rule != null && rule.id.startsWith(SpotFarmOneHit.MULTI_HIT_PREFIX)

	fun isBoss(rule: SpotFarmMobRule?): Boolean = rule?.id == BOSS_RULE_ID

	/** The own boss's entity id of the last scan, or -1. */
	fun ownBossId(): Int = tracker.attribution.last.ownBoss?.id ?: -1

	/** The weapon for a slayer rule: the boss's measured one, the Miniboss Weapon for minis (else the weapon slot). */
	fun weapon(rule: SpotFarmMobRule, config: BridgeConfig, mode: SpotFarmAttackMode): SpotFarmWeapon.Choice {
		val global = config.spotFarmWeaponSlot.coerceIn(1, 9) - 1
		val mini = config.spotFarmMinibossWeaponSlot.takeIf { it in 1..9 }?.minus(1)
		return if (isBoss(rule)) {
			SpotFarmWeapon.Choice(weapons.slot(global), mode)
		} else {
			SpotFarmWeapon.Choice(mini ?: global, mode)
		}
	}

	/** The bot credited a kill of rule [ruleId]: minibosses are counted here (the boss by its quest's end). */
	fun onKill(ruleId: String) {
		if (ruleId == MINI_RULE_ID) miniKills++
	}

	/** The bot stood still this tick to wait out a TNT circle in its way or a Thermonuclear blast. */
	fun onHold() {
		holdTicks++
	}

	/** A hit of ours landed on [id]: counts for the boss weapon measurement. */
	fun onHitLanded(id: Int) {
		if (id == ownBossId()) weapons.onHit()
	}

	/** The own slayer mob at ([x], [y], [z]) stands too far from the spot ([CHASE_LIMIT] blocks from its boxes). */
	fun beyondChaseLimit(area: SpotFarmArea?, x: Double, y: Double, z: Double): Boolean =
		area != null && !area.contains(x, y, z, CHASE_LIMIT)

	/**
	 * The dodge keys for this tick ([SpotFarmSpacing] bits), or null: off the TNT circle's blocks, out of the
	 * Thermonuclear blast while its countdown runs. [safe] checks a step against the world snapshot.
	 */
	fun dodgeKeys(player: LocalPlayer, nowMs: Long, safe: (Int) -> Boolean): Int? {
		if (!enabled || tracker.attribution.last.ownBoss == null) return null
		val blast = tracker.blastPending(nowMs)
		if (blast) {
			SpotFarmSlayerDodge.flee(player.x, player.z, player.yRot, tracker.blastX, tracker.blastZ, SpotFarmSlayerDodge.FLEE_RADIUS, safe)?.let { return it }
		}
		if (RevenantTracker.TntMarks.size == 0) return null
		val marked = marked(player)
		// Off the circle, never into a pending blast: the lightning kills, the TNT takes a share of the health.
		return SpotFarmSlayerDodge.escape(player.x, player.z, player.yRot, marked, { x, z -> blast && inBlast(x, z) }, safe)
	}

	/**
	 * Whether a step of [length] blocks along the unit direction ([dx], [dz]) carries the player, clear of the T5 boss's
	 * TNT circle, onto its blocks ([SpotFarmSlayerDodge.stepsOnto]).
	 */
	fun stepsOntoMarks(player: LocalPlayer, dx: Double, dz: Double, length: Double): Boolean {
		if (!enabled || RevenantTracker.TntMarks.size == 0) return false
		return SpotFarmSlayerDodge.stepsOnto(player.x, player.z, dx, dz, length, marked(player))
	}

	/** Whether the TNT circle's blocks lie on the way to [target] ([SpotFarmSlayerDodge.marksAhead]). */
	fun marksAhead(player: LocalPlayer, target: LivingEntity): Boolean {
		if (!enabled || RevenantTracker.TntMarks.size == 0) return false
		return SpotFarmSlayerDodge.marksAhead(player.x, player.z, target.x, target.z, marked(player))
	}

	private fun marked(player: LocalPlayer): (Int, Int) -> Boolean {
		val feetY = Mth.floor(player.y + 0.01)
		return { x, z -> RevenantTracker.TntMarks.marked(x, z, feetY) }
	}

	private fun inBlast(x: Double, z: Double): Boolean {
		val dx = x - tracker.blastX
		val dz = z - tracker.blastZ
		return dx * dx + dz * dz < SpotFarmSlayerDodge.FLEE_RADIUS * SpotFarmSlayerDodge.FLEE_RADIUS
	}

	/**
	 * Where a walked flight from the own T5 boss's Thermonuclear goes: null unless the blast is pending and the player
	 * stands within [SpotFarmSlayerDodge.FLEE_RADIUS] of it ([SpotFarmSlayerDodge.fleePoint]).
	 */
	fun fleePoint(player: LocalPlayer, nowMs: Long, standable: (Int, Int, Int) -> Boolean): IntArray? {
		if (!fleeing(player, nowMs)) return null
		return SpotFarmSlayerDodge.fleePoint(player.x, player.y, player.z, tracker.blastX, tracker.blastZ, standable)
	}

	/** Whether the own T5 boss's Thermonuclear is pending and the player stands within its flight radius. */
	fun fleeing(player: LocalPlayer, nowMs: Long): Boolean {
		return enabled && tracker.blastPending(nowMs) && inBlast(player.x, player.z)
	}

	/** Whether the own T5 boss's Thermonuclear is pending (a walked flight runs until it is over). */
	fun blastPending(nowMs: Long): Boolean = enabled && tracker.blastPending(nowMs)

	/** One line for `/xclipsen dev spotfarm slayer status` (key=value fields). */
	fun statusLine(nowMs: Long): String {
		val result = tracker.attribution.last
		val boss = result.ownBoss
		return buildString {
			append("slayer=").append(if (enabled) "on" else "off")
			append(", fail streak=").append(failStreak)
			append(", boss kills=").append(bossKills).append(", miniboss kills=").append(miniKills)
			append(", ").append(SlayerQuestTracker.statusLine(nowMs))
			append(", own boss=").append(
				boss?.let { mob ->
					"${mob.name} id=${mob.id} ${mob.health?.toLong() ?: "?"}/${mob.maxHealth?.toLong() ?: "?"} at " +
						String.format(Locale.ROOT, "%.1f %.1f %.1f", mob.x, mob.y, mob.z)
				} ?: "none",
			)
			if (boss != null) append(", boss labels=").append(boss.texts.joinToString(" | ") { it.replace(",", "") })
			append(", own minis=").append(result.ownMinis.joinToString(" ") { "${it.name} id=${it.id}" }.ifEmpty { "none" })
			append(", foreign slayer mobs=").append(result.foreign.size)
			append(", weapon=").append(weapons.statusText().replace(",", ";"))
			append(", tnt marks=").append(RevenantTracker.TntMarks.size)
			append(", thermonuclear=").append(if (tracker.blastPending(nowMs)) "pending" else "none")
			append(", hold ticks=").append(holdTicks)
			append(", restart=").append(flow.phase.name.lowercase(Locale.ROOT))
			append(", restart step=").append(flow.detail.ifEmpty { "none" }.replace(",", ";"))
			if (flow.problem.isNotEmpty()) append(", restart problem=").append(flow.problem.replace(",", ";"))
			append(", call=").append(flow.workingCall ?: "untried")
			append(", restart tier=").append(SlayerTiers.roman(flow.tier))
			append(", last menu step=").append(lastMenuStep.ifEmpty { "none" })
		}
	}

	private fun rebuildOverride(config: BridgeConfig) {
		val result = tracker.attribution.last
		ownIds.clear()
		extras.clear()
		foreign = result.foreign
		if (!enabled) return
		bossRule.weaponSlot = weapons.slot(config.spotFarmWeaponSlot.coerceIn(1, 9) - 1) + 1
		result.ownBoss?.let { boss ->
			ownIds[boss.id] = bossRule
			tracker.entity(boss.id)?.let(extras::add)
			if (boss.id != bossSeenId) {
				bossSeenId = boss.id
				val mini = config.spotFarmMinibossWeaponSlot.takeIf { it in 1..9 }?.minus(1)
				val global = config.spotFarmWeaponSlot.coerceIn(1, 9) - 1
				val tier = result.ownBossTier ?: 1
				val regen = if (tier == SlayerTiers.MAX) RevenantNames.bossHealth(tier) * REGEN_SHARE_PER_SECOND else 0.0
				weapons.begin(listOfNotNull(global, mini).toIntArray(), regen)
				logger.info("[SpotFarm] SLAYER own boss {} id={} (tier {})", boss.name, boss.id, tier)
			}
			boss.health?.let { weapons.onHealth(it, System.currentTimeMillis()) }
		}
		for (mini in result.ownMinis) {
			ownIds[mini.id] = miniRule
			tracker.entity(mini.id)?.let(extras::add)
		}
		miniRule.weaponOverride = config.spotFarmMinibossWeaponSlot in 1..9
		miniRule.weaponSlot = config.spotFarmMinibossWeaponSlot.coerceIn(1, 9)
	}

	private fun handleQuestEvents(config: BridgeConfig, nowMs: Long): String? {
		if (state.completes != seenCompletes) {
			seenCompletes = state.completes
			failStreak = 0
			bossKills++
			bossSeenId = -1
			val auto = state.end == SlayerQuestState.End.COMPLETE
			logger.info("[SpotFarm] SLAYER quest {} ({})", if (auto) "complete" else "slain, XP at Maddox", state.end)
			flow.begin(nowMs, tierToStart(config), waitAuto = auto, starts = state.starts, minPurse = config.spotFarmSlayerMinPurse.toLong())
			costBooked = false
		}
		if (state.failures != seenFailures) {
			seenFailures = state.failures
			failStreak++
			bossSeenId = -1
			logger.info("[SpotFarm] SLAYER quest failed ({} in a row)", failStreak)
			if (failStreak >= MAX_FAILED_QUESTS) return "$MAX_FAILED_QUESTS slayer quests failed in a row"
			flow.begin(nowMs, tierToStart(config), waitAuto = true, starts = state.starts, minPurse = config.spotFarmSlayerMinPurse.toLong())
			costBooked = false
		}
		return null
	}

	/** No quest and no restart: a fresh quest after the run settled, or again a while after a failed restart. */
	private fun maybeBeginRestart(config: BridgeConfig, nowMs: Long) {
		if (state.active(nowMs) || nowMs - startedAtMs < START_SETTLE_MS) {
			idleSinceMs = 0L
			return
		}
		when (flow.phase) {
			MaddoxFlow.Phase.IDLE, MaddoxFlow.Phase.DONE, MaddoxFlow.Phase.FAILED -> Unit
			else -> return
		}
		if (idleSinceMs == 0L) idleSinceMs = nowMs
		val wait = if (flow.phase == MaddoxFlow.Phase.IDLE) 0L else IDLE_RETRY_MS
		if (nowMs - idleSinceMs < wait) return
		idleSinceMs = 0L
		flow.begin(nowMs, tierToStart(config), waitAuto = false, starts = state.starts, minPurse = config.spotFarmSlayerMinPurse.toLong())
		costBooked = false
	}

	/** The tier that just ended (decision 33), else the configured one. */
	private fun tierToStart(config: BridgeConfig): Int = state.lastRevenantTier ?: config.spotFarmSlayerTier.coerceIn(SlayerTiers.MIN, SlayerTiers.MAX)

	/** Auto-Slayer's bank payments are quest costs too. */
	private fun bookAutoSlayer() {
		if (state.autoSlayerAtMs == seenAutoSlayerMs) return
		seenAutoSlayerMs = state.autoSlayerAtMs
		if (enabled && state.autoSlayerCoins > 0.0 && LootTracker.bookCost(state.autoSlayerCoins)) {
			logger.info("[SpotFarm] SLAYER Auto-Slayer cost {} booked", state.autoSlayerCoins.toLong())
		}
	}

	private fun apply(client: Minecraft, action: MaddoxFlow.Action) {
		when (action) {
			MaddoxFlow.Action.None -> Unit
			is MaddoxFlow.Action.Command -> {
				lastMenuStep = "/${action.command.substringBefore(' ')}"
				logger.info("[SpotFarm] SLAYER command /{}", if (action.command.startsWith("cb ")) "cb <menu id>" else action.command)
				client.connection?.sendCommand(action.command)
			}
			is MaddoxFlow.Action.Click -> {
				val screen = client.gui.screen() as? AbstractContainerScreen<*>
				if (screen == null || title(screen) != action.title) {
					lastMenuStep = "click on ${action.title} skipped: menu not open"
					return
				}
				val clicked = MenuClicks.leftClick(client, screen.menu, action.slot)
				lastMenuStep = "clicked ${action.title} slot ${action.slot}${if (clicked) "" else " (refused)"}"
				logger.info("[SpotFarm] SLAYER {}", lastMenuStep)
			}
			MaddoxFlow.Action.Close -> closeOurMenu()
		}
	}

	/** The open menu's items while the restart waits for one: handed to the flow once loaded. */
	private fun readMenu(client: Minecraft, nowMs: Long) {
		if (!flow.inMenu) return
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return
		val menu = screen.menu
		val containerSlots = (menu.slots.size - PLAYER_INVENTORY_SLOTS).coerceAtLeast(0)
		val items = ArrayList<MaddoxTexts.MenuItem>()
		for (index in 0 until containerSlots) {
			val stack = menu.slots[index].item
			if (stack.isEmpty) continue
			val lore = stack.get(DataComponents.LORE)?.lines()?.map { EspRule.cleanText(it.string, MAX_LORE_LENGTH) }.orEmpty()
			items += MaddoxTexts.MenuItem(index, EspRule.cleanText(stack.hoverName.string, MAX_LORE_LENGTH), lore.take(MAX_LORE_LINES))
		}
		apply(client, flow.onMenu(title(screen), items, nowMs))
	}

	private fun closeOurMenu() {
		val client = Minecraft.getInstance()
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return
		val title = title(screen)
		if (title != MaddoxTexts.SLAYER_TITLE && title != MaddoxTexts.REVENANT_TITLE && title != MaddoxTexts.CONFIRM_TITLE) return
		lastMenuStep = "closed $title"
		client.player?.closeContainer()
	}

	private fun sayOnce(line: String, announce: (String) -> Unit) {
		if (line == lastAnnounced) return
		lastAnnounced = line
		logger.info("[SpotFarm] SLAYER {}", line)
		announce(line)
	}

	private fun title(screen: Screen): String = EspRule.cleanText(screen.title.string, MAX_LORE_LENGTH)

	/** The first run-command click event in [message] (the `[OPEN MENU]` link), or null. */
	private fun runCommand(message: Component): String? {
		var found: String? = null
		message.visit({ style, _ ->
			val click = style.clickEvent
			if (found == null && click is ClickEvent.RunCommand) found = click.command()
			java.util.Optional.empty<Unit>()
		}, net.minecraft.network.chat.Style.EMPTY)
		return found
	}

	companion object {
		const val BOSS_RULE_ID = SpotFarmOneHit.MULTI_HIT_PREFIX + "boss"
		const val MINI_RULE_ID = SpotFarmOneHit.MULTI_HIT_PREFIX + "mini"
		/** Above every farm rule's priority (0..10): the boss is always chosen first. */
		const val BOSS_PRIORITY = 30
		const val MINI_PRIORITY = 20
		/** The own boss and minis are chased up to this many blocks from the spot's boxes (decision 28). */
		const val CHASE_LIMIT = 64.0
		const val MAX_FAILED_QUESTS = 2
		/** The T5 boss regenerates 1/1000 of its health per second (taken out of the weapon measurement). */
		const val REGEN_SHARE_PER_SECOND = 0.001
		/** A run without a quest waits this long for the sidebar before it starts one. */
		const val START_SETTLE_MS = 3_000L
		const val IDLE_RETRY_MS = 30_000L
		private const val PLAYER_INVENTORY_SLOTS = 36
		private const val MAX_LORE_LENGTH = 120
		private const val MAX_LORE_LINES = 32
	}
}
